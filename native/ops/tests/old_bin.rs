//! A bin under its old name is carried over to the new one, and nothing in it is lost.

mod common;

use blitz_ops::{open_adopting, Conflict, Ops};
use common::*;
use std::fs;
use std::os::unix::fs::MetadataExt;

const NEW: &str = ".new-bin";
const OLD: &str = ".old-bin";

fn open(t: &Temp) -> Ops {
    open_adopting(b(&t.root), NEW.as_bytes(), OLD.as_bytes()).unwrap()
}

/// As the app left things while the bin had its old name.
fn trashed_before(t: &Temp, rel: &str, data: &[u8]) -> u64 {
    let file = t.file(rel, data);
    let inode = fs::metadata(&file).unwrap().ino();
    let ops = Ops::new(b(&t.root), b(&t.path(OLD))).unwrap();
    done(&trash(&ops, &[&file])[0]);
    inode
}

#[test]
fn an_old_bin_takes_the_new_name_and_restores_the_same_file() {
    let t = Temp::new();
    let inode = trashed_before(&t, "d/kept", b"old");
    let ops = open(&t);
    assert!(exists(&t.path(NEW)) && !exists(&t.path(OLD)));
    let listed = ops.list_trash().unwrap();
    assert_eq!(listed.len(), 1);
    assert_eq!(listed[0].original_path.as_deref(), Some(b(&t.path("d/kept"))));
    assert!(p(&listed[0].stored_at).starts_with(t.path(NEW)));
    assert_eq!(read(&p(&listed[0].stored_at)), b"old");
    let back = done(&ops.restore(&ids(&ops), Conflict::Skip)[0]);
    assert_eq!(back, t.path("d/kept"));
    assert_eq!(fs::metadata(&back).unwrap().ino(), inode);
    assert_eq!(read(&back), b"old");
    assert!(ops.list_trash().unwrap().is_empty());
}

#[test]
fn with_only_the_new_name_nothing_changes() {
    let t = Temp::new();
    let ops = open(&t);
    assert!(!exists(&t.path(NEW)) && !exists(&t.path(OLD)));
    let file = t.file("f", b"new");
    done(&trash(&ops, &[&file])[0]);
    drop(ops);
    let ops = open(&t);
    assert!(exists(&t.path(NEW)) && !exists(&t.path(OLD)));
    done(&ops.restore(&ids(&ops), Conflict::Skip)[0]);
    assert_eq!(read(&file), b"new");
}

#[test]
fn with_both_there_both_are_shown_and_neither_is_merged() {
    let t = Temp::new();
    let new = Ops::new(b(&t.root), b(&t.path(NEW))).unwrap();
    let fresh = t.file("fresh", b"new");
    done(&trash(&new, &[&fresh])[0]);
    drop(new);
    trashed_before(&t, "d/one", b"one");
    trashed_before(&t, "d/two", b"two");
    let ops = open(&t);
    assert_eq!(names(&t.path(OLD).join("files")).len(), 2);
    assert_eq!(names(&t.path(NEW).join("files")).len(), 1);
    let listed = ops.list_trash().unwrap();
    assert_eq!(listed.len(), 3);
    let id = |name: &str| {
        let found = listed.iter().find(|i| i.original_path.as_deref() == Some(b(&t.path(name))));
        found.unwrap().id.clone()
    };
    for out in ops.restore(&[id("fresh"), id("d/one")], Conflict::Skip) {
        done(&out);
    }
    assert_eq!(read(&fresh), b"new");
    assert_eq!(read(&t.path("d/one")), b"one");
    let gone = done(&ops.delete_forever(&[id("d/two")])[0]);
    assert!(gone.starts_with(t.path(OLD)));
    assert!(ops.list_trash().unwrap().is_empty());
    // What is deleted now goes to the new one, and the old one can't be acted on.
    let later = t.file("later", b"later");
    assert!(done(&trash(&ops, &[&later])[0]).starts_with(t.path(NEW)));
    let old = t.path(OLD);
    for out in trash(&ops, &[&old, &old.join("files")]) {
        assert_eq!(out, blitz_ops::Outcome::Failed(libc::EPERM));
    }
    assert!(ops.rename(b(&old), b"elsewhere").is_err());
}

#[test]
fn where_the_rename_is_refused_the_old_bin_stays_the_bin() {
    let t = Temp::new();
    if !modes_work(&t) {
        return;
    }
    let inode = trashed_before(&t, "d/kept", b"old");
    mode(&t.root, 0o555);
    let ops = open(&t);
    assert!(exists(&t.path(OLD)) && !exists(&t.path(NEW)));
    assert_eq!(ops.list_trash().unwrap().len(), 1);
    let back = done(&ops.restore(&ids(&ops), Conflict::Skip)[0]);
    assert_eq!(fs::metadata(&back).unwrap().ino(), inode);
    let again = done(&trash(&ops, &[&back])[0]);
    assert!(again.starts_with(t.path(OLD)));
    mode(&t.root, 0o755);
}
