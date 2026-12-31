//! Taking back a move or a rename.

mod common;

use blitz_ops::{Conflict, Outcome, SkipReason};
use common::*;
use std::fs;

#[test]
fn a_moved_file_and_folder_go_back() {
    let t = Temp::new();
    let ops = t.ops();
    let file = t.file("src/a.txt", b"a");
    t.file("src/folder/x", b"x");
    let folder = t.path("src/folder");
    let dst = t.dir("dst");
    let stamps = [ops.stamp(b(&file)), ops.stamp(b(&folder))];
    let out = mv(&ops, &[&file, &folder], &dst, Conflict::Skip);
    // Something added to a moved folder goes back with it: it is the same folder.
    fs::write(dst.join("folder/later"), "l").unwrap();
    for ((now, stamp), was) in out.iter().zip(&stamps).zip([&file, &folder]) {
        let back = ops.put_back(b(&done(now)), stamp, b(was));
        assert_eq!(done(&back), *was);
    }
    assert!(names(&dst).is_empty());
    assert_eq!(names(&t.path("src/folder")), ["later", "x"]);
}

#[test]
fn a_kept_both_move_goes_back_under_the_old_name() {
    let t = Temp::new();
    let ops = t.ops();
    let file = t.file("src/a.txt", b"mine");
    let other = t.file("dst/a.txt", b"theirs");
    let stamp = ops.stamp(b(&file));
    let now = done(&mv(&ops, &[&file], &t.path("dst"), Conflict::KeepBoth)[0]);
    assert_eq!(done(&ops.put_back(b(&now), &stamp, b(&file))), file);
    assert_eq!(read(&file), b"mine");
    assert_eq!(read(&other), b"theirs");
    assert!(!exists(&now));
}

#[test]
fn a_rename_goes_back_also_one_of_case_alone() {
    let t = Temp::new();
    let ops = t.ops();
    for (old, new) in [("a.txt", "b.txt"), ("case.txt", "CASE.txt")] {
        let file = t.file(old, b"1");
        let stamp = ops.stamp(b(&file));
        let now = p(&ops.rename(b(&file), new.as_bytes()).unwrap());
        assert_eq!(done(&ops.put_back(b(&now), &stamp, b(&file))), file);
        assert!(names(&t.root).iter().any(|n| n == old), "{:?}", names(&t.root));
        assert!(!names(&t.root).iter().any(|n| n == new));
    }
}

#[test]
fn another_item_under_the_name_is_left_alone() {
    let t = Temp::new();
    let ops = t.ops();
    let file = t.file("src/a", b"moved");
    let stamp = ops.stamp(b(&file));
    let now = done(&mv(&ops, &[&file], &t.dir("dst"), Conflict::Skip)[0]);
    // Replaced by another of the same name and length.
    let spare = t.file("spare", b"other");
    fs::rename(&spare, &now).unwrap();
    let out = ops.put_back(b(&now), &stamp, b(&file));
    assert_eq!(out, Outcome::Skipped(SkipReason::Changed));
    assert_eq!(read(&now), b"other");
    assert!(!exists(&file));
}

#[test]
fn an_edited_file_and_a_missing_one_are_said() {
    let t = Temp::new();
    let ops = t.ops();
    let a = t.file("src/a", b"a");
    let c = t.file("src/c", b"c");
    let stamps = [ops.stamp(b(&a)), ops.stamp(b(&c))];
    let out = mv(&ops, &[&a, &c], &t.dir("dst"), Conflict::Skip);
    fs::write(done(&out[0]), "longer now").unwrap();
    fs::remove_file(done(&out[1])).unwrap();
    assert_eq!(
        ops.put_back(b(&done(&out[0])), &stamps[0], b(&a)),
        Outcome::Skipped(SkipReason::Changed)
    );
    assert_eq!(ops.put_back(b(&done(&out[1])), &stamps[1], b(&c)), Outcome::Failed(libc::ENOENT));
    assert!(!exists(&a) && !exists(&c));
    // No stamp matches nothing.
    assert_eq!(
        ops.put_back(b(&done(&out[0])), &[], b(&a)),
        Outcome::Skipped(SkipReason::Changed)
    );
}

#[test]
fn nothing_is_overwritten_and_no_folder_is_made() {
    let t = Temp::new();
    let ops = t.ops();
    let a = t.file("src/a", b"mine");
    let gone = t.file("old/b", b"b");
    let stamps = [ops.stamp(b(&a)), ops.stamp(b(&gone))];
    let out = mv(&ops, &[&a, &gone], &t.dir("dst"), Conflict::Skip);
    t.file("src/a", b"new one");
    fs::remove_dir(t.path("old")).unwrap();
    assert_eq!(
        ops.put_back(b(&done(&out[0])), &stamps[0], b(&a)),
        Outcome::Skipped(SkipReason::Exists)
    );
    assert_eq!(
        ops.put_back(b(&done(&out[1])), &stamps[1], b(&gone)),
        Outcome::Failed(libc::ENOENT)
    );
    assert_eq!(read(&a), b"new one");
    assert_eq!(read(&done(&out[0])), b"mine");
    assert_eq!(read(&done(&out[1])), b"b");
    assert!(!exists(&t.path("old")));
}

#[test]
fn a_taken_name_stops_a_rename_from_going_back() {
    let t = Temp::new();
    let ops = t.ops();
    let a = t.file("a", b"1");
    let stamp = ops.stamp(b(&a));
    let now = p(&ops.rename(b(&a), b"z").unwrap());
    t.file("a", b"2");
    assert_eq!(ops.put_back(b(&now), &stamp, b(&a)), Outcome::Skipped(SkipReason::Exists));
    assert_eq!((read(&a), read(&now)), (b"2".to_vec(), b"1".to_vec()));
}

#[test]
fn a_link_goes_back_as_a_link() {
    let t = Temp::new();
    if !symlinks_work(&t) {
        return;
    }
    let ops = t.ops();
    let link = t.path("src/link");
    t.dir("src");
    std::os::unix::fs::symlink("nowhere", &link).unwrap();
    let stamp = ops.stamp(b(&link));
    let now = done(&mv(&ops, &[&link], &t.dir("dst"), Conflict::Skip)[0]);
    assert_eq!(done(&ops.put_back(b(&now), &stamp, b(&link))), link);
    assert_eq!(fs::read_link(&link).unwrap().to_str(), Some("nowhere"));
}

#[test]
fn the_bin_and_the_outside_are_out_of_reach() {
    let t = Temp::new();
    let ops = t.ops();
    let a = t.file("a", b"1");
    let stamp = ops.stamp(b(&a));
    let inside_bin = t.path(".bin/files/a");
    assert!(matches!(ops.put_back(b(&a), &stamp, b(&inside_bin)), Outcome::Failed(_)));
    let outside = t.base.join("out");
    assert_eq!(ops.put_back(b(&a), &stamp, b(&outside)), Outcome::Failed(libc::EPERM));
    assert_eq!(read(&a), b"1");
}
