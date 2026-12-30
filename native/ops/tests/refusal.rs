//! The tests write only where they are allowed to.

mod common;

use common::dir::check;
use common::*;
use std::path::Path;
use std::process::{Command, Stdio};

/// Does nothing unless the test below starts it.
#[test]
fn probe() {
    if std::env::var_os("BLITZ_PROBE").is_some() {
        drop(Temp::new());
    }
}

/// Starts this binary again with another folder, and says whether it ran.
fn start(dir: &Path) -> bool {
    Command::new(std::env::current_exe().unwrap())
        .args(["probe", "--exact"])
        .env("BLITZ_PROBE", "1")
        .env("BLITZ_TEST_DIR", dir)
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status()
        .unwrap()
        .success()
}

#[test]
fn a_test_binary_refuses_any_other_folder() {
    let t = Temp::new();
    let good = t.dir("BlitzBench/ops-test");
    let other = t.dir("BlitzBench/other");
    let bad = [
        t.dir("BlitzBench"),
        other.clone(),
        t.dir("BlitzBench/ops-test-not"),
        t.dir("BlitzBench/x/ops-test"),
        t.dir("ops-test"),
        t.file("f/BlitzBench/ops-test", b"a file"),
        t.path("BlitzBench/ops-test/.."),
        t.path("missing/BlitzBench/ops-test"),
        "BlitzBench/ops-test".into(),
        "/".into(),
        std::env::temp_dir(),
    ];
    for dir in &bad {
        for phone in [false, true] {
            assert!(check(Some(dir.into()), phone).is_err(), "{dir:?}");
        }
    }
    assert!(check(None, true).is_err());
    assert_eq!(check(Some(good.clone().into()), false), Ok(good.clone()));
    // On a phone even the right names are not enough: it must be the one in shared storage.
    assert!(check(Some(good.clone().into()), true).is_err());
    if symlinks_work(&t) {
        // A link with the right names that leads elsewhere.
        let link = t.dir("linked/BlitzBench").join("ops-test");
        std::os::unix::fs::symlink(&other, &link).unwrap();
        assert!(check(Some(link.into()), false).is_err());
    }

    // The same through a real start of this binary: it fails and writes nothing.
    assert!(!start(&other));
    assert!(names(&other).is_empty());
    if !cfg!(target_os = "android") {
        assert!(start(&good));
        assert!(names(&good).is_empty());
    }
}
