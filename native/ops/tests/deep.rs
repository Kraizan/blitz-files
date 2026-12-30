//! Deep trees with very few descriptors. Alone in its file: the limit is per process.

mod common;

use blitz_ops::Conflict;
use common::*;

#[test]
fn deep_trees_need_few_descriptors() {
    let t = Temp::new();
    let ops = t.ops();
    // Never so shallow that 64 descriptors would be enough for one per level.
    let depth = (300 / common::dir::shrink() as usize).max(100);
    println!("deep tree: {depth} levels");
    let rel = format!("deep/{}leaf", "a/".repeat(depth));
    t.file(&rel, b"z");
    let out = t.dir("out");
    let mut before = libc::rlimit { rlim_cur: 0, rlim_max: 0 };
    // SAFETY: a valid rlimit.
    assert_eq!(unsafe { libc::getrlimit(libc::RLIMIT_NOFILE, &mut before) }, 0);
    let limit = libc::rlimit { rlim_cur: 64, ..before };
    let set = |limit: &libc::rlimit| {
        // SAFETY: a valid rlimit.
        assert_eq!(unsafe { libc::setrlimit(libc::RLIMIT_NOFILE, limit) }, 0);
    };
    set(&limit);
    done(&copy(&ops, &[&t.path("deep")], &out, Conflict::Skip)[0]);
    assert_eq!(read(&out.join(&rel)), b"z");
    done(&trash(&ops, &[&t.path("deep")])[0]);
    done(&ops.delete_forever(&ids(&ops))[0]);
    assert!(ids(&ops).is_empty());
    // Removing the temporary folder needs more again.
    set(&before);
}
