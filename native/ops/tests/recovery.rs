//! Restoring without a record, the root as a destination, leftovers, and result order.

mod common;

use blitz_ops::{Conflict, Outcome, SkipReason};
use common::*;
use std::fs;

#[test]
fn an_item_without_a_record_can_be_restored_to_a_chosen_folder() {
    let t = Temp::new();
    let ops = t.ops();
    let a = t.file("d/photo.jpg", b"photo");
    done(&trash(&ops, &[&a])[0]);
    for name in names(&t.path(".bin/records")) {
        fs::remove_file(t.path(".bin/records").join(name)).unwrap();
    }
    fs::write(t.path(".bin/files/stray"), b"stray").unwrap();
    let out = t.dir("out");
    t.file("out/stray", b"in the way");
    let listed = ids(&ops);
    let result = ops.restore_to(&listed, b(&out), Conflict::KeepBoth);
    for r in &result {
        done(r);
    }
    assert_eq!(names(&out), ["photo.jpg", "stray", "stray (1)"]);
    assert_eq!(read(&out.join("photo.jpg")), b"photo");
    assert_eq!(read(&out.join("stray")), b"in the way");
    assert!(ids(&ops).is_empty());
}

#[test]
fn a_record_that_may_not_be_read_is_reported_as_such() {
    let t = Temp::new();
    if !modes_work(&t) {
        return;
    }
    let ops = t.ops();
    let a = t.file("a", b"a");
    done(&trash(&ops, &[&a])[0]);
    let record = t.path(".bin/records").join(&names(&t.path(".bin/records"))[0]);
    mode(&record, 0o000);
    let listed = ops.list_trash().unwrap();
    assert_eq!(listed[0].record_error, Some(libc::EACCES));
    assert_eq!(ops.restore(&ids(&ops), Conflict::Skip), [Outcome::Failed(libc::EACCES)]);
    mode(&record, 0o600);
    done(&ops.restore(&ids(&ops), Conflict::Skip)[0]);
}

#[test]
fn root_is_a_destination_but_never_a_source_and_the_bin_stays_protected() {
    let t = Temp::new();
    let ops = t.ops();
    let root = t.root.clone();
    let copied = t.file("src/copied", b"c");
    let moved = t.file("src/moved", b"m");
    done(&copy(&ops, &[&copied], &root, Conflict::Skip)[0]);
    done(&mv(&ops, &[&moved], &root, Conflict::Skip)[0]);
    ops.create_dir(b(&root), b"new").unwrap();
    assert_eq!(read(&t.path("copied")), b"c");
    assert_eq!(read(&t.path("moved")), b"m");
    assert_eq!(copy(&ops, &[&root], &t.path("new"), Conflict::Skip), [Outcome::Failed(libc::EPERM)]);
    assert_eq!(mv(&ops, &[&root], &t.path("new"), Conflict::Skip), [Outcome::Failed(libc::EPERM)]);
    assert_eq!(trash(&ops, &[&root]), [Outcome::Failed(libc::EPERM)]);

    assert_eq!(ops.create_dir(b(&root), b".BIN"), Err(libc::EPERM));
    done(&trash(&ops, &[&t.path("moved")])[0]);
    let fake = t.file("src/.bin/x", b"x");
    let fake = fake.parent().unwrap();
    for conflict in [Conflict::Skip, Conflict::KeepBoth, Conflict::Replace] {
        assert_eq!(copy(&ops, &[fake], &root, conflict), [Outcome::Failed(libc::EPERM)]);
        assert_eq!(mv(&ops, &[fake], &root, conflict), [Outcome::Failed(libc::EPERM)]);
    }
    assert_eq!(ids(&ops).len(), 1);
}

#[test]
fn leftovers_are_listed_and_only_the_caller_bins_them() {
    let t = Temp::new();
    let ops = t.ops();
    let file = t.file("a/.blitz-tmp-1-2-3", b"half");
    t.file("b/c/.blitz-tmp-4-5-6/inner", b"half");
    t.file("a/kept", b"kept");
    t.file(".bin/files/.blitz-tmp-in-bin", b"binned");
    let found = ops.list_leftovers().unwrap();
    assert_eq!(found, [b(&file).to_vec(), b(&t.path("b/c/.blitz-tmp-4-5-6")).to_vec()]);
    assert!(exists(&file));
    for out in ops.trash(&found) {
        done(&out);
    }
    assert!(ops.list_leftovers().unwrap().is_empty());
    assert_eq!(ids(&ops).len(), 3); // Two moved there, one was there.
}

