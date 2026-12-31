use super::compress::Writer;
use super::*;
use crate::faults::{self, Fault};
use crate::{Ops, Outcome, SkipReason};
use std::fs;
use std::io::{Read, Write};
use std::os::unix::ffi::OsStrExt;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering::SeqCst};

struct Temp(PathBuf);

impl Temp {
    fn new() -> Temp {
        let dir = std::env::temp_dir().join(format!("blitz-zip-{}", crate::copy::unique()));
        fs::create_dir(&dir).unwrap();
        // The real path: macOS's temporary folder is behind a link.
        Temp(fs::canonicalize(&dir).unwrap())
    }
    fn ops(&self) -> Ops {
        Ops::new(b(&self.0), b(&self.0.join(".bin"))).unwrap()
    }
    fn path(&self, rel: &str) -> PathBuf {
        self.0.join(rel)
    }
    fn file(&self, rel: &str, data: &[u8]) -> PathBuf {
        let path = self.0.join(rel);
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(&path, data).unwrap();
        path
    }
    /// Every file and folder below, as paths from here, folders ending in "/".
    fn all(&self, rel: &str) -> Vec<String> {
        fn walk(at: &Path, under: &str, out: &mut Vec<String>) {
            let Ok(entries) = fs::read_dir(at) else { return };
            for e in entries {
                let e = e.unwrap();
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
        walk(&self.0.join(rel), "", &mut out);
        out.sort();
        out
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

/// One entry of a hand-made archive, which may say anything.
#[derive(Clone)]
struct Raw {
    name: Vec<u8>,
    data: Vec<u8>,
    mode: u32,
    size: Option<u64>,
    crc: Option<u32>,
    deflate: bool,
}

fn raw(name: &[u8], data: &[u8]) -> Raw {
    Raw { name: name.to_vec(), data: data.to_vec(), mode: 0o100_644, size: None, crc: None, deflate: false }
}

fn archive(entries: &[Raw]) -> Vec<u8> {
    let (mut out, mut directory) = (Vec::new(), Vec::new());
    for e in entries {
        let mut crc = flate2::Crc::new();
        crc.update(&e.data);
        let crc = e.crc.unwrap_or(crc.sum());
        let stored = if e.deflate {
            let mut z = flate2::write::DeflateEncoder::new(Vec::new(), Default::default());
            z.write_all(&e.data).unwrap();
            z.finish().unwrap()
        } else {
            e.data.clone()
        };
        let size = e.size.unwrap_or(e.data.len() as u64);
        let wide = size >= u64::from(u32::MAX);
        let mut extra = Vec::new();
        if wide {
            extra.extend([1, 0, 8, 0]);
            extra.extend(size.to_le_bytes());
        }
        let size = if wide { u32::MAX } else { size as u32 };
        let offset = out.len() as u32;
        let method: u16 = if e.deflate { 8 } else { 0 };
        let mut common = Vec::new();
        common.extend([20, 0, 0, 0]);
        common.extend(method.to_le_bytes());
        common.extend([0, 0, 0x21, 0x58]);
        common.extend(crc.to_le_bytes());
        common.extend((stored.len() as u32).to_le_bytes());
        common.extend(size.to_le_bytes());
        common.extend((e.name.len() as u16).to_le_bytes());
        out.extend(0x0403_4b50u32.to_le_bytes());
        out.extend(&common);
        out.extend([0, 0]);
        out.extend(&e.name);
        out.extend(&stored);
        directory.extend(0x0201_4b50u32.to_le_bytes());
        directory.extend([20, 3]);
        directory.extend(&common);
        directory.extend((extra.len() as u16).to_le_bytes());
        directory.extend([0; 6]);
        directory.extend((e.mode << 16).to_le_bytes());
        directory.extend(offset.to_le_bytes());
        directory.extend(&e.name);
        directory.extend(&extra);
    }
    let start = out.len() as u32;
    out.extend(&directory);
    out.extend(0x0605_4b50u32.to_le_bytes());
    out.extend([0; 4]);
    out.extend((entries.len() as u16).to_le_bytes());
    out.extend((entries.len() as u16).to_le_bytes());
    out.extend((directory.len() as u32).to_le_bytes());
    out.extend(start.to_le_bytes());
    out.extend([0, 0]);
    out
}

fn extract_with(t: &Temp, zip: &Path, chosen: &[&str], password: Option<&str>) -> Outcome {
    let chosen: Vec<Vec<u8>> = chosen.iter().map(|c| c.as_bytes().to_vec()).collect();
    fs::create_dir_all(t.path("out")).unwrap();
    let no = AtomicBool::new(false);
    t.ops().extract(b(zip), &chosen, b(&t.path("out")), password.map(str::as_bytes), |_| {}, &no)
}

fn extract(t: &Temp, entries: &[Raw]) -> Outcome {
    let zip = t.file("a.zip", &archive(entries));
    let before = fs::read(&zip).unwrap();
    let outcome = extract_with(t, &zip, &[], None);
    assert_eq!(fs::read(&zip).unwrap(), before, "the archive is never changed");
    outcome
}

fn skipped(outcome: &Outcome) -> Vec<SkipReason> {
    match outcome {
        Outcome::Partial { skipped, .. } => skipped.iter().map(|s| s.1).collect(),
        other => panic!("not partial: {other:?}"),
    }
}

#[test]
fn names_that_lead_outside_stay_in() {
    let t = Temp::new();
    let outside = t.path("escaped");
    let outcome = extract(&t, &[
        raw(b"../escaped", b"1"),
        raw(b"../../escaped", b"1"),
        raw(b"a/../../../escaped", b"1"),
        raw(outside.as_os_str().as_bytes(), b"1"),
        raw(b"ok/./fine.txt", b"yes"),
        raw(b"nul\0name", b"1"),
    ]);
    assert_eq!(skipped(&outcome), [SkipReason::Unsafe; 5]);
    assert!(!outside.exists());
    assert_eq!(t.all(""), ["a.zip", "out/", "out/a/", "out/a/ok/", "out/a/ok/fine.txt"]);
}

#[test]
fn links_in_an_archive_are_not_made() {
    let t = Temp::new();
    t.file("secret/s", b"keep");
    let link = Raw { mode: 0o120_777, ..raw(b"link", b"../../secret") };
    let outcome = extract(&t, &[link, raw(b"link/s", b"changed")]);
    assert_eq!(skipped(&outcome), [SkipReason::Symlink]);
    assert_eq!(fs::read(t.path("secret/s")).unwrap(), b"keep");
    // "link" is then an ordinary folder.
    assert!(fs::symlink_metadata(t.path("out/a/link")).unwrap().is_dir());
}

#[test]
fn nothing_but_unsafe_entries_makes_nothing() {
    let t = Temp::new();
    assert_eq!(extract(&t, &[raw(b"../x", b"1")]), Outcome::Failed(E_UNSAFE));
    assert_eq!(t.all("out"), [""; 0]);
}

#[test]
fn duplicate_and_clashing_names_all_arrive() {
    let t = Temp::new();
    let outcome = extract(&t, &[
        raw(b"same.txt", b"1"),
        raw(b"same.txt", b"2"),
        raw(b"SAME.txt", b"3"),
        raw(b"both", b"file"),
        raw(b"both/inner", b"4"),
        raw(b"dir/", b""),
        raw(b"dir", b"5"),
    ]);
    assert!(matches!(outcome, Outcome::Done(_)), "{outcome:?}");
    let mut contents: Vec<String> = t
        .all("out/a")
        .iter()
        .filter(|n| !n.ends_with('/'))
        .map(|n| fs::read_to_string(t.path("out/a").join(n)).unwrap())
        .collect();
    contents.sort();
    assert_eq!(contents, ["1", "2", "3", "4", "5", "file"]);
}

#[test]
fn thousands_of_one_name_list_quickly() {
    let t = Temp::new();
    let zip = t.file("a.zip", &archive(&vec![raw(b"x", b""); 20_000]));
    let start = std::time::Instant::now();
    assert_eq!(list(b(&zip), b"", None).unwrap().len(), 20_000);
    assert!(start.elapsed().as_secs() < 5);
}

#[test]
fn a_name_that_is_not_utf8_is_read_as_the_zip_code_page() {
    let t = Temp::new();
    let outcome = extract(&t, &[raw(b"caf\x82.txt", b"x"), raw("naïve".as_bytes(), b"y")]);
    assert!(matches!(outcome, Outcome::Done(_)), "{outcome:?}");
    assert_eq!(t.all("out/a").len(), 2);
    assert!(t.path("out/a/café.txt").exists());
}

#[test]
fn existing_folders_are_left_alone() {
    let t = Temp::new();
    t.file("out/a/mine", b"mine");
    let outcome = extract(&t, &[raw(b"mine", b"theirs")]);
    assert_eq!(outcome, Outcome::Done(b(&t.path("out/a (1)")).to_vec()));
    assert_eq!(fs::read(t.path("out/a/mine")).unwrap(), b"mine");
}

#[test]
fn lying_sizes_leave_no_file_behind() {
    for (size, deflate) in [(3, false), (3, true), (5000, false), (5000, true), (0, true)] {
        let t = Temp::new();
        let lie = Raw { size: Some(size), deflate, ..raw(b"lie", &[7; 4000]) };
        let outcome = extract(&t, &[lie, raw(b"true", b"t")]);
        assert_eq!(skipped(&outcome), [SkipReason::Damaged], "{size} {deflate}");
        assert_eq!(t.all("out"), ["a/", "a/true"]);
    }
}

#[test]
fn a_bomb_stops_before_it_fills_anything() {
    let t = Temp::new();
    // Declares more than any disk holds: refused before a byte is written.
    let huge = Raw { size: Some(1 << 50), deflate: true, ..raw(b"huge", &[0; 100]) };
    assert_eq!(extract(&t, &[huge]), Outcome::Failed(libc::ENOSPC));
    assert_eq!(t.all("out"), [""; 0]);
    // Declares little and unpacks to much: stopped at what it declared.
    let sly = Raw { size: Some(10), deflate: true, ..raw(b"sly", &vec![0; 20 << 20]) };
    assert_eq!(extract(&t, &[sly]), Outcome::Failed(E_DAMAGED));
    assert_eq!(t.all("out"), [""; 0]);
    // Overflowing the sum of sizes is not a way round.
    let big = Raw { size: Some(u64::MAX - 5), ..raw(b"big", b"x") };
    assert_eq!(extract(&t, &[big.clone(), big]), Outcome::Failed(libc::ENOSPC));
}

#[test]
fn a_full_disk_leaves_nothing() {
    let t = Temp::new();
    faults::arm(Some(Fault::NoSpace));
    let outcome = extract(&t, &[raw(b"x", b"1")]);
    faults::arm(None);
    assert_eq!(outcome, Outcome::Failed(libc::ENOSPC));
    assert_eq!(t.all("out"), [""; 0]);
}

#[test]
fn a_wrong_checksum_drops_only_that_file() {
    let t = Temp::new();
    let bad = Raw { crc: Some(1), ..raw(b"bad", b"data") };
    let outcome = extract(&t, &[bad, raw(b"good", b"data")]);
    assert_eq!(skipped(&outcome), [SkipReason::Damaged]);
    assert_eq!(t.all("out"), ["a/", "a/good"]);
}

#[test]
fn truncated_and_corrupted_archives_never_pass_as_whole() {
    let whole = archive(&[
        Raw { deflate: true, ..raw(b"one", &b"compressible ".repeat(40)) },
        raw(b"d/two", b"plain data"),
    ]);
    let t = Temp::new();
    let zip = t.path("a.zip");
    let right = [b"compressible ".repeat(40), b"plain data".to_vec()];
    for cut in 0..whole.len() {
        fs::write(&zip, &whole[..cut]).unwrap();
        assert!(list(b(&zip), b"", None).is_err(), "cut at {cut}");
        assert!(matches!(extract_with(&t, &zip, &[], None), Outcome::Failed(_)));
    }
    assert_eq!(t.all("out"), [""; 0]);
    for at in 0..whole.len() {
        for flip in [0x01, 0xFF] {
            let mut broken = whole.clone();
            broken[at] ^= flip;
            fs::write(&zip, &broken).unwrap();
            let _ = list(b(&zip), b"", None);
            let outcome = extract_with(&t, &zip, &[], None);
            // Whatever arrives under a whole result is one of the files, byte for byte.
            for name in t.all("out").iter().filter(|n| !n.ends_with('/')) {
                let got = fs::read(t.path("out").join(name)).unwrap();
                assert!(right.contains(&got), "byte {at}: {outcome:?}");
            }
            fs::remove_dir_all(t.path("out")).unwrap();
        }
    }
}

#[test]
fn cancel_halfway_leaves_nothing() {
    let t = Temp::new();
    let zip = t.file("a.zip", &archive(&[raw(b"d/first", b"1"), raw(b"d/cancel-me", &vec![5; 2 << 20])]));
    let cancel = std::sync::Arc::new(AtomicBool::new(false));
    let flag = cancel.clone();
    faults::on_chunk(b"cancel-me", move || flag.store(true, SeqCst));
    fs::create_dir(t.path("out")).unwrap();
    let outcome = t.ops().extract(b(&zip), &[], b(&t.path("out")), None, |_| {}, &cancel);
    assert_eq!(outcome, Outcome::Skipped(SkipReason::Cancelled));
    assert_eq!(t.all(""), ["a.zip", "out/"]);
}

#[test]
fn only_the_chosen_come_out() {
    let t = Temp::new();
    let zip = t.file("a.zip", &archive(&[raw(b"d/x", b"x"), raw(b"d/e/y", b"y"), raw(b"z", b"z")]));
    assert!(matches!(extract_with(&t, &zip, &["d/e", "z"], None), Outcome::Done(_)));
    assert_eq!(t.all("out"), ["a/", "a/e/", "a/e/y", "a/z"]);
}

#[test]
fn listing_shows_folders_that_have_no_entry_of_their_own() {
    let t = Temp::new();
    let zip = t.file("a.zip", &archive(&[raw(b"d/e/f", b"abc"), raw(b"g", b"hi"), raw(b"../no", b"")]));
    let mut top = list(b(&zip), b"", None).unwrap();
    top.sort_by(|a, b| a.name.cmp(&b.name));
    let seen: Vec<_> = top.iter().map(|c| (c.name.as_slice(), c.folder, c.size)).collect();
    assert_eq!(seen, [(&b"d"[..], true, 0), (&b"g"[..], false, 2)]);
    assert!(top[0].mtime > 0);
    assert_eq!(list(b(&zip), b"d/e", None).unwrap()[0].size, 3);
    assert_eq!(list(b(&zip), b"gone", None), Err(libc::ENOENT));
}

#[test]
fn one_file_for_viewing_is_renamed_into_place_when_whole() {
    let t = Temp::new();
    let zip = t.file("a.zip", &archive(&[raw(b"d/x", b"whole"), Raw { crc: Some(9), ..raw(b"bad", b"b") }]));
    let no = AtomicBool::new(false);
    fs::create_dir(t.path("cache")).unwrap();
    let out = t.path("cache/x");
    extract_to_file(b(&zip), b"d/x", b(&out), None, |_| {}, &no).unwrap();
    assert_eq!(fs::read(&out).unwrap(), b"whole");
    let bad = extract_to_file(b(&zip), b"bad", b(&t.path("cache/bad")), None, |_| {}, &no);
    assert_eq!(bad, Err(E_DAMAGED));
    assert_eq!(t.all("cache"), ["x"]);
}

fn made_by_the_zip_crate(t: &Temp, aes: bool) -> PathBuf {
    use zip::unstable::write::FileOptionsExt;
    let path = t.path(if aes { "aes.zip" } else { "old.zip" });
    let mut zip = zip::ZipWriter::new(fs::File::create(&path).unwrap());
    for (name, data) in [("one.txt", b"secret text ".repeat(100)), ("two", b"2".to_vec())] {
        let options = zip::write::SimpleFileOptions::default();
        if aes {
            let options = options.with_aes_encryption(zip::AesMode::Aes256, "pw");
            zip.start_file(name, options).unwrap();
        } else {
            zip.start_file(name, options.with_deprecated_encryption(b"pw").unwrap()).unwrap();
        }
        zip.write_all(&data).unwrap();
    }
    zip.finish().unwrap();
    path
}

#[test]
fn password_protected_archives_of_both_kinds() {
    for aes in [false, true] {
        let t = Temp::new();
        let zip = made_by_the_zip_crate(&t, aes);
        assert!(list(b(&zip), b"", None).unwrap().iter().all(|c| c.locked));
        assert_eq!(extract_with(&t, &zip, &[], None), Outcome::Failed(E_PASSWORD));
        assert_eq!(extract_with(&t, &zip, &[], Some("no")), Outcome::Failed(E_WRONG_PASSWORD));
        assert_eq!(t.all("out"), [""; 0]);
        let outcome = extract_with(&t, &zip, &[], Some("pw"));
        assert!(matches!(outcome, Outcome::Done(_)), "{aes} {outcome:?}");
        let folder = if aes { "out/aes" } else { "out/old" };
        assert_eq!(fs::read(t.path(folder).join("one.txt")).unwrap(), b"secret text ".repeat(100));
        assert_eq!(fs::read(t.path(folder).join("two")).unwrap(), b"2");
        // A changed byte of the locked data is found out.
        let mut data = fs::read(&zip).unwrap();
        // Past the first entry's header and whatever locking puts before the data.
        let start = 30 + usize::from(data[26]) + usize::from(data[28]);
        data[start + if aes { 16 + 2 + 3 } else { 12 + 3 }] ^= 1;
        fs::write(&zip, data).unwrap();
        assert_eq!(skipped(&extract_with(&t, &zip, &[], Some("pw"))), [SkipReason::Damaged]);
    }
}

fn read_back(zip: &Path) -> Vec<(String, Vec<u8>)> {
    let mut archive = zip::ZipArchive::new(fs::File::open(zip).unwrap()).unwrap();
    (0..archive.len())
        .map(|i| {
            let mut file = archive.by_index(i).unwrap();
            let mut data = Vec::new();
            file.read_to_end(&mut data).unwrap();
            (file.name().unwrap().into_owned(), data)
        })
        .collect()
}

#[test]
fn compress_then_extract_gives_the_same() {
    let t = Temp::new();
    t.file("s/dir/text.txt", &b"words ".repeat(100_000));
    t.file("s/dir/photo.jpg", &[1, 2, 3]);
    t.file("s/dir/empty", b"");
    fs::create_dir(t.path("s/dir/hollow")).unwrap();
    std::os::unix::fs::symlink("/etc", t.path("s/dir/link")).unwrap();
    t.file("s/naïve.md", b"n");
    t.file("s/.blitz-tmp-half", b"h");
    let sources = [t.path("s/dir"), t.path("s/naïve.md")];
    let sources: Vec<&[u8]> = sources.iter().map(|p| b(p)).collect();
    let no = AtomicBool::new(false);
    let outcomes = t.ops().compress(&sources, b(&t.path("s")), b"z.zip", |_| {}, &no);
    let zip = t.path("s/z.zip");
    assert!(matches!(&outcomes[0], Outcome::Partial { path, skipped }
        if path == b(&zip) && skipped[0].1 == SkipReason::Symlink), "{outcomes:?}");
    assert_eq!(outcomes[1], Outcome::Done(b(&zip).to_vec()));
    // Another reader agrees.
    let names: Vec<String> = read_back(&zip).into_iter().map(|e| e.0).collect();
    assert_eq!(names, ["dir/", "dir/empty", "dir/hollow/", "dir/photo.jpg", "dir/text.txt", "naïve.md"]);
    assert!(matches!(extract_with(&t, &zip, &[], None), Outcome::Done(_)));
    assert_eq!(fs::read(t.path("out/z/dir/text.txt")).unwrap(), b"words ".repeat(100_000));
    assert_eq!(t.all("out/z"), ["dir/", "dir/empty", "dir/hollow/", "dir/photo.jpg", "dir/text.txt", "naïve.md"]);
    let age = |p: &str| fs::metadata(t.path(p)).unwrap().modified().unwrap();
    let apart = age("s/dir/photo.jpg").duration_since(age("out/z/dir/photo.jpg")).unwrap();
    assert!(apart.as_secs() < 2);
    // A second time keeps both.
    let again = t.ops().compress(&sources[1..], b(&t.path("s")), b"z.zip", |_| {}, &no);
    assert_eq!(again, [Outcome::Done(b(&t.path("s/z (1).zip")).to_vec())]);
}

#[test]
fn a_cancelled_or_failed_compress_leaves_nothing() {
    let t = Temp::new();
    t.file("s/stop-here", &vec![3; 2 << 20]);
    let source = t.path("s/stop-here");
    let cancel = std::sync::Arc::new(AtomicBool::new(false));
    let flag = cancel.clone();
    faults::on_chunk(b"stop-here", move || flag.store(true, SeqCst));
    let outcome = t.ops().compress(&[b(&source)], b(&t.path("s")), b"z.zip", |_| {}, &cancel);
    assert_eq!(outcome, [Outcome::Skipped(SkipReason::Cancelled)]);
    faults::arm(Some(Fault::NoSpace));
    let no = AtomicBool::new(false);
    let outcome = t.ops().compress(&[b(&source)], b(&t.path("s")), b"z.zip", |_| {}, &no);
    faults::arm(None);
    assert_eq!(outcome, [Outcome::Failed(libc::ENOSPC)]);
    assert_eq!(t.all("s"), ["stop-here"]);
}

#[test]
fn zip64_sizes_offsets_and_counts_read_back() {
    let t = Temp::new();
    // Every size and offset past a low limit takes the ZIP64 form.
    let path = t.path("wide.zip");
    let mut zip = Writer::with_limit(fs::File::create(&path).unwrap(), 100);
    let data = b"0123456789".repeat(100);
    for (name, compress) in [("a", false), ("b", true), ("c", false)] {
        let mut rest = &data[..];
        let mut read = |buf: &mut [u8]| Ok(rest.read(buf).unwrap());
        zip.add(name.into(), 0, data.len() as u64, compress, &mut read, &mut |_| Ok(())).unwrap();
    }
    zip.finish().unwrap();
    assert!(read_back(&path).iter().all(|e| e.1 == data));
    assert!(matches!(extract_with(&t, &path, &[], None), Outcome::Done(_)));
    assert_eq!(fs::read(t.path("out/wide/c")).unwrap(), data);
    // More entries than the old end record can count.
    let path = t.path("many.zip");
    let mut zip = Writer::new(fs::File::create(&path).unwrap());
    for i in 0..66_000 {
        zip.add(format!("{i}").into_bytes(), 0, 0, false, &mut |_| Ok(0), &mut |_| Ok(())).unwrap();
    }
    zip.finish().unwrap();
    assert_eq!(list(b(&path), b"", None).unwrap().len(), 66_000);
    assert_eq!(zip::ZipArchive::new(fs::File::open(&path).unwrap()).unwrap().len(), 66_000);
}

#[test]
fn what_the_zip_crate_writes_as_zip64_is_read() {
    let t = Temp::new();
    let path = t.path("z.zip");
    let mut zip = zip::ZipWriter::new(fs::File::create(&path).unwrap());
    let options = zip::write::SimpleFileOptions::default().large_file(true);
    zip.start_file("x", options).unwrap();
    zip.write_all(b"big form").unwrap();
    zip.finish().unwrap();
    assert!(matches!(extract_with(&t, &path, &[], None), Outcome::Done(_)));
    assert_eq!(fs::read(t.path("out/z/x")).unwrap(), b"big form");
}

#[test]
fn a_folder_named_like_a_zip_is_not_a_damaged_one() {
    let t = Temp::new();
    fs::create_dir(t.path("photos.zip")).unwrap();
    assert_eq!(list(b(&t.path("photos.zip")), b"", None).unwrap_err(), libc::EISDIR);
}
