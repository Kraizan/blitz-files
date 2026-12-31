//! Public operations with failures that can't be produced from outside.

use crate::faults::{self, Fault};
use crate::{Conflict, Ops, Outcome, SkipReason};
use std::fs;
use std::os::unix::ffi::OsStrExt;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering::SeqCst};
use std::sync::Arc;

#[path = "../tests/common/dir.rs"]
mod dir;
use dir::{report_rename, shrink, test_dir};

struct Temp(PathBuf);

impl Temp {
    fn new() -> Temp {
        let dir = test_dir().join(format!("blitz-ops-unit-{}", crate::copy::unique()));
        fs::create_dir(&dir).unwrap();
        report_rename(&dir);
        Temp(dir)
    }
    fn ops(&self) -> Ops {
        Ops::new(b(&self.0), b(&self.0.join(".bin"))).unwrap()
    }
    fn file(&self, rel: &str, data: &[u8]) -> PathBuf {
        let path = self.0.join(rel);
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(&path, data).unwrap();
        path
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

fn names(dir: &Path) -> Vec<String> {
    let mut all: Vec<_> = fs::read_dir(dir)
        .map(|d| d.map(|e| e.unwrap().file_name().to_string_lossy().into_owned()).collect())
        .unwrap_or_default();
    all.sort();
    all
}

fn copy(ops: &Ops, src: &[&Path], dst: &Path, mode: Conflict, cancel: &AtomicBool) -> Vec<Outcome> {
    let src: Vec<&[u8]> = src.iter().map(|p| b(p)).collect();
    ops.copy(&src, b(dst), mode, |_| {}, cancel)
}

#[test]
fn failed_record_fsync_moves_nothing() {
    // The record itself, then the folder that names it.
    for fault in [Fault::FileFsync, Fault::DirFsync] {
        let t = Temp::new();
        let a = t.file("a.txt", b"precious");
        // The bin exists already, so the only fsyncs left are the record's.
        fs::create_dir_all(t.0.join(".bin/files")).unwrap();
        fs::create_dir_all(t.0.join(".bin/records")).unwrap();
        faults::arm(Some(fault));
        let result = t.ops().trash(&[b(&a)]);
        faults::arm(None);
        assert_eq!(result, [Outcome::Failed(libc::EIO)]);
        assert_eq!(fs::read(&a).unwrap(), b"precious");
        assert!(names(&t.0.join(".bin/files")).is_empty());
        assert!(names(&t.0.join(".bin/records")).is_empty());
    }
}

#[test]
fn failed_record_fsync_stops_a_replace() {
    let t = Temp::new();
    let a = t.file("src/a", b"new");
    let old = t.file("dst/a", b"old");
    fs::create_dir_all(t.0.join(".bin/files")).unwrap();
    fs::create_dir_all(t.0.join(".bin/records")).unwrap();
    faults::arm(Some(Fault::FileFsync));
    let result = t.ops().move_to(
        &[b(&a)],
        b(&t.0.join("dst")),
        Conflict::Replace,
        |_| {},
        &AtomicBool::new(false),
    );
    faults::arm(None);
    assert_eq!(result, [Outcome::Failed(libc::EIO)]);
    assert_eq!(fs::read(&a).unwrap(), b"new");
    assert_eq!(fs::read(&old).unwrap(), b"old");
}

#[test]
fn failed_file_fsync_publishes_nothing() {
    let t = Temp::new();
    let a = t.file("src/a", b"new");
    t.file("src/folder/x", b"x");
    let old = t.file("dst/a", b"old");
    faults::arm(Some(Fault::FileFsync));
    let result = copy(
        &t.ops(),
        &[&a, &t.0.join("src/folder")],
        &t.0.join("dst"),
        Conflict::Replace,
        &AtomicBool::new(false),
    );
    faults::arm(None);
    assert_eq!(result, [Outcome::Failed(libc::EIO), Outcome::Failed(libc::EIO)]);
    assert_eq!(fs::read(&old).unwrap(), b"old");
    assert_eq!(fs::read(&a).unwrap(), b"new");
    assert_eq!(names(&t.0.join("dst")), ["a"]);
}

#[test]
fn failed_final_fsync_is_unconfirmed_not_failed() {
    let t = Temp::new();
    let a = t.file("src/a", b"new");
    t.file("src/folder/x", b"x");
    fs::create_dir(t.0.join("dst")).unwrap();
    faults::arm(Some(Fault::FinalSync));
    let result = copy(
        &t.ops(),
        &[&a, &t.0.join("src/folder"), &t.0.join("src/missing")],
        &t.0.join("dst"),
        Conflict::Skip,
        &AtomicBool::new(false),
    );
    faults::arm(None);
    for (out, name) in result.iter().zip(["a", "folder"]) {
        let path = b(&t.0.join("dst").join(name)).to_vec();
        assert_eq!(*out, Outcome::Unconfirmed { path, skipped: Vec::new(), error: libc::EIO });
    }
    assert_eq!(result[2], Outcome::Failed(libc::ENOENT));
    assert_eq!(fs::read(t.0.join("dst/a")).unwrap(), b"new");
    assert_eq!(fs::read(t.0.join("dst/folder/x")).unwrap(), b"x");
}

#[test]
fn an_item_is_published_before_the_next_one_is_finished() {
    let t = Temp::new();
    let first = t.file("src/chunk-first", b"1");
    let second = t.file("src/chunk-second", &big(5));
    let dst = t.0.join("dst");
    fs::create_dir(&dst).unwrap();
    let published = dst.join("chunk-first");
    let seen = Arc::new(AtomicBool::new(false));
    let flag = seen.clone();
    let once = AtomicBool::new(false);
    // The second file waits, in the middle, for the first to get its name.
    faults::on_chunk(b"chunk-second", move || {
        if !once.swap(true, SeqCst) {
            for _ in 0..500 {
                if published.exists() {
                    flag.store(true, SeqCst);
                    break;
                }
                std::thread::sleep(std::time::Duration::from_millis(10));
            }
        }
    });
    let ops = t.ops().with_workers(1);
    let result = copy(&ops, &[&first, &second], &dst, Conflict::Skip, &AtomicBool::new(false));
    assert!(result.iter().all(|r| matches!(r, Outcome::Done(_))), "{result:?}");
    assert!(seen.load(SeqCst));
}

#[test]
fn same_names_are_published_in_input_order() {
    let t = Temp::new();
    let slow = t.file("one/same", &big(6));
    // Phone storage takes these for one name; most Linux disks need the letters to agree.
    let name = if t.0.join("ONE").exists() { "SAME" } else { "same" };
    let quick = t.file(&format!("two/{name}"), b"second");
    let dst = t.0.join("dst");
    fs::create_dir(&dst).unwrap();
    let result = copy(&t.ops(), &[&slow, &quick], &dst, Conflict::KeepBoth, &AtomicBool::new(false));
    let kept = |name: &str| Outcome::Done(b(&dst.join(name)).to_vec());
    assert_eq!(result, [kept("same"), kept(&format!("{name} (1)"))]);
}

#[test]
fn concurrent_moves_without_exclusive_rename_destroy_nothing() {
    let t = Temp::new();
    let ops = t.ops();
    let rounds = (500 / shrink()).max(1);
    println!("concurrent moves with the fallback: {rounds} rounds");
    for i in 0..rounds {
        let a = t.file(&format!("a{i}/f"), b"AAAA");
        let c = t.file(&format!("b{i}/f"), b"BBBB");
        let d = t.0.join(format!("d{i}"));
        fs::create_dir(&d).unwrap();
        let gate = std::sync::Barrier::new(2);
        let go = |source: &Path| {
            faults::arm(Some(Fault::NoExclusiveRename));
            gate.wait();
            let one = [b(source)];
            let out = ops.move_to(&one, b(&d), Conflict::Skip, |_| {}, &AtomicBool::new(false));
            faults::arm(None);
            out[0].clone()
        };
        let (x, y) = std::thread::scope(|s| {
            let other = s.spawn(|| go(&a));
            let y = go(&c);
            (other.join().unwrap(), y)
        });
        let done = |o: &Outcome| matches!(o, Outcome::Done(_));
        assert!(done(&x) != done(&y), "round {i}: {x:?} {y:?}");
        let (moved, kept, lost) = if done(&x) { (&a, &c, b"AAAA") } else { (&c, &a, b"BBBB") };
        assert!(!moved.exists() && kept.exists(), "round {i}");
        assert_eq!(fs::read(d.join("f")).unwrap(), lost);
    }
}

#[test]
fn the_fallback_moves_files_and_folders_and_keeps_both() {
    let t = Temp::new();
    let a = t.file("src/f", b"new");
    t.file("src/folder/x", b"x");
    t.file("dst/f", b"old");
    fs::create_dir(t.0.join("dst/folder")).unwrap();
    faults::arm(Some(Fault::NoExclusiveRename));
    let result = t.ops().move_to(
        &[b(&a), b(&t.0.join("src/folder"))],
        b(&t.0.join("dst")),
        Conflict::KeepBoth,
        |_| {},
        &AtomicBool::new(false),
    );
    faults::arm(None);
    assert!(result.iter().all(|r| matches!(r, Outcome::Done(_))), "{result:?}");
    assert_eq!(names(&t.0.join("dst")), ["f", "f (1)", "folder", "folder (1)"]);
    assert_eq!(fs::read(t.0.join("dst/f (1)")).unwrap(), b"new");
    assert_eq!(fs::read(t.0.join("dst/folder (1)/x")).unwrap(), b"x");
    assert!(names(&t.0.join("src")).is_empty());
}

#[test]
fn a_destination_that_moves_just_before_publishing() {
    // move_to, copy and restore, the folder renamed away right before the item gets its name.
    let t = Temp::new();
    let ops = t.ops();
    let hook = |name: &str, dir: PathBuf| {
        let once = AtomicBool::new(false);
        faults::on_chunk(name.as_bytes(), move || {
            if !once.swap(true, SeqCst) {
                fs::rename(&dir, dir.with_extension("gone")).unwrap();
            }
        });
    };
    let no = AtomicBool::new(false);
    for (name, copying) in [("moved-away", false), ("copied-away", true)] {
        let a = t.file(&format!("src/{name}"), b"data");
        let d = t.0.join(format!("to-{name}"));
        fs::create_dir(&d).unwrap();
        hook(name, d.clone());
        let result = if copying {
            ops.copy(&[b(&a)], b(&d), Conflict::Skip, |_| {}, &no)
        } else {
            ops.move_to(&[b(&a)], b(&d), Conflict::Skip, |_| {}, &no)
        };
        assert_eq!(result, [Outcome::Failed(libc::ESTALE)]);
        assert_eq!(fs::read(&a).unwrap(), b"data");
        assert!(names(&d.with_extension("gone")).is_empty());
    }
    let a = t.file("home/restored-away", b"data");
    ops.trash(&[b(&a)]);
    let id = ops.list_trash().unwrap().remove(0).id;
    hook("restored-away", t.0.join("home"));
    assert_eq!(ops.restore(&[&id], Conflict::Skip), [Outcome::Failed(libc::ESTALE)]);
    assert_eq!(ops.list_trash().unwrap().len(), 1);
    assert!(matches!(ops.restore(&[&id], Conflict::Skip)[0], Outcome::Done(_)));
    assert_eq!(fs::read(&a).unwrap(), b"data");
}

#[test]
fn a_folder_moved_out_of_the_bin_while_it_is_deleted_keeps_its_contents() {
    // As another process would: the hook moves either the whole item or a folder inside it.
    for inner in [false, true] {
        let t = Temp::new();
        let ops = t.ops();
        let entry = if inner { "moved-inner" } else { "moved-whole" };
        for i in 0..50 {
            t.file(&format!("album/sub/{entry}{i}"), b"photo");
        }
        ops.trash(&[b(&t.0.join("album"))]);
        let id = ops.list_trash().unwrap().remove(0).id;
        let files = t.0.join(".bin/files");
        let out = t.0.join("rescued");
        let target = out.clone();
        for i in 0..50 {
            let (files, target) = (files.clone(), target.clone());
            faults::on_chunk(format!("{entry}{i}").as_bytes(), move || {
                if target.exists() {
                    return;
                }
                let item = fs::read_dir(&files).unwrap().next().unwrap().unwrap().path();
                let folder = if inner { item.join("sub") } else { item };
                fs::rename(folder, &target).unwrap();
            });
        }
        let result = ops.delete_forever(&[&id]);
        assert_eq!(result, [Outcome::Failed(libc::EAGAIN)]);
        let kept = if inner { out } else { out.join("sub") };
        assert_eq!(names(&kept).len(), 50);
    }
}

#[test]
fn an_unreadable_record_is_not_a_missing_one() {
    let t = Temp::new();
    let ops = t.ops();
    let a = t.file("a", b"a");
    ops.trash(&[b(&a)]);
    let id = ops.list_trash().unwrap().remove(0).id;
    faults::arm(Some(Fault::RecordRead));
    let listed = ops.list_trash().unwrap();
    let restored = ops.restore(&[&id], Conflict::Skip);
    faults::arm(None);
    assert_eq!(listed[0].record_error, Some(libc::EIO));
    assert_eq!(listed[0].original_path, None);
    assert_eq!(restored, [Outcome::Failed(libc::EIO)]);
    assert!(matches!(ops.restore(&[&id], Conflict::Skip)[0], Outcome::Done(_)));
}

#[test]
fn full_volume_is_refused_before_writing() {
    let t = Temp::new();
    let a = t.file("src/a", b"data");
    fs::create_dir(t.0.join("dst")).unwrap();
    faults::arm(Some(Fault::NoSpace));
    let result =
        copy(&t.ops(), &[&a], &t.0.join("dst"), Conflict::Skip, &AtomicBool::new(false));
    faults::arm(None);
    assert_eq!(result, [Outcome::Failed(libc::ENOSPC)]);
    assert!(names(&t.0.join("dst")).is_empty());
    assert_eq!(fs::read(&a).unwrap(), b"data");
}

#[test]
fn without_exclusive_rename_nothing_is_overwritten() {
    let t = Temp::new();
    let a = t.file("src/a", b"new");
    let old = t.file("dst/a", b"old");
    let free = t.file("src/b", b"bee");
    faults::arm(Some(Fault::NoExclusiveRename));
    let result = t.ops().move_to(
        &[b(&a), b(&free)],
        b(&t.0.join("dst")),
        Conflict::Skip,
        |_| {},
        &AtomicBool::new(false),
    );
    faults::arm(None);
    assert_eq!(result[0], Outcome::Skipped(SkipReason::Exists));
    assert!(matches!(result[1], Outcome::Done(_)));
    assert_eq!(fs::read(&old).unwrap(), b"old");
    assert_eq!(fs::read(&a).unwrap(), b"new");
    assert_eq!(fs::read(t.0.join("dst/b")).unwrap(), b"bee");
}

fn big(seed: u8) -> Vec<u8> {
    (0..3 * 1024 * 1024 + 17).map(|i| (i % 251) as u8 ^ seed).collect()
}

#[test]
fn cancel_in_the_middle_of_a_file() {
    let t = Temp::new();
    let data = big(1);
    let a = t.file("src/cancel-mid-file", &data);
    let old = t.file("dst/cancel-mid-file", b"old");
    let cancel = Arc::new(AtomicBool::new(false));
    let flag = cancel.clone();
    faults::on_chunk(b"cancel-mid-file", move || flag.store(true, SeqCst));
    let result = copy(&t.ops(), &[&a], &t.0.join("dst"), Conflict::Replace, &cancel);
    assert_eq!(result, [Outcome::Skipped(SkipReason::Cancelled)]);
    assert_eq!(fs::read(&a).unwrap(), data);
    assert_eq!(fs::read(&old).unwrap(), b"old");
    assert_eq!(names(&t.0.join("dst")), ["cancel-mid-file"]);
}

#[test]
fn cancel_in_the_middle_of_a_folder_keeps_finished_items() {
    let t = Temp::new();
    let first = t.file("src/first", b"finished");
    let data = big(2);
    t.file("src/folder/one", b"1");
    t.file("src/folder/sub/cancel-mid-folder", &data);
    fs::create_dir(t.0.join("dst")).unwrap();
    let cancel = Arc::new(AtomicBool::new(false));
    let flag = cancel.clone();
    faults::on_chunk(b"cancel-mid-folder", move || flag.store(true, SeqCst));
    // One worker, so the first item is certainly finished before the folder.
    let ops = t.ops().with_workers(1);
    let result =
        copy(&ops, &[&first, &t.0.join("src/folder")], &t.0.join("dst"), Conflict::Skip, &cancel);
    assert!(matches!(result[0], Outcome::Done(_)));
    assert_eq!(result[1], Outcome::Skipped(SkipReason::Cancelled));
    assert_eq!(names(&t.0.join("dst")), ["first"]);
    assert_eq!(fs::read(t.0.join("dst/first")).unwrap(), b"finished");
    assert_eq!(fs::read(&first).unwrap(), b"finished");
    assert_eq!(fs::read(t.0.join("src/folder/one")).unwrap(), b"1");
    assert_eq!(fs::read(t.0.join("src/folder/sub/cancel-mid-folder")).unwrap(), data);
}

#[test]
fn source_that_grows_is_not_published() {
    let t = Temp::new();
    let data = big(3);
    let a = t.file("src/grows", &data);
    fs::create_dir(t.0.join("dst")).unwrap();
    let path = a.clone();
    let once = AtomicBool::new(false);
    faults::on_chunk(b"grows", move || {
        if !once.swap(true, SeqCst) {
            use std::io::Write;
            fs::OpenOptions::new().append(true).open(&path).unwrap().write_all(b"more").unwrap();
        }
    });
    let result =
        copy(&t.ops(), &[&a], &t.0.join("dst"), Conflict::Skip, &AtomicBool::new(false));
    assert_eq!(result, [Outcome::Failed(libc::ESTALE)]);
    assert!(names(&t.0.join("dst")).is_empty());
    assert_eq!(fs::read(&a).unwrap(), [data, b"more".to_vec()].concat());
}

#[test]
fn source_that_disappears_from_a_folder() {
    let t = Temp::new();
    let data = big(4);
    t.file("src/folder/vanisher-trigger", &data);
    fs::create_dir(t.0.join("dst")).unwrap();
    let folder = t.0.join("src/folder");
    let victim = folder.clone();
    faults::on_chunk(b"vanisher-trigger", move || {
        // Removes the sibling that was listed but not yet copied, or the trigger's own name.
        for entry in fs::read_dir(&victim).unwrap() {
            let _ = fs::remove_file(entry.unwrap().path());
        }
    });
    t.file("src/folder/z-sibling", b"sibling");
    let result = copy(
        &t.ops().with_workers(1),
        &[&folder],
        &t.0.join("dst"),
        Conflict::Skip,
        &AtomicBool::new(false),
    );
    assert!(matches!(result[0], Outcome::Failed(_)), "{result:?}");
    assert!(names(&t.0.join("dst")).is_empty());
}

#[test]
fn records_round_trip_and_reject_damage() {
    use crate::trash::{decode, encode, Entry};
    let entries = vec![Entry { id: b"i".to_vec(), path: b"a\nb/\xff".to_vec(), kind: 1 }];
    let data = encode(7, &entries);
    assert_eq!(decode(&data), Some((7, entries)));
    for i in 0..data.len() {
        let mut bad = data.clone();
        bad[i] ^= 1;
        assert_eq!(decode(&bad), None);
        assert_eq!(decode(&data[..i]), None);
    }
}

/// Runs `action` the first time the hook point `name` is reached.
fn once(name: &str, action: impl Fn() + Send + Sync + 'static) {
    let fired = AtomicBool::new(false);
    faults::on_chunk(name.as_bytes(), move || {
        if !fired.swap(true, SeqCst) {
            action();
        }
    });
}

#[test]
fn a_private_name_is_claimed_while_it_is_being_deleted() {
    let t = Temp::new();
    let ops = t.ops();
    for i in 0..5 {
        t.file(&format!("album/claimed{i}"), b"x");
    }
    ops.trash(&[b(&t.0.join("album"))]);
    let id = ops.list_trash().unwrap().remove(0).id;
    let out = t.0.join("out");
    fs::create_dir(&out).unwrap();
    let other = Arc::new(std::sync::Mutex::new(Vec::new()));
    for i in 0..5 {
        let (root, out, other) = (t.0.clone(), out.clone(), other.clone());
        let fired = Arc::new(AtomicBool::new(false));
        faults::on_chunk(format!("claimed{i}").as_bytes(), move || {
            if fired.swap(true, SeqCst) || !other.lock().unwrap().is_empty() {
                return;
            }
            let ops = Ops::new(b(&root), b(&root.join(".bin"))).unwrap();
            let item = ops.list_trash().unwrap().remove(0);
            assert!(item.incomplete && item.original_path.is_some());
            // From inside the deletion it can only be refused; another thread waits.
            let here = ops.restore_to(&[&item.id], b(&out), Conflict::Skip);
            assert_eq!(here, [Outcome::Failed(libc::EBUSY)]);
            let out = out.clone();
            other.lock().unwrap().push(std::thread::spawn(move || {
                ops.restore_to(&[&item.id], b(&out), Conflict::Skip)
            }));
        });
    }
    assert!(matches!(ops.delete_forever(&[&id])[0], Outcome::Done(_)));
    let waited = other.lock().unwrap().pop().unwrap().join().unwrap();
    assert_eq!(waited, [Outcome::Failed(libc::ENOENT)]);
    assert!(names(&out).is_empty());
}

#[test]
fn a_destination_moved_as_the_item_arrives_says_where_it_is() {
    for copying in [false, true] {
        let t = Temp::new();
        let name = if copying { "stranded-copy" } else { "stranded-move" };
        let a = t.file(&format!("src/{name}"), b"mine");
        let (dst, moved) = (t.0.join("dst"), t.0.join("moved"));
        fs::create_dir(&dst).unwrap();
        let (d, m, source) = (dst.clone(), moved.clone(), a.clone());
        once(&format!("after:{name}"), move || {
            fs::rename(&d, &m).unwrap();
            // Whatever the item would be taken back to is in use again.
            if !copying {
                fs::write(&source, b"new at the source").unwrap();
            }
        });
        let ops = t.ops();
        let no = AtomicBool::new(false);
        let result = if copying {
            ops.copy(&[b(&a)], b(&dst), Conflict::Skip, |_| {}, &no)
        } else {
            ops.move_to(&[b(&a)], b(&dst), Conflict::Skip, |_| {}, &no)
        };
        if copying {
            // The copy can be taken back, so it is, and removed.
            assert_eq!(result, [Outcome::Failed(libc::ESTALE)]);
            assert!(names(&moved).is_empty());
            assert_eq!(fs::read(&a).unwrap(), b"mine");
        } else {
            let path = b(&moved.join(name)).to_vec();
            let stranded =
                Outcome::Unconfirmed { path, skipped: Vec::new(), error: libc::ESTALE };
            assert_eq!(result, [stranded]);
            assert_eq!(fs::read(moved.join(name)).unwrap(), b"mine");
            assert_eq!(fs::read(&a).unwrap(), b"new at the source");
        }
    }
}

#[test]
fn another_apps_file_is_not_taken_back() {
    let t = Temp::new();
    let a = t.file("src/swapped-out", b"mine");
    let (dst, moved) = (t.0.join("dst"), t.0.join("moved"));
    fs::create_dir(&dst).unwrap();
    let (d, m) = (dst.clone(), moved.clone());
    once("after:swapped-out", move || {
        fs::rename(&d, &m).unwrap();
        fs::write(m.join("theirs"), b"theirs").unwrap();
        fs::rename(m.join("theirs"), m.join("swapped-out")).unwrap();
    });
    let no = AtomicBool::new(false);
    let result = t.ops().move_to(&[b(&a)], b(&dst), Conflict::Skip, |_| {}, &no);
    assert_eq!(result, [Outcome::Failed(libc::ESTALE)]);
    assert!(!a.exists());
    assert_eq!(fs::read(moved.join("swapped-out")).unwrap(), b"theirs");
}

/// A move with the fallback that stops where a kill would, with the placeholder written down.
fn die_at_placeholder(t: &Temp, name: &str) -> (PathBuf, PathBuf) {
    let a = t.file(&format!("src/{name}"), b"real");
    fs::create_dir_all(t.0.join("dst")).unwrap();
    once(&format!("ph:{name}"), || panic!("killed"));
    let ops = t.ops();
    faults::arm(Some(Fault::NoExclusiveRename));
    let died = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        ops.move_to(&[b(&a)], b(&t.0.join("dst")), Conflict::Skip, |_| {}, &AtomicBool::new(false))
    }));
    faults::arm(None);
    assert!(died.is_err());
    let placeholder = t.0.join("dst").join(name);
    assert_eq!(fs::read(&placeholder).unwrap(), b"");
    (a, placeholder)
}

