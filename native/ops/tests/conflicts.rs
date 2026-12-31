//! Every conflict mode, for files and folders, in copy, move_to and restore.

mod common;

use blitz_ops::{Conflict, Ops, Outcome, SkipReason};
use common::*;
use std::fs;
use std::path::Path;

#[derive(Clone, Copy)]
enum Op {
    Copy,
    Move,
    Restore,
}

/// An item called `thing.ext` is put where another of that name already exists.
fn run(op: Op, folder: bool, mode: Conflict) {
    let t = Temp::new();
    let ops = t.ops();
    let make = |rel: &str, data: &[u8]| {
        if folder {
            t.file(&format!("{rel}/inner.txt"), data);
        } else {
            t.file(rel, data);
        }
    };
    let content = |path: &Path| {
        read(&if folder { path.join("inner.txt") } else { path.to_path_buf() })
    };

    let dest = t.dir("dst");
    let target = dest.join("thing.ext");
    let (source, outcome) = match op {
        Op::Copy | Op::Move => {
            make("src/thing.ext", b"incoming");
            make("dst/thing.ext", b"existing");
            let source = t.path("src/thing.ext");
            let f = if matches!(op, Op::Copy) { copy } else { mv };
            let outcome = f(&ops, &[&source], &dest, mode);
            (source, outcome)
        }
        Op::Restore => {
            make("dst/thing.ext", b"incoming");
            done(&trash(&ops, &[&target])[0]);
            make("dst/thing.ext", b"existing");
            let id = ids(&ops).remove(0);
            let source = t.path(".bin/files").join(p(&id));
            (source, ops.restore(&[id], mode))
        }
    };
    let source_kept = |why: &str| assert_eq!(content(&source), b"incoming", "{why}");

    match mode {
        Conflict::Skip => {
            assert_eq!(outcome, [Outcome::Skipped(SkipReason::Exists)]);
            assert_eq!(content(&target), b"existing");
            source_kept("skip");
            assert_eq!(names(&dest), ["thing.ext"]);
        }
        Conflict::KeepBoth => {
            let numbered = if folder { "thing.ext (1)" } else { "thing (1).ext" };
            assert_eq!(done(&outcome[0]), dest.join(numbered));
            assert_eq!(content(&dest.join(numbered)), b"incoming");
            assert_eq!(content(&target), b"existing");
            match op {
                Op::Copy => source_kept("copy"),
                _ => assert!(!exists(&source)),
            }
        }
        // merge.rs has these.
        Conflict::MergeSkip | Conflict::MergeKeepBoth | Conflict::MergeReplace => unreachable!(),
        Conflict::Replace => {
            assert_eq!(done(&outcome[0]), target);
            assert_eq!(content(&target), b"incoming");
            assert_eq!(names(&dest), ["thing.ext"]);
            match op {
                Op::Copy => source_kept("copy"),
                _ => assert!(!exists(&source)),
            }
            // The replaced item is in the bin, whole, and can come back.
            let bin = ops.list_trash().unwrap();
            assert_eq!(bin.len(), 1);
            assert_eq!(bin[0].original_path.as_deref(), Some(b(&target)));
            assert_eq!(content(&t.path(".bin/files").join(p(&bin[0].id))), b"existing");
            let back = ops.restore(&[bin[0].id.clone()], Conflict::KeepBoth);
            assert_eq!(content(&done(&back[0])), b"existing");
        }
    }
}

macro_rules! cases {
    ($($name:ident: $op:ident, $folder:literal;)*) => {$(
        #[test]
        fn $name() {
            for mode in [Conflict::Skip, Conflict::KeepBoth, Conflict::Replace] {
                run(Op::$op, $folder, mode);
            }
        }
    )*};
}

cases! {
    copy_file: Copy, false;
    copy_folder: Copy, true;
    move_file: Move, false;
    move_folder: Move, true;
    restore_file: Restore, false;
    restore_folder: Restore, true;
}

#[test]
fn keep_both_counts_up_and_handles_names_without_extension() {
    let t = Temp::new();
    let ops = t.ops();
    let a = t.file("src/.hidden", b"1");
    let c = t.file("src/plain", b"2");
    let dest = t.dir("dst");
    for round in 0..3 {
        let out = copy(&ops, &[&a, &c], &dest, Conflict::KeepBoth);
        assert_eq!(read(&done(&out[0])), b"1", "round {round}");
        assert_eq!(read(&done(&out[1])), b"2");
    }
    assert_eq!(
        names(&dest),
        [".hidden", ".hidden (1)", ".hidden (2)", "plain", "plain (1)", "plain (2)"]
    );
}

