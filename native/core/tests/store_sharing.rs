//! Two stores on one folder, as two processes have them: one writes, the other only reads.

mod made_up;

use blitz_core::docs::{Reading, Store, FAILED, READ};
use std::collections::HashSet;
use std::os::unix::ffi::OsStrExt;

#[test]
fn only_one_store_writes_or_cleans_a_folder() {
    let dir = made_up::temporary("sharing");
    let docs = made_up::many(12, 3);
    let path = dir.as_os_str().as_bytes();
    drop(made_up::store(&dir, &docs[..8], 4));
    let mut writer = Store::open(path);
    assert!(writer.writes());

    // A file the writer is half way through writing.
    std::fs::write(dir.join("words.99"), b"half").unwrap();
    let mut other = Store::open(path);
    assert!(!other.writes());
    assert_eq!(other.view().docs.len(), 8);
    assert!(other.sync(Vec::new(), &HashSet::new(), true).is_err());
    assert!(other.add(Vec::new()).is_err());
    assert!(dir.join("words.99").exists(), "only the writer cleans");

    // A list it can't make sense of is left for the writer.
    let list = std::fs::read(dir.join("docs.dir")).unwrap();
    std::fs::write(dir.join("docs.dir"), b"rubbish").unwrap();
    assert!(Store::open(path).view().docs.is_empty());
    assert!(Store::reader(path).view().docs.is_empty());
    assert_eq!(std::fs::read(dir.join("docs.dir")).unwrap(), b"rubbish");
    std::fs::write(dir.join("docs.dir"), list).unwrap();

    // The writer's work is what the next reader sees.
    writer.sync(docs.iter().map(made_up::found).collect(), &HashSet::new(), true).unwrap();
    writer.add(docs[8..].iter().map(made_up::reading).collect()).unwrap();
    assert_eq!(Store::reader(path).view().docs.len(), 12);

    // Once it has gone, another may write.
    drop(writer);
    assert!(Store::open(path).writes());
    assert!(!dir.join("words.99").exists());
    std::fs::remove_dir_all(dir).unwrap();
}

#[test]
fn files_that_fail_hold_up_no_others_and_are_given_up() {
    let dir = made_up::temporary("failing");
    let mut docs = made_up::many(20, 4);
    for (i, d) in docs.iter_mut().enumerate() {
        d.mtime = 1_000 - i as i64;
    }
    let mut store = Store::open(dir.as_os_str().as_bytes());
    store.sync(docs.iter().map(made_up::found).collect(), &HashSet::new(), true).unwrap();
    let failed = |d: &made_up::Made| Reading { status: FAILED, pages: Vec::new(), ..made_up::reading(d) };
    // The newest eight fail once: the others come first now.
    store.add(docs[..8].iter().map(failed).collect()).unwrap();
    let next: Vec<_> = store.view().pending(8).iter().map(|d| d.mtime).collect();
    assert_eq!(next, docs[8..16].iter().map(|d| d.mtime).collect::<Vec<_>>());
    store.add(docs[8..].iter().map(made_up::reading).collect()).unwrap();
    assert_eq!(store.view().pending(8).len(), 8);
    // Failing again, they are given up.
    store.add(docs[..8].iter().map(failed).collect()).unwrap();
    assert!(store.view().pending(8).is_empty());
    assert_eq!(store.view().stats().ready, 12);
    assert!(store.view().docs.iter().all(|d| d.status == READ || d.status == FAILED));
    std::fs::remove_dir_all(dir).unwrap();
}

/// As when storage is full: the caller hears of it, and what was there stays.
#[test]
fn a_write_that_fails_says_so_and_loses_nothing() {
    use std::os::unix::fs::PermissionsExt;
    let dir = made_up::temporary("unwritable");
    let docs = made_up::many(10, 6);
    drop(made_up::store(&dir, &docs[..5], 5));
    let mut store = Store::open(dir.as_os_str().as_bytes());
    store.sync(docs.iter().map(made_up::found).collect(), &HashSet::new(), true).unwrap();
    let mode = |mode| std::fs::set_permissions(&dir, std::fs::Permissions::from_mode(mode)).unwrap();
    mode(0o500);
    assert!(store.add(docs[5..].iter().map(made_up::reading).collect()).is_err());
    assert_eq!(store.view().stats().ready, 5);
    assert_eq!(store.view().stats().pending, 5);
    mode(0o700);
    store.add(docs[5..].iter().map(made_up::reading).collect()).unwrap();
    assert_eq!(store.view().stats().ready, 10);
    std::fs::remove_dir_all(dir).unwrap();
}
