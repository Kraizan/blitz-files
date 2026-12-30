//! Replace where the operation fails after the old item has already gone to the bin.

mod common;

use blitz_ops::{Conflict, Outcome};
use common::*;
use std::fs;
use std::sync::atomic::AtomicBool;

#[test]
fn move_puts_the_old_item_back() {
    let t = Temp::new();
    if !modes_work(&t) {
        return;
    }
    let ops = t.ops();
    let source = t.file("locked/a", b"new");
    let old = t.file("dst/a", b"old");
    // The source can't be renamed out, which is only found after the target is binned.
    mode(&t.path("locked"), 0o555);
    let out = mv(&ops, &[&source], &t.path("dst"), Conflict::Replace);
    assert_eq!(out, [Outcome::Failed(libc::EACCES)]);
    assert_eq!(read(&old), b"old");
    assert_eq!(read(&source), b"new");
    assert!(ops.list_trash().unwrap().is_empty());
    assert!(names(&t.path(".bin/files")).is_empty());
}

#[test]
fn copy_puts_the_old_item_back() {
    let t = Temp::new();
    let ops = t.ops();
    let source = t.file("src/a", b"new");
    let old = t.file("dst/a", b"old");
    let dest = t.path("dst");
    // Once everything is copied, another app removes our temporary file.
    let out = ops.copy(
        &[b(&source)],
        b(&dest),
        Conflict::Replace,
        |progress| {
            if progress.files_done == progress.files_total {
                for name in names(&dest) {
                    if name.starts_with(".blitz-tmp-") {
                        fs::remove_file(dest.join(name)).unwrap();
                    }
                }
            }
        },
        &AtomicBool::new(false),
    );
    assert_eq!(out, [Outcome::Failed(libc::ENOENT)]);
    assert_eq!(read(&old), b"old");
    assert_eq!(read(&source), b"new");
    assert_eq!(names(&dest), ["a"]);
    assert!(ops.list_trash().unwrap().is_empty());
}

#[cfg(target_os = "macos")]
#[test]
fn restore_puts_the_old_item_back() {
    let t = Temp::new();
    let ops = t.ops();
    let target = t.file("d/a", b"trashed");
    done(&trash(&ops, &[&target])[0]);
    t.file("d/a", b"current");
    let id = ids(&ops).remove(0);
    let binned = t.path(".bin/files").join(p(&id));
    let flag = |value| {
        let path = std::ffi::CString::new(b(&binned)).unwrap();
        // SAFETY: a valid C string.
        assert_eq!(unsafe { libc::chflags(path.as_ptr(), value) }, 0);
    };
    // An immutable file can't be renamed.
    flag(libc::UF_IMMUTABLE);
    let out = ops.restore(std::slice::from_ref(&id), Conflict::Replace);
    flag(0);
    assert_eq!(out, [Outcome::Failed(libc::EPERM)]);
    assert_eq!(read(&target), b"current");
    assert_eq!(read(&binned), b"trashed");
    assert_eq!(ids(&ops), [id]);
}
