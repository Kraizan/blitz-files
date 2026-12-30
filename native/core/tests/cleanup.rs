use blitz_core::cleanup::{bin_bytes, duplicates, survey, Limits};
use std::fs;
use std::os::unix::ffi::OsStrExt;
use std::path::PathBuf;
use std::sync::atomic::AtomicBool;

const LEAST: u64 = 64 * 1024;

struct Folder(PathBuf);

impl Folder {
    fn new(name: &str) -> Self {
        let path = std::env::temp_dir().join(format!("blitz-cleanup-{name}-{}", std::process::id()));
        let _ = fs::remove_dir_all(&path);
        fs::create_dir_all(&path).unwrap();
        Folder(path)
    }

    fn write(&self, name: &str, data: &[u8]) -> PathBuf {
        let path = self.0.join(name);
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(&path, data).unwrap();
        path
    }

    fn root(&self) -> &[u8] {
        self.0.as_os_str().as_bytes()
    }

    fn name(&self, path: &[u8]) -> String {
        String::from_utf8_lossy(&path[self.root().len() + 1..]).into_owned()
    }
}

impl Drop for Folder {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

fn limits(large: u64, old_before: i64) -> Limits {
    Limits { large, old_before, least_duplicate: LEAST }
}

fn data(length: usize, seed: u8) -> Vec<u8> {
    (0..length).map(|i| (i % 251) as u8 ^ seed).collect()
}

fn found(folder: &Folder) -> Vec<(String, u32)> {
    let cancel = AtomicBool::new(false);
    let survey = survey(folder.root(), b"Download", &limits(u64::MAX, 0), &cancel).unwrap();
    let sets = duplicates(&survey.candidates, &cancel).unwrap();
    sets.iter().map(|(f, set)| (folder.name(&f.path), *set)).collect()
}

fn names(found: &[(String, u32)]) -> Vec<&str> {
    let mut names: Vec<&str> = found.iter().map(|(n, _)| n.as_str()).collect();
    names.sort_unstable();
    names
}

#[test]
fn only_files_identical_throughout_are_duplicates() {
    let folder = Folder::new("same");
    let original = data(1_000_000, 0);
    folder.write("a.bin", &original);
    folder.write("deep/er/b.bin", &original);
    // The same size and both ends, one byte apart in the middle.
    let mut other = original.clone();
    other[500_000] ^= 1;
    folder.write("middle.bin", &other);
    let mut last = original.clone();
    last[999_999] ^= 1;
    folder.write("end.bin", &last);
    folder.write("short.bin", &original[..999_999]);
    assert_eq!(names(&found(&folder)), ["a.bin", "deep/er/b.bin"]);
}

#[test]
fn small_hidden_binned_and_linked_files_are_not() {
    let folder = Folder::new("skip");
    let original = data(LEAST as usize, 1);
    folder.write("a", &original);
    folder.write(".hidden/b", &original);
    folder.write(".blitz-recycle-bin/files/c", &original);
    folder.write("Android/data/app/d", &original);
    folder.write("small1", &original[1..]);
    folder.write("small2", &original[1..]);
    fs::hard_link(folder.0.join("a"), folder.0.join("hard")).unwrap();
    std::os::unix::fs::symlink(folder.0.join("a"), folder.0.join("soft")).unwrap();
    assert!(found(&folder).is_empty());
    folder.write("twin", &original);
    assert_eq!(found(&folder).len(), 2);
}

#[test]
fn sets_are_ordered_by_what_they_would_free_and_newest_first() {
    let folder = Folder::new("order");
    for name in ["small-old", "small-new"] {
        folder.write(name, &data(100_000, 2));
    }
    for name in ["big-old", "big-new"] {
        folder.write(name, &data(300_000, 3));
    }
    for (name, age) in [("small-old", 100), ("big-old", 100), ("small-new", 10), ("big-new", 10)] {
        let file = fs::File::options().write(true).open(folder.0.join(name)).unwrap();
        file.set_modified(std::time::SystemTime::now() - std::time::Duration::from_secs(age)).unwrap();
    }
    let order: Vec<(String, u32)> = found(&folder);
    let expected = [("big-new", 0), ("big-old", 0), ("small-new", 1), ("small-old", 1)];
    assert_eq!(order, expected.map(|(n, s)| (n.to_string(), s)));
}

#[test]
fn survey_sorts_large_old_and_apk_files() {
    let folder = Folder::new("survey");
    folder.write("Download/old.txt", &data(10, 0));
    folder.write("Download/in/big.APK", &data(5_000, 0));
    folder.write("Other/bigger.apk", &data(6_000, 0));
    folder.write("Other/plain", &data(10, 0));
    let cancel = AtomicBool::new(false);
    let later = i64::MAX;
    let got = survey(folder.root(), b"Download", &limits(5_000, later), &cancel).unwrap();
    let list = |files: &[blitz_core::cleanup::Found]| -> Vec<String> {
        files.iter().map(|f| folder.name(&f.path)).collect()
    };
    assert_eq!(list(&got.large), ["Other/bigger.apk", "Download/in/big.APK"]);
    assert_eq!(list(&got.apks), list(&got.large));
    assert_eq!(list(&got.old), ["Download/in/big.APK", "Download/old.txt"]);
    // Just written, so not old.
    let none = survey(folder.root(), b"Download", &limits(5_000, 1), &cancel).unwrap();
    assert!(none.old.is_empty());
}

#[test]
fn a_cancelled_scan_answers_nothing() {
    let folder = Folder::new("cancel");
    folder.write("a", &data(LEAST as usize, 0));
    folder.write("b", &data(LEAST as usize, 0));
    let go = AtomicBool::new(false);
    let got = survey(folder.root(), b"Download", &limits(1, 0), &go).unwrap();
    let stop = AtomicBool::new(true);
    assert!(survey(folder.root(), b"Download", &limits(1, 0), &stop).is_none());
    assert!(duplicates(&got.candidates, &stop).is_none());
}

#[test]
fn the_bin_is_added_up() {
    let folder = Folder::new("bin");
    folder.write(".blitz-recycle-bin/files/x~a", &data(100, 0));
    folder.write(".blitz-recycle-bin/files/y~dir/b", &data(50, 0));
    folder.write(".blitz-recycle-bin/records/x.rec", &data(7, 0));
    folder.write("kept", &data(1_000, 0));
    assert_eq!(bin_bytes(folder.root(), &AtomicBool::new(false)), Some(150));
}
