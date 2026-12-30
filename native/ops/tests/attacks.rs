//! What an independent reviewer used to destroy files, and what guards against it now.

mod common;

use blitz_ops::{Conflict, Outcome};
use common::dir::shrink;
use common::*;
use std::sync::atomic::AtomicBool;

/// Also the fallback's test when run with `--features force-fallback`.
#[test]
fn concurrent_moves_to_one_name_destroy_nothing() {
    let t = Temp::new();
    let ops = t.ops();
    let rounds = (1000 / shrink()).max(1);
    println!("concurrent moves: {rounds} rounds");
    for i in 0..rounds {
        let a = t.file(&format!("a{i}/f"), b"AAAA");
        let c = t.file(&format!("b{i}/f"), b"BBBB");
        let d = t.dir(&format!("d{i}"));
        let gate = std::sync::Barrier::new(2);
        // Two instances: the protection is per process, not per `Ops`.
        let other_ops = t.ops();
        let (x, y) = std::thread::scope(|s| {
            let h = s.spawn(|| {
                gate.wait();
                mv(&other_ops, &[&a], &d, Conflict::Skip)
            });
            gate.wait();
            let y = mv(&ops, &[&c], &d, Conflict::Skip);
            (h.join().unwrap(), y)
        });
        let done = |o: &[Outcome]| matches!(o[0], Outcome::Done(_));
        assert!(done(&x) != done(&y), "round {i}: {x:?} {y:?}");
        assert!(exists(&a) != exists(&c), "round {i}");
    }
}

#[test]
fn restore_during_delete_forever_loses_nothing() {
    let rounds = (100 / shrink()).max(1);
    println!("restore during delete_forever: {rounds} rounds");
    for i in 0..rounds {
        let t = Temp::new();
        let ops = t.ops();
        for k in 0..100 {
            t.file(&format!("album/{k}"), b"photo");
        }
        done(&trash(&ops, &[&t.path("album")])[0]);
        let id = ids(&ops);
        let other = t.ops();
        let (restored, deleted) = std::thread::scope(|s| {
            let h = s.spawn(|| other.delete_forever(&id));
            std::thread::sleep(std::time::Duration::from_micros(i * 30 * shrink()));
            let r = ops.restore(&id, Conflict::Skip);
            (r, h.join().unwrap())
        });
        // Exactly one of them gets the folder, whole.
        match (&restored[0], &deleted[0]) {
            (Outcome::Done(_), Outcome::Failed(libc::ENOENT)) => {
                assert_eq!(names(&t.path("album")).len(), 100, "round {i}");
            }
            (Outcome::Failed(libc::ENOENT), Outcome::Done(_)) => {
                assert!(!exists(&t.path("album")), "round {i}");
            }
            other => panic!("round {i}: {other:?}"),
        }
        assert!(ids(&ops).is_empty(), "round {i}");
    }
}

#[test]
fn a_destination_trashed_during_a_copy_is_reported() {
    let t = Temp::new();
    let ops = t.ops();
    let a = t.file("src/f", &vec![7u8; 5 << 20]);
    let folder = t.path("src/folder");
    t.file("src/folder/x", b"x");
    let d = t.dir("dst");
    let mut did = false;
    let result = ops.copy(
        &[b(&a), b(&folder)],
        b(&d),
        Conflict::Skip,
        |_| {
            if !did {
                done(&ops.trash(&[b(&d)])[0]);
                did = true;
            }
        },
        &AtomicBool::new(false),
    );
    assert!(result.iter().all(|r| matches!(r, Outcome::Failed(_))), "{result:?}");
    assert!(exists(&a) && exists(&folder.join("x")));
    assert!(!exists(&d));
    // The binned folder holds nothing of ours.
    let id = ids(&ops);
    assert!(names(&t.path(".bin/files").join(p(&id[0]))).is_empty());
}