#[test]
fn a_placeholder_left_by_a_kill_is_removed_at_the_next_start() {
    let t = Temp::new();
    let (a, placeholder) = die_at_placeholder(&t, "killed-clean");
    t.ops();
    assert!(!placeholder.exists());
    assert_eq!(fs::read(&a).unwrap(), b"real");
    assert!(names(&t.0.join(".bin/reserved")).is_empty());
    assert!(names(&t.0.join(".bin/files")).is_empty());
}

#[test]
fn a_placeholder_that_changed_since_is_left_alone() {
    // Written to, only touched, or another empty file under the name.
    for (i, name) in ["killed-written", "killed-touched", "killed-replaced"].iter().enumerate() {
        let t = Temp::new();
        let (_, placeholder) = die_at_placeholder(&t, name);
        match i {
            0 => fs::write(&placeholder, b"theirs").unwrap(),
            1 => {
                let file = fs::File::options().write(true).open(&placeholder).unwrap();
                file.set_modified(std::time::UNIX_EPOCH).unwrap();
            }
            _ => {
                let other = t.file("other", b"");
                fs::rename(other, &placeholder).unwrap();
            }
        }
        t.ops();
        assert!(placeholder.exists(), "{name}");
        assert!(names(&t.0.join(".bin/reserved")).is_empty());
    }
}

