//! RAR and 7z. The files in `testdata` were made by RARLAB's `rar` and by 7-Zip, so that the
//! readers are tried against what people have. The RAR 4 ones are libarchive's own test files
//! (`testdata/COPYING.libarchive`): RAR itself no longer makes that format.

use super::*;
use crate::{Ops, Outcome, SkipReason};
use std::fs;
use std::os::unix::ffi::OsStrExt;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering::SeqCst};

struct Temp(PathBuf);

impl Temp {
    /// With the fixtures named, copied in.
    fn new(files: &[&str]) -> Temp {
        let dir = std::env::temp_dir().join(format!("blitz-rar-{}", crate::copy::unique()));
        fs::create_dir(&dir).unwrap();
        // The real path: macOS's temporary folder is behind a link.
        let dir = fs::canonicalize(&dir).unwrap();
        fs::create_dir(dir.join("out")).unwrap();
        for name in files {
            fs::write(dir.join(name), fixture(name)).unwrap();
        }
        Temp(dir)
    }

    fn path(&self, rel: &str) -> PathBuf {
        self.0.join(rel)
    }

    fn extract(&self, name: &str, chosen: &[&str], password: Option<&str>) -> Outcome {
        let chosen: Vec<Vec<u8>> = chosen.iter().map(|c| c.as_bytes().to_vec()).collect();
        let ops = Ops::new(b(&self.0), b(&self.path(".bin"))).unwrap();
        ops.extract(
            b(&self.path(name)), &chosen, b(&self.path("out")), password.map(str::as_bytes), |_| {},
            &AtomicBool::new(false),
        )
    }

    /// Every file and folder that came out, folders ending in "/".
    fn out(&self) -> Vec<String> {
        fn walk(at: &Path, under: &str, out: &mut Vec<String>) {
            for e in fs::read_dir(at).unwrap() {
                let e = e.unwrap();
                assert!(!e.file_type().unwrap().is_symlink(), "a link was made");
                let name = format!("{under}{}", e.file_name().to_string_lossy());
                if e.file_type().unwrap().is_dir() {
                    out.push(format!("{name}/"));
                    walk(&e.path(), &format!("{name}/"), out);
                } else {
                    out.push(name);
                }
            }
        }
        let mut out = Vec::new();
        walk(&self.path("out"), "", &mut out);
        out.sort();
        out
    }

    fn read(&self, rel: &str) -> Vec<u8> {
        fs::read(self.path("out").join(rel)).unwrap()
    }
}