#[test]
fn keep_both_shortens_a_255_byte_name() {
    let t = Temp::new();
    let name = format!("{}.txt", "n".repeat(251));
    let a = t.file(&format!("src/{name}"), b"new");
    let old = t.file(&format!("dst/{name}"), b"old");
    let out = copy(&t.ops(), &[&a], &t.path("dst"), Conflict::KeepBoth);
    let made = done(&out[0]);
    assert_eq!(made.file_name().unwrap().len(), 255);
    assert_eq!(read(&made), b"new");
    assert_eq!(read(&old), b"old");
}

#[test]
fn a_folder_replaces_a_file_and_the_file_survives() {
    let t = Temp::new();
    let ops = t.ops();
    t.file("src/x/inner", b"folder");
    let old = t.file("dst/x", b"file");
    done(&copy(&ops, &[&t.path("src/x")], &t.path("dst"), Conflict::Replace)[0]);
    assert_eq!(read(&old.join("inner")), b"folder");
    let id = ids(&ops).remove(0);
    assert_eq!(read(&t.path(".bin/files").join(p(&id))), b"file");
}

#[test]
fn an_item_onto_itself_is_never_harmed() {
    let t = Temp::new();
    if !symlinks_work(&t) {
        return;
    }
    let ops = t.ops();
    let a = t.file("d/a.txt", b"only copy");
    t.file("d/folder/f", b"inside");
    let folder = t.path("d/folder");
    let dest = t.path("d");
    let skipped = [
        Outcome::Skipped(SkipReason::SameItem),
        Outcome::Skipped(SkipReason::SameItem),
    ];
    for mode in [Conflict::Skip, Conflict::Replace] {
        assert_eq!(copy(&ops, &[&a, &folder], &dest, mode), skipped);
    }
    for mode in [Conflict::Skip, Conflict::KeepBoth, Conflict::Replace] {
        assert_eq!(mv(&ops, &[&a, &folder], &dest, mode), skipped);
    }
    let out = copy(&ops, &[&a, &folder], &dest, Conflict::KeepBoth);
    assert_eq!(read(&done(&out[0])), b"only copy");
    assert_eq!(read(&done(&out[1]).join("f")), b"inside");
    assert_eq!(read(&a), b"only copy");
    assert_eq!(read(&folder.join("f")), b"inside");
    assert!(ops.list_trash().unwrap().is_empty());

    // A hard link to the source is the same file.
    let link = t.dir("e").join("a.txt");
    fs::hard_link(&a, &link).unwrap();
    assert_eq!(
        copy(&ops, &[&a], &t.path("e"), Conflict::Replace),
        [Outcome::Skipped(SkipReason::SameItem)]
    );
    assert_eq!(read(&link), b"only copy");
}

#[test]
fn replace_never_bins_a_folder_that_holds_the_source() {
    let t = Temp::new();
    let ops: Ops = t.ops();
    let inner = t.file("d/name/name", b"deep");
    for f in [copy, mv] {
        let out = f(&ops, &[&inner], &t.path("d"), Conflict::Replace);
        assert_eq!(out, [Outcome::Failed(libc::EINVAL)]);
    }
    assert_eq!(read(&inner), b"deep");
    assert_eq!(names(&t.path("d")), ["name"]);
    assert!(ops.list_trash().unwrap().is_empty());
}

#[test]
fn two_sources_of_one_name_in_one_batch() {
    let t = Temp::new();
    let ops = t.ops();
    let a = t.file("one/f", b"first");
    let c = t.file("two/f", b"second");
    let dest = t.dir("dst");
    let out = copy(&ops, &[&a, &c], &dest, Conflict::Skip);
    assert_eq!(read(&done(&out[0])), b"first");
    assert_eq!(out[1], Outcome::Skipped(SkipReason::Exists));
    let out = mv(&ops, &[&a, &c], &dest, Conflict::Replace);
    done(&out[0]);
    done(&out[1]);
    assert_eq!(read(&dest.join("f")), b"second");
    // Both "first"s are in the bin: the copied one and the moved one.
    let kept: Vec<_> = ids(&ops).iter().map(|i| read(&t.path(".bin/files").join(p(i)))).collect();
    assert_eq!(kept, [b"first".to_vec(), b"first".to_vec()]);
}