#[test]
fn a_file_that_appears_before_a_folder_rename_stays() {
    let t = Temp::new();
    t.file("src/late-target/x", b"x");
    fs::create_dir(t.0.join("dst")).unwrap();
    let theirs = t.0.join("dst/late-target");
    let path = theirs.clone();
    once("dir:late-target", move || fs::write(&path, b"theirs").unwrap());
    faults::arm(Some(Fault::NoExclusiveRename));
    let result = t.ops().move_to(
        &[b(&t.0.join("src/late-target"))],
        b(&t.0.join("dst")),
        Conflict::Skip,
        |_| {},
        &AtomicBool::new(false),
    );
    faults::arm(None);
    assert_eq!(result, [Outcome::Skipped(SkipReason::Exists)]);
    assert_eq!(fs::read(&theirs).unwrap(), b"theirs");
}

#[test]
fn a_folder_replaced_under_its_name_is_noticed() {
    // The source folder, then the temporary one, swapped for another while it is copied.
    for temporary in [false, true] {
        let t = Temp::new();
        let name = if temporary { "swap-temp" } else { "swap-source" };
        t.file(&format!("src/folder/sub/{name}"), &big(7));
        let dst = t.0.join("dst");
        fs::create_dir(&dst).unwrap();
        let folder = t.0.join("src/folder");
        let (f, d, aside) = (folder.clone(), dst.clone(), t.0.join("aside"));
        once(name, move || {
            let victim = if temporary {
                d.join(&names(&d)[0]).join("sub")
            } else {
                f.join("sub")
            };
            fs::rename(&victim, &aside).unwrap();
            fs::create_dir(&victim).unwrap();
        });
        let result = copy(&t.ops(), &[&folder], &dst, Conflict::Skip, &AtomicBool::new(false));
        assert_eq!(result, [Outcome::Failed(libc::ESTALE)], "{name}");
        assert!(!dst.join("folder").exists());
    }
}

