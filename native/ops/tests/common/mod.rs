#![allow(dead_code)]
//! A uniquely named temporary storage root, removed afterwards.

pub mod dir;

use blitz_ops::{Conflict, Ops, Outcome};
use std::ffi::OsStr;
use std::fs;
use std::os::unix::ffi::OsStrExt;
use std::os::unix::fs::PermissionsExt;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering::SeqCst};

/// Whether the storage can hold symlinks; shared storage on a phone can't.
pub fn symlinks_work(t: &Temp) -> bool {
    let link = t.base.join("probe-link");
    let works = std::os::unix::fs::symlink("nowhere", &link).is_ok();
    if !works {
        println!("SKIPPED: this storage has no symlinks");
    }
    works
}

/// Whether taking away permissions has an effect; not on shared storage, and not for root.
pub fn modes_work(t: &Temp) -> bool {
    let probe = t.base.join("probe-mode");
    fs::create_dir(&probe).unwrap();
    mode(&probe, 0o000);
    let works = fs::read_dir(&probe).is_err();
    mode(&probe, 0o755);
    fs::remove_dir(&probe).unwrap();
    if !works {
        println!("SKIPPED: this storage ignores permissions");
    }
    works
}

pub struct Temp {
    pub base: PathBuf,
    /// The storage root; `base` also holds things that must stay outside it.
    pub root: PathBuf,
}

impl Temp {
    pub fn new() -> Temp {
        static N: AtomicU64 = AtomicU64::new(0);
        let nanos = std::time::UNIX_EPOCH.elapsed().unwrap().as_nanos();
        let base = dir::test_dir().join(format!(
            "blitz-ops-test-{}-{nanos}-{}",
            std::process::id(),
            N.fetch_add(1, SeqCst)
        ));
        fs::create_dir(&base).unwrap();
        let root = base.join("root");
        fs::create_dir(&root).unwrap();
        dir::report_rename(&base);
        Temp { base, root }
    }

    pub fn ops(&self) -> Ops {
        Ops::new(b(&self.root), b(&self.root.join(".bin"))).unwrap()
    }

    pub fn path(&self, rel: &str) -> PathBuf {
        self.root.join(rel)
    }

    pub fn file(&self, rel: &str, data: &[u8]) -> PathBuf {
        let path = self.root.join(rel);
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(&path, data).unwrap();
        path
    }

    pub fn dir(&self, rel: &str) -> PathBuf {
        let path = self.root.join(rel);
        fs::create_dir_all(&path).unwrap();
        path
    }
}

impl Drop for Temp {
    fn drop(&mut self) {
        unlock(&self.base);
        let _ = fs::remove_dir_all(&self.base);
    }
}

fn unlock(dir: &Path) {
    let Ok(meta) = fs::symlink_metadata(dir) else { return };
    if meta.is_dir() {
        let _ = fs::set_permissions(dir, fs::Permissions::from_mode(0o755));
        for entry in fs::read_dir(dir).into_iter().flatten().flatten() {
            unlock(&entry.path());
        }
    }
}

pub fn mode(path: &Path, mode: u32) {
    fs::set_permissions(path, fs::Permissions::from_mode(mode)).unwrap();
}

pub fn b(path: &Path) -> &[u8] {
    path.as_os_str().as_bytes()
}

pub fn p(bytes: &[u8]) -> PathBuf {
    PathBuf::from(OsStr::from_bytes(bytes))
}

pub fn read(path: &Path) -> Vec<u8> {
    fs::read(path).unwrap_or_else(|e| panic!("{path:?}: {e}"))
}

pub fn names(dir: &Path) -> Vec<String> {
    let mut all: Vec<_> = fs::read_dir(dir)
        .map(|d| d.map(|e| e.unwrap().file_name().to_string_lossy().into_owned()).collect())
        .unwrap_or_default();
    all.sort();
    all
}

pub fn done(outcome: &Outcome) -> PathBuf {
    match outcome {
        Outcome::Done(path) => p(path),
        other => panic!("not done: {other:?}"),
    }
}

pub fn exists(path: &Path) -> bool {
    fs::symlink_metadata(path).is_ok()
}

fn list<'a>(sources: &[&'a Path]) -> Vec<&'a [u8]> {
    sources.iter().map(|s| b(s)).collect()
}

pub fn copy(ops: &Ops, sources: &[&Path], dest: &Path, mode: Conflict) -> Vec<Outcome> {
    ops.copy(&list(sources), b(dest), mode, |_| {}, &AtomicBool::new(false))
}

pub fn mv(ops: &Ops, sources: &[&Path], dest: &Path, mode: Conflict) -> Vec<Outcome> {
    ops.move_to(&list(sources), b(dest), mode, |_| {}, &AtomicBool::new(false))
}

pub fn trash(ops: &Ops, paths: &[&Path]) -> Vec<Outcome> {
    ops.trash(&list(paths))
}

pub fn ids(ops: &Ops) -> Vec<Vec<u8>> {
    ops.list_trash().unwrap().into_iter().map(|i| i.id).collect()
}
