//! Copy and move results, progress, cancel and failures.

mod common;

use blitz_ops::{Conflict, Outcome, Progress, SkipReason};
use common::*;
use std::fs;
use std::sync::atomic::{AtomicBool, Ordering::SeqCst};

#[test]
fn a_tree_is_copied_exactly() {
    let t = Temp::new();
    let ops = t.ops();
    let big: Vec<u8> = (0..5_000_001u32).map(|i| (i % 253) as u8).collect();
    t.file("src/tree/big", &big);
    t.file("src/tree/empty", b"");
    t.dir("src/tree/a/b/c");
    for i in 0..200 {
        t.file(&format!("src/tree/a/{}/f{i}", i % 7), format!("file {i}").as_bytes());
    }
    let old = std::time::UNIX_EPOCH + std::time::Duration::new(1_000_000_000, 123_000_000);
    for rel in ["src/tree/big", "src/tree/a/b"] {
        fs::File::open(t.path(rel)).unwrap().set_modified(old).unwrap();
    }
    let dest = t.dir("dst");
    let mut seen: Vec<Progress> = Vec::new();
    let out = ops.copy(
        &[b(&t.path("src/tree"))],
        b(&dest),
        Conflict::Skip,
        |p| seen.push(p),
        &AtomicBool::new(false),
    );
    let made = done(&out[0]);
    assert_eq!(read(&made.join("big")), big);
    assert_eq!(read(&made.join("empty")), b"");
    assert!(made.join("a/b/c").is_dir());
    for i in 0..200 {
        assert_eq!(read(&made.join(format!("a/{}/f{i}", i % 7))), format!("file {i}").as_bytes());
    }
    for rel in ["big", "a/b"] {
        assert_eq!(fs::metadata(made.join(rel)).unwrap().modified().unwrap(), old, "{rel}");
    }
    let last = seen.last().unwrap();
    assert_eq!((last.files_done, last.files_total), (202, 202));
    assert_eq!(last.bytes_done, last.bytes_total);
    assert_eq!(names(&dest), ["tree"]);
}

#[test]
fn results_are_per_item_in_order() {
    let t = Temp::new();
    if !symlinks_work(&t) {
        return;
    }
    let ops = t.ops();
    let a = t.file("s/a", b"a");
    let c = t.file("s/c", b"c");
    let pipe = t.path("s/pipe");
    let c_path = std::ffi::CString::new(b(&pipe)).unwrap();
    // SAFETY: a valid C string.
    assert_eq!(unsafe { libc::mkfifo(c_path.as_ptr(), 0o600) }, 0);
    let gone = t.path("s/gone");
    let dest = t.dir("dst");
    let out = copy(&ops, &[&a, &gone, &pipe, &c], &dest, Conflict::Skip);
    done(&out[0]);
    assert_eq!(out[1], Outcome::Failed(libc::ENOENT));
    assert_eq!(out[2], Outcome::Skipped(SkipReason::Special));
    done(&out[3]);
    assert_eq!(read(&dest.join("a")), b"a");
    assert_eq!(read(&dest.join("c")), b"c");
}

#[test]
fn a_source_that_disappears_before_its_turn() {
    let t = Temp::new();
    let ops = t.ops();
    t.file("src/d/a", b"a");
    t.file("src/d/b", b"b");
    let dest = t.dir("dst");
    let old = t.file("dst/d", b"existing");
    let out = ops.copy(
        &[b(&t.path("src/d"))],
        b(&dest),
        Conflict::Replace,
        |p| {
            if p.files_done == 0 {
                let _ = fs::remove_file(t.path("src/d/b"));
            }
        },
        &AtomicBool::new(false),
    );
    assert_eq!(out, [Outcome::Failed(libc::ENOENT)]);
    assert_eq!(read(&old), b"existing");
    assert_eq!(read(&t.path("src/d/a")), b"a");
    assert_eq!(names(&dest), ["d"]);
    assert!(ops.list_trash().unwrap().is_empty());
}

#[test]
fn unreadable_file_fails_the_whole_folder() {
    let t = Temp::new();
    if !modes_work(&t) {
        return;
    }
    let ops = t.ops();
    t.file("src/d/a", b"a");
    let locked = t.file("src/d/locked", b"locked");
    mode(&locked, 0o000);
    let dest = t.dir("dst");
    let out = copy(&ops, &[&t.path("src/d")], &dest, Conflict::Skip);
    mode(&locked, 0o644);
    assert_eq!(out, [Outcome::Failed(libc::EACCES)]);
    assert!(names(&dest).is_empty());
    assert_eq!(read(&locked), b"locked");
}

#[test]
fn an_unwritable_destination() {
    let t = Temp::new();
    if !modes_work(&t) {
        return;
    }
    let ops = t.ops();
    let a = t.file("src/a", b"a");
    t.file("src/d/f", b"f");
    let d = t.path("src/d");
    let old = t.file("dst/a", b"old");
    mode(&t.path("dst"), 0o555);
    for op in [copy, mv] {
        for conflict in [Conflict::KeepBoth, Conflict::Replace] {
            let out = op(&ops, &[&a, &d], &t.path("dst"), conflict);
            assert!(out.iter().all(|o| matches!(o, Outcome::Failed(_))), "{out:?}");
        }
    }
    assert_eq!(read(&old), b"old");
    assert_eq!(read(&a), b"a");
    assert_eq!(read(&d.join("f")), b"f");
    assert_eq!(names(&t.path("dst")), ["a"]);
    assert!(ops.list_trash().unwrap().is_empty());
}

#[test]
fn cancel_before_and_between_items() {
    let t = Temp::new();
    let ops = t.ops();
    let a = t.file("src/a", b"a");
    let c = t.file("src/c", b"c");
    let dest = t.dir("dst");
    let cancel = AtomicBool::new(true);
    let cancelled = Outcome::Skipped(SkipReason::Cancelled);
    let sources = [b(&a), b(&c)];
    for out in [
        ops.copy(&sources, b(&dest), Conflict::Skip, |_| {}, &cancel),
        ops.move_to(&sources, b(&dest), Conflict::Skip, |_| {}, &cancel),
    ] {
        assert_eq!(out, [cancelled.clone(), cancelled.clone()]);
    }
    assert!(names(&dest).is_empty());

    cancel.store(false, SeqCst);
    let out = ops.move_to(&sources, b(&dest), Conflict::Skip, |_| cancel.store(true, SeqCst), &cancel);
    // The first callback comes before the first item.
    assert_eq!(out, [cancelled.clone(), cancelled.clone()]);
    assert_eq!(read(&a), b"a");
    assert_eq!(read(&c), b"c");
}