#[test]
fn restore_and_delete_forever_report_in_input_order() {
    let t = Temp::new();
    let ops = t.ops();
    let one = t.file("one", b"1");
    let two = t.file("two", b"2");
    let id_of = |path: &std::path::Path| {
        ops.list_trash()
            .unwrap()
            .into_iter()
            .find(|i| i.original_path.as_deref() == Some(b(path)))
            .unwrap()
            .id
    };
    for round in 0..2 {
        for out in trash(&ops, &[&one, &two]) {
            done(&out);
        }
        let (first, second) = (id_of(&one), id_of(&two));
        let asked = [first.clone(), b"missing".to_vec(), second.clone()];
        let result = if round == 0 {
            t.file("two", b"new");
            ops.restore(&asked, Conflict::Skip)
        } else {
            ops.delete_forever(&asked)
        };
        assert_eq!(result[1], Outcome::Failed(libc::ENOENT));
        if round == 0 {
            assert_eq!(result[0], Outcome::Done(b(&one).to_vec()));
            assert_eq!(result[2], Outcome::Skipped(SkipReason::Exists));
            fs::remove_file(&one).unwrap();
            fs::write(&one, b"1").unwrap();
            fs::remove_file(&two).unwrap();
            fs::write(&two, b"2").unwrap();
        } else {
            let inside = |id: &[u8]| Outcome::Done(b(&t.path(".bin/files").join(p(id))).to_vec());
            assert_eq!(result[0], inside(&first));
            assert_eq!(result[2], inside(&second));
        }
        if round == 0 {
            ops.delete_forever(&ids(&ops));
        }
    }
}

#[test]
fn a_deletion_that_removed_only_part_says_so_from_then_on() {
    let t = Temp::new();
    if !modes_work(&t) {
        return;
    }
    let ops = t.ops();
    for i in 0..5 {
        t.file(&format!("al/f{i}"), b"x");
    }
    let locked = t.file("al/locked/k", b"x");
    mode(locked.parent().unwrap(), 0o500);
    done(&trash(&ops, &[&t.path("al")])[0]);
    let before = ops.list_trash().unwrap().remove(0);
    assert!(!before.incomplete);

    let partial = |path: Vec<u8>| Outcome::Partial { path, skipped: Vec::new() };
    let inside = b(&t.path(".bin/files").join(p(&before.id))).to_vec();
    // The second time nothing more can go, and it is still incomplete.
    for _ in 0..2 {
        assert_eq!(ops.delete_forever(&[&before.id]), [partial(inside.clone())]);
        let after = ops.list_trash().unwrap().remove(0);
        assert!(after.incomplete);
        assert_eq!(
            (&after.original_path, after.deleted_at),
            (&before.original_path, before.deleted_at)
        );
    }
    assert_eq!(ops.restore(&[&before.id], Conflict::Skip), [partial(b(&t.path("al")).to_vec())]);
    assert!(names(&t.path(".bin/records")).is_empty());
}

#[test]
fn a_deletion_that_could_remove_nothing_leaves_the_item_whole() {
    let t = Temp::new();
    if !modes_work(&t) {
        return;
    }
    let ops = t.ops();
    let locked = t.file("al/k", b"x");
    done(&trash(&ops, &[locked.parent().unwrap()])[0]);
    let id = ids(&ops).remove(0);
    let inside = t.path(".bin/files").join(p(&id));
    mode(&inside, 0o500);
    assert_eq!(ops.delete_forever(&[&id]), [Outcome::Failed(libc::EACCES)]);
    mode(&inside, 0o700);
    assert!(!ops.list_trash().unwrap()[0].incomplete);
    done(&ops.restore(&[&id], Conflict::Skip)[0]);
}

#[test]
fn a_replace_that_would_bin_another_source_is_refused_up_front() {
    let t = Temp::new();
    let ops = t.ops();
    let replacing = t.file("other/X", b"new");
    let inside = t.file("d/X/f", b"f");
    for order in [[&replacing, &inside], [&inside, &replacing]] {
        let result = mv(&ops, &[order[0], order[1]], &t.path("d"), Conflict::Replace);
        let at = usize::from(order[0] == &inside);
        assert_eq!(result[at], Outcome::Failed(blitz_ops::HOLDS_ANOTHER_SOURCE));
        done(&result[1 - at]);
        assert_eq!(read(&replacing), b"new");
        assert_eq!(read(&t.path("d/f")), b"f");
        assert!(ids(&ops).is_empty());
        fs::rename(t.path("d/f"), &inside).unwrap();
    }
}
