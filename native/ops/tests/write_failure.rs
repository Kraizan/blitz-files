//! Real write failures, made with a file size limit. The limit covers the whole process, so this
//! file holds a single test.

mod common;

use blitz_ops::{Conflict, Outcome};
use common::*;

#[test]
fn failed_writes_are_failures_and_lose_nothing() {
    let t = Temp::new();
    let ops = t.ops();
    let data = vec![7u8; 3 * 1024 * 1024];
    let big = t.file("src/big", &data);
    let old = t.file("dst/big", b"old");
    let items: Vec<_> = (0..40).map(|i| t.file(&format!("many/{i:0>60}"), b"keep")).collect();
    let refs: Vec<_> = items.iter().map(|i| i.as_path()).collect();
    t.dir(".bin/files");
    t.dir(".bin/records");
    let limit = |bytes: libc::rlim_t| {
        let value = libc::rlimit { rlim_cur: bytes, rlim_max: libc::RLIM_INFINITY };
        // SAFETY: plain system calls with valid arguments.
        unsafe {
            libc::signal(libc::SIGXFSZ, libc::SIG_IGN);
            assert_eq!(libc::setrlimit(libc::RLIMIT_FSIZE, &value), 0);
        }
    };

    // A short write, then an error, part way through the file.
    limit(1_500_000);
    let copied = copy(&ops, &[&big], &t.path("dst"), Conflict::Replace);
    // The batch record is several kilobytes and can't be written whole.
    limit(1000);
    let trashed = trash(&ops, &refs);
    limit(libc::RLIM_INFINITY);

    assert_eq!(copied, [Outcome::Failed(libc::EFBIG)]);
    assert_eq!(read(&old), b"old");
    assert_eq!(read(&big), data);
    assert_eq!(names(&t.path("dst")), ["big"]);
    assert_eq!(trashed, vec![Outcome::Failed(libc::EFBIG); 40]);
    for item in &items {
        assert_eq!(read(item), b"keep");
    }
    assert!(names(&t.path(".bin/files")).is_empty());
    assert!(names(&t.path(".bin/records")).is_empty());
}
