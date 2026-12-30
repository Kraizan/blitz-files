//! The bin: records, listing, restore and delete_forever.

mod common;

use blitz_ops::{Conflict, Kind, Outcome, SkipReason};
use common::*;
use std::fs;

#[test]
fn two_items_of_one_name() {
    let t = Temp::new();
    let ops = t.ops();
    let a = t.file("d/same", b"first");
    done(&trash(&ops, &[&a])[0]);
    t.file("d/same", b"second");
    done(&trash(&ops, &[&a])[0]);
    let c = t.file("e/same", b"third");
    t.file("d/same", b"fourth");
    for out in trash(&ops, &[&a, &c]) {
        done(&out);
    }
    let listed = ops.list_trash().unwrap();
    assert_eq!(listed.len(), 4);
    let mut contents: Vec<_> =
        listed.iter().map(|i| read(&t.path(".bin/files").join(p(&i.id)))).collect();
    contents.sort();
    assert_eq!(contents, [&b"first"[..], b"fourth", b"second", b"third"]);
    assert!(listed.iter().all(|i| i.kind == Kind::File && i.deleted_at.unwrap() > 1_700_000_000));
    let ids: Vec<_> = listed.iter().map(|i| i.id.clone()).collect();
    for out in ops.restore(&ids, Conflict::KeepBoth) {
        done(&out);
    }
    assert_eq!(names(&t.path("d")), ["same", "same (1)", "same (2)"]);
    assert_eq!(read(&c), b"third");
}

#[test]
fn a_batch_restores_and_recreates_missing_folders() {
    let t = Temp::new();
    let ops = t.ops();
    let f = t.file("a/b/c/file", b"file");
    t.file("a/b/c/folder/inner", b"inner");
    let folder = t.path("a/b/c/folder");
    let missing = t.path("a/b/c/never");
    let out = trash(&ops, &[&f, &missing, &folder, &f]);
    done(&out[0]);
    assert_eq!(out[1], Outcome::Failed(libc::ENOENT));
    done(&out[2]);
    assert_eq!(out[3], Outcome::Failed(libc::ENOENT));
    assert!(!exists(&f) && !exists(&folder));
    fs::remove_dir_all(t.path("a")).unwrap();
    let listed = ops.list_trash().unwrap();
    assert_eq!(listed.len(), 2);
    let ids: Vec<_> = listed.iter().map(|i| i.id.clone()).collect();
    for out in ops.restore(&ids, Conflict::Skip) {
        done(&out);
    }
    assert_eq!(read(&f), b"file");
    assert_eq!(read(&folder.join("inner")), b"inner");
    assert!(ops.list_trash().unwrap().is_empty());
}

#[test]
fn a_child_and_its_parent_in_one_batch() {
    let t = Temp::new();
    let ops = t.ops();
    let child = t.file("d/child", b"child");
    let out = trash(&ops, &[&t.path("d"), &child]);
    let parent = done(&out[0]);
    assert_eq!(out[1], Outcome::Failed(libc::ENOENT));
    assert_eq!(read(&parent.join("child")), b"child");
}

#[test]
fn damaged_and_missing_records() {
    let t = Temp::new();
    let ops = t.ops();
    let a = t.file("a", b"aaa");
    let c = t.file("c", b"ccc");
    done(&trash(&ops, &[&a])[0]);
    done(&trash(&ops, &[&c])[0]);
    let records = t.path(".bin/records");
    let all = names(&records);
    let (of_a, of_c): (Vec<_>, Vec<_>) = all
        .iter()
        .partition(|n| read(&records.join(n)).windows(2).any(|w| w == b"~a"));
    let mut data = read(&records.join(of_a[0]));
    let last = data.len() - 12;
    data[last] ^= 0x20;
    fs::write(records.join(of_a[0]), &data).unwrap();
    fs::remove_file(records.join(of_c[0])).unwrap();
    // Something another program left in the bin.
    fs::write(t.path(".bin/files/stray"), b"stray").unwrap();

    let listed = ops.list_trash().unwrap();
    assert_eq!(listed.len(), 3);
    for item in &listed {
        assert_eq!((&item.original_path, item.deleted_at), (&None, None));
    }
    let ids: Vec<_> = listed.iter().map(|i| i.id.clone()).collect();
    let out = ops.restore(&ids, Conflict::Replace);
    assert_eq!(out, vec![Outcome::Skipped(SkipReason::NoRecord); 3]);
    let mut contents: Vec<_> =
        ids.iter().map(|i| read(&t.path(".bin/files").join(p(i)))).collect();
    contents.sort();
    assert_eq!(contents, [&b"aaa"[..], b"ccc", b"stray"]);
    for out in ops.delete_forever(&ids) {
        done(&out);
    }
    assert!(ops.list_trash().unwrap().is_empty());
}

#[test]
fn a_record_stays_while_any_of_its_items_does() {
    let t = Temp::new();
    let ops = t.ops();
    let a = t.file("a", b"a");
    let c = t.file("c", b"c");
    trash(&ops, &[&a, &c]);
    let listed = ids(&ops);
    done(&ops.delete_forever(&listed[..1])[0]);
    assert!(ops.list_trash().unwrap()[0].original_path.is_some());
    done(&ops.restore(&listed[1..], Conflict::Skip)[0]);
    assert!(names(&t.path(".bin/records")).is_empty());
}

#[test]
fn delete_forever_only_takes_ids_in_the_bin() {
    let t = Temp::new();
    let ops = t.ops();
    let victim = t.file("victim", b"victim");
    let none = ops.delete_forever(&["victim"]);
    assert_eq!(none, [Outcome::Failed(libc::ENOENT)]);
    let other = t.file("other", b"other");
    done(&trash(&ops, &[&other])[0]);
    let made_up: Vec<&[u8]> = vec![
        b"victim",
        b"../../victim",
        b"..",
        b".",
        b"",
        b"../records",
        b(&victim),
        b"a/b",
        b"x\0",
    ];
    for (out, id) in ops.delete_forever(&made_up).iter().zip(&made_up) {
        assert!(matches!(out, Outcome::Failed(_)), "{id:?} {out:?}");
    }
    for out in ops.restore(&made_up, Conflict::Replace) {
        assert!(matches!(out, Outcome::Failed(_)), "{out:?}");
    }
    assert_eq!(read(&victim), b"victim");
    let kept = ids(&ops);
    assert_eq!(read(&t.path(".bin/files").join(p(&kept[0]))), b"other");
    assert_eq!(names(&t.path(".bin/records")).len(), 1);
}

#[test]
fn a_bin_that_cannot_be_written_moves_nothing() {
    let t = Temp::new();
    if !modes_work(&t) {
        return;
    }
    let ops = t.ops();
    let a = t.file("a", b"a");
    let records = t.dir(".bin/records");
    t.dir(".bin/files");
    mode(&records, 0o555);
    assert_eq!(trash(&ops, &[&a]), [Outcome::Failed(libc::EACCES)]);
    let old = t.file("dst/a", b"old");
    assert_eq!(
        copy(&ops, &[&a], &t.path("dst"), Conflict::Replace),
        [Outcome::Failed(libc::EACCES)]
    );
    assert_eq!(read(&a), b"a");
    assert_eq!(read(&old), b"old");
    assert!(names(&t.path(".bin/files")).is_empty());
}