#[test]
fn a_merge_on_one_volume_survives_every_failure() {
    for fault in [Fault::FileFsync, Fault::DirFsync, Fault::FinalSync, Fault::NoSpace] {
        for moving in [false, true] {
            let t = Temp::new();
            t.file("src/a/same", b"new");
            t.file("src/a/fresh", b"fresh");
            t.file("dst/a/same", b"old");
            fs::create_dir_all(t.0.join(".bin/files")).unwrap();
            fs::create_dir_all(t.0.join(".bin/records")).unwrap();
            let ops = t.ops();
            faults::arm(Some(fault));
            let out = ops.merge(
                &ops, moving, &[b(&t.0.join("src/a"))], b(&t.0.join("dst")),
                Conflict::MergeReplace, |_| {}, &AtomicBool::new(false),
            );
            faults::arm(None);
            // Every file is somewhere: at the source, at the destination or in the bin.
            let mut found = Vec::new();
            let mut todo = vec![t.0.clone()];
            while let Some(dir) = todo.pop() {
                for entry in fs::read_dir(dir).unwrap() {
                    let path = entry.unwrap().path();
                    if path.is_dir() {
                        todo.push(path);
                    } else {
                        found.push(fs::read(&path).unwrap());
                    }
                }
            }
            for data in ["new", "fresh", "old"] {
                assert!(found.iter().any(|d| d == data.as_bytes()), "{data} {moving} {out:?}");
            }
        }
    }
}

#[test]
fn a_merge_move_without_the_exclusive_rename_is_the_same() {
    let t = Temp::new();
    t.file("src/a/same", b"new");
    t.file("src/a/sub/fresh", b"fresh");
    t.file("dst/a/same", b"old");
    let ops = t.ops();
    faults::arm(Some(Fault::NoExclusiveRename));
    let out = ops.merge(
        &ops, true, &[b(&t.0.join("src/a"))], b(&t.0.join("dst")),
        Conflict::MergeKeepBoth, |_| {}, &AtomicBool::new(false),
    );
    faults::arm(None);
    assert!(matches!(out[0], Outcome::Done(_)), "{out:?}");
    assert_eq!(names(&t.0.join("dst/a")), ["same", "same (1)", "sub"]);
    assert!(!t.0.join("src/a").exists());
}