impl Drop for Temp {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

fn b(p: &Path) -> &[u8] {
    p.as_os_str().as_bytes()
}

fn fixture(name: &str) -> Vec<u8> {
    fs::read(Path::new(env!("CARGO_MANIFEST_DIR")).join("src/archive/testdata").join(name)).unwrap()
}

fn names(temp: &Temp, archive: &str, inner: &str, password: Option<&str>) -> Vec<String> {
    let found = list(b(&temp.path(archive)), inner.as_bytes(), password.map(str::as_bytes)).unwrap();
    let mut names: Vec<String> =
        found.iter().map(|c| String::from_utf8_lossy(&c.name).into_owned()).collect();
    names.sort();
    names
}

fn skipped(outcome: &Outcome) -> Vec<SkipReason> {
    match outcome {
        Outcome::Partial { skipped, .. } => skipped.iter().map(|s| s.1).collect(),
        other => panic!("not partial: {other:?}"),
    }
}

const ODD: &str = "ünï 文 #1.txt";

/// What `rar` and 7-Zip were given: a file with a date, one a folder down, an odd name, an empty
/// folder and a link.
fn holds_the_tree(name: &str, password: Option<&str>) {
    let t = Temp::new(&[name]);
    assert_eq!(names(&t, name, "", password), ["docs", "empty", ODD], "{name}");
    assert_eq!(names(&t, name, "docs", password), ["a.txt", "sub"]);
    let outcome = t.extract(name, &[], password);
    assert_eq!(skipped(&outcome), [SkipReason::Symlink], "{name}");
    let top = name.rsplit_once('.').unwrap().0;
    let expected = ["", "docs/", "docs/a.txt", "docs/sub/", "docs/sub/b.txt", "empty/", ODD]
        .map(|rest| format!("{top}/{rest}"));
    let mut expected = expected.to_vec();
    expected.sort();
    assert_eq!(t.out(), expected, "{name}");
    assert_eq!(t.read(&format!("{top}/docs/a.txt")), b"first file, plain text\n".repeat(40));
    assert_eq!(t.read(&format!("{top}/{ODD}")), b"odd name\n");
    // The date the file had.
    let time = fs::metadata(t.path("out").join(top).join("docs/a.txt")).unwrap().modified().unwrap();
    assert_eq!(time.duration_since(std::time::UNIX_EPOCH).unwrap().as_secs(), 1_704_144_840);
}

#[test]
fn rar_and_7z_extract_like_a_zip() {
    for name in ["r5.rar", "r5-solid.rar", "plain.7z", "solid.7z"] {
        holds_the_tree(name, None);
    }
}

#[test]
fn encrypted_contents_and_names() {
    for (name, hidden) in [("r5-data.rar", false), ("r5-names.rar", true), ("data.7z", false), ("names.7z", true)] {
        let t = Temp::new(&[name]);
        let listed = list(b(&t.path(name)), b"", None);
        if hidden {
            assert_eq!(listed.unwrap_err(), E_PASSWORD, "{name}");
            assert_eq!(list(b(&t.path(name)), b"", Some(b"no")).unwrap_err(), E_WRONG_PASSWORD, "{name}");
        } else {
            assert!(listed.unwrap().iter().filter(|c| c.name != b"empty").all(|c| c.locked), "{name}");
        }
        assert_eq!(t.extract(name, &[], None), Outcome::Failed(E_PASSWORD), "{name}");
        assert_eq!(t.extract(name, &[], Some("no")), Outcome::Failed(E_WRONG_PASSWORD), "{name}");
        assert_eq!(t.out(), [""; 0], "{name}");
        holds_the_tree(name, Some("secret"));
    }
}

#[test]
fn rar_4_solid_and_encrypted() {
    for (name, hidden) in [("r4-solid-data.rar", false), ("r4-names.rar", true)] {
        let t = Temp::new(&[name]);
        if hidden {
            assert_eq!(list(b(&t.path(name)), b"", None).unwrap_err(), E_PASSWORD);
        }
        assert_eq!(t.extract(name, &[], None), Outcome::Failed(E_PASSWORD), "{name}");
        assert_eq!(t.extract(name, &[], Some("no")), Outcome::Failed(E_WRONG_PASSWORD), "{name}");
        assert_eq!(t.out(), [""; 0], "{name}");
        assert_eq!(names(&t, name, "", Some("password")), ["a.txt", "b.txt", "c.txt", "d.txt"]);
        let outcome = t.extract(name, &[], Some("password"));
        assert!(matches!(outcome, Outcome::Done(_)), "{name} {outcome:?}");
        assert_eq!(t.out().len(), 5);
    }
}

#[test]
fn rar_4_names_in_other_scripts_and_with_backslashes() {
    let t = Temp::new(&["r4-unicode.rar", "r4.rar"]);
    assert_eq!(names(&t, "r4-unicode.rar", "", None), ["abcdefghijklmnopqrsテスト.txt", "表だよ"]);
    assert_eq!(names(&t, "r4.rar", "", None), ["test.txt", "testdir", "testemptydir"]);
    assert_eq!(names(&t, "r4.rar", "testdir", None), ["test.txt"]);
    assert_eq!(skipped(&t.extract("r4.rar", &[], None)), [SkipReason::Symlink]);
    assert_eq!(t.read("r4/testdir/test.txt"), t.read("r4/test.txt"));
}

#[test]
fn one_file_of_a_solid_archive_needs_those_before_it() {
    for name in ["solid.7z", "r5-solid.rar", "r4-solid-data.rar"] {
        let t = Temp::new(&[name]);
        let (wanted, password, whole) = if name.starts_with("r4") {
            ("d.txt", Some("password"), None)
        } else {
            ("docs/sub/b.txt", None, Some(&b"second file\n"[..]))
        };
        let outcome = t.extract(name, &[wanted], password);
        assert!(matches!(outcome, Outcome::Done(_)), "{name} {outcome:?}");
        let top = name.rsplit_once('.').unwrap().0;
        let came = format!("{top}/{}", wanted.rsplit('/').next().unwrap());
        assert_eq!(t.out(), [format!("{top}/"), came.clone()], "{name}");
        // And as a copy to look at.
        let copy = t.path("copy");
        let password = password.map(str::as_bytes);
        let mut last = None;
        extract_to_file(b(&t.path(name)), wanted.as_bytes(), b(&copy), password, |p| last = Some(p), &AtomicBool::new(false))
            .unwrap();
        assert_eq!(fs::read(&copy).unwrap(), t.read(&came));
        if let Some(data) = whole {
            assert_eq!(fs::read(&copy).unwrap(), data);
        }
        // The progress counts what is decoded on the way.
        assert!(last.unwrap().bytes_total > fs::metadata(&copy).unwrap().len(), "{name}");
    }
}

#[test]
fn volumes_work_together_and_a_missing_one_is_named() {
    for set in ["vol", "vols"] {
        let parts: Vec<String> = (1..=3).map(|n| format!("{set}.part{n}.rar")).collect();
        let t = Temp::new(&parts.iter().map(String::as_str).collect::<Vec<_>>());
        // Opened from any part, and into a folder named without the part.
        assert_eq!(names(&t, &parts[1], "", None), ["big.bin", "z.txt"], "{set}");
        let outcome = t.extract(&parts[0], &[], None);
        assert!(matches!(outcome, Outcome::Done(_)), "{set} {outcome:?}");
        assert_eq!(t.out(), [format!("{set}/"), format!("{set}/big.bin"), format!("{set}/z.txt")]);
        assert_eq!(t.read(&format!("{set}/big.bin")).len(), 9000);
        let only = t.extract(&parts[0], &["z.txt"], None);
        assert!(matches!(only, Outcome::Done(_)), "{set} {only:?}");
        assert_eq!(t.read(&format!("{set} (1)/z.txt")), b"after\n");

        fs::remove_file(t.path(&parts[2])).unwrap();
        assert_eq!(list(b(&t.path(&parts[0])), b"", None).unwrap_err(), E_VOLUME);
        assert_eq!(missing_part(b(&t.path(&parts[0])), None).unwrap(), parts[2].as_bytes());
        assert_eq!(t.extract(&parts[0], &[], None), Outcome::Failed(E_VOLUME));
        fs::remove_file(t.path(&parts[0])).unwrap();
        assert_eq!(missing_part(b(&t.path(&parts[1])), None).unwrap(), parts[0].as_bytes());
    }
}

#[test]
fn rar_4_volumes() {
    let parts: Vec<String> = (1..=4).map(|n| format!("r4-vol.part000{n}.rar")).collect();
    let t = Temp::new(&parts.iter().map(String::as_str).collect::<Vec<_>>());
    let outcome = t.extract(&parts[0], &[], None);
    assert_eq!(skipped(&outcome), [SkipReason::Symlink]);
    assert_eq!(t.read("r4-vol/testdir/test.txt").len(), 20);
    fs::remove_file(t.path(&parts[1])).unwrap();
    assert_eq!(missing_part(b(&t.path(&parts[0])), None).unwrap(), parts[1].as_bytes());
}

#[test]
fn ppmd_is_read_and_other_methods_say_they_are_not() {
    let t = Temp::new(&["ppmd.7z", "deflate.7z"]);
    assert!(matches!(t.extract("ppmd.7z", &[], None), Outcome::Done(_)));
    assert_eq!(t.read("ppmd/docs/sub/b.txt"), b"second file\n");
    assert_eq!(t.extract("deflate.7z", &[], None), Outcome::Failed(E_UNSUPPORTED));
    assert_eq!(t.out().iter().filter(|p| !p.starts_with("ppmd/")).count(), 0);
}

#[test]
fn a_dictionary_too_large_for_a_phone_is_refused() {
    // 300 MB of zeros in a few KB, compressed with a 512 MB and a 384 MB dictionary.
    let t = Temp::new(&["dict.rar", "dict.7z"]);
    for name in ["dict.rar", "dict.7z"] {
        assert_eq!(names(&t, name, "", None), ["zeros"]);
        assert_eq!(t.extract(name, &[], None), Outcome::Failed(E_MEMORY), "{name}");
    }
    assert_eq!(t.out(), [""; 0]);
}

/// A 7z with a plain header, with `change` made to it and the checksums put right.
fn patched_7z(change: impl FnOnce(&mut [u8])) -> Vec<u8> {
    let mut data = fixture("plain.7z");
    let crc = |d: &[u8]| {
        let mut crc = flate2::Crc::new();
        crc.update(d);
        crc.sum().to_le_bytes()
    };
    let at = 32 + u64::from_le_bytes(data[12..20].try_into().unwrap()) as usize;
    let len = u64::from_le_bytes(data[20..28].try_into().unwrap()) as usize;
    change(&mut data[at..at + len]);
    let header = crc(&data[at..at + len]);
    data[28..32].copy_from_slice(&header);
    let start = crc(&data[12..32]);
    data[8..12].copy_from_slice(&start);
    data
}

/// 7z names are UTF-16. `to` is as long as `from`.
fn rename(header: &mut [u8], from: &str, to: &str) {
    let wide = |s: &str| s.encode_utf16().flat_map(u16::to_le_bytes).chain([0, 0]).collect::<Vec<_>>();
    let (from, to) = (wide(from), wide(to));
    assert_eq!(from.len(), to.len());
    let at = header.windows(from.len()).position(|w| w == from).expect("the name is there");
    header[at..at + to.len()].copy_from_slice(&to);
}

#[test]
fn names_that_lead_outside_and_duplicates_in_a_7z() {
    let t = Temp::new(&[]);
    for bad in ["../../x.tx", "/abcdef.tx"] {
        let from = "docs/a.txt";
        assert_eq!(from.len(), bad.len());
        fs::write(t.path("bad.7z"), patched_7z(|h| rename(h, from, bad))).unwrap();
        let mut reasons = skipped(&t.extract("bad.7z", &[], None));
        reasons.sort_by_key(|r| *r != SkipReason::Unsafe);
        assert_eq!(reasons, [SkipReason::Unsafe, SkipReason::Symlink], "{bad}");
    }
    assert!(!t.path("x.tx").exists() && !t.0.parent().unwrap().join("x.tx").exists());
    assert!(!t.out().iter().any(|p| p.ends_with(".tx")));
    // Two files of one name both arrive.
    fs::write(t.path("two.7z"), patched_7z(|h| rename(h, "docs/sub/b.txt", "docs/a.txt\0\0\0\0"))).unwrap();
    let found = list(b(&t.path("two.7z")), b"docs", None);
    // Whatever the reader makes of the shortened name, nothing is lost or overwritten.
    if let Ok(found) = found {
        let mut names: Vec<&[u8]> = found.iter().map(|c| c.name.as_slice()).collect();
        names.dedup();
        assert_eq!(names.len(), found.len());
    }
}

#[test]
fn damaged_and_cut_short_never_pass_as_whole() {
    for name in ["r5.rar", "r5-solid.rar", "r4.rar", "plain.7z", "solid.7z", "names.7z", "r5-names.rar"] {
        let t = Temp::new(&[]);
        let whole = fixture(name);
        let password = Some(&b"secret"[..]);
        // Each try on an encrypted list derives its key again, which is slow by design.
        let apart = if name.contains("names") { 29 } else { 3 };
        for cut in (0..whole.len()).step_by(apart * 2 + 1) {
            fs::write(t.path(name), &whole[..cut]).unwrap();
            // Either it fails to open, or what it says is only listed: no panic, no hang.
            let _ = list(b(&t.path(name)), b"", password);
        }
        for at in (0..whole.len()).step_by(apart) {
            let mut data = whole.clone();
            data[at] ^= 0x5a;
            fs::write(t.path(name), &data).unwrap();
            let outcome = t.extract(name, &[], Some("secret"));
            if let Outcome::Done(_) = outcome {
                panic!("{name}: a link is in it, so it can't be all done ({at})");
            }
            // Every file that did arrive is whole.
            for path in t.out() {
                if path.ends_with("a.txt") && !path.contains('(') {
                    let came = t.read(&path);
                    assert!(came == b"first file, plain text\n".repeat(40) || came.len() != 920, "{name} {at}");
                }
            }
            let _ = fs::remove_dir_all(t.path("out"));
            fs::create_dir(t.path("out")).unwrap();
        }
        fs::write(t.path(name), &whole[..whole.len() / 2]).unwrap();
        assert!(!matches!(t.extract(name, &[], Some("secret")), Outcome::Done(_)), "{name}");
    }
}

#[test]
fn a_damaged_file_drops_only_itself_where_the_others_stand_alone() {
    let t = Temp::new(&[]);
    let mut data = fixture("vol.part1.rar");
    let len = data.len();
    data[len / 2] ^= 1;
    fs::write(t.path("vol.part1.rar"), data).unwrap();
    for name in ["vol.part2.rar", "vol.part3.rar"] {
        fs::write(t.path(name), fixture(name)).unwrap();
    }
    // The damaged one is the first, and split: nothing half of it stays.
    let outcome = t.extract("vol.part1.rar", &[], None);
    assert!(!matches!(outcome, Outcome::Done(_)), "{outcome:?}");
    assert!(!t.out().iter().any(|p| p.ends_with("big.bin")), "{:?}", t.out());
}

#[test]
fn cancel_halfway_leaves_nothing() {
    for name in ["r5-solid.rar", "solid.7z", "dict.7z", "vols.part1.rar"] {
        let files: &[&str] = match name {
            "vols.part1.rar" => &["vols.part1.rar", "vols.part2.rar", "vols.part3.rar"],
            "dict.7z" => &["dict.7z"],
            _ => std::slice::from_ref(&name),
        };
        let t = Temp::new(files);
        let cancel = AtomicBool::new(false);
        let ops = Ops::new(b(&t.0), b(&t.path(".bin"))).unwrap();
        let outcome = ops.extract(
            b(&t.path(name)), &[], b(&t.path("out")), None, |_| cancel.store(true, SeqCst), &cancel,
        );
        if name == "dict.7z" {
            // Refused before a byte of it: its dictionary is too large.
            assert_eq!(outcome, Outcome::Failed(E_MEMORY));
        } else {
            assert_eq!(outcome, Outcome::Skipped(SkipReason::Cancelled), "{name}");
        }
        assert_eq!(t.out(), [""; 0], "{name}");
    }
}
