//! Kills a process that is doing random operations, then checks that every original is still
//! there, in a real place or listed in the bin. `CRASH_RUNS` sets the number of kills.

mod common;

use blitz_ops::{Conflict, Ops, Outcome};
use common::*;
use std::collections::HashSet;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::atomic::AtomicBool;

fn walk(dir: &Path, out: &mut Vec<PathBuf>) {
    for e in std::fs::read_dir(dir).into_iter().flatten().flatten() {
        out.push(e.path());
        if e.file_type().is_ok_and(|t| t.is_dir()) {
            walk(&e.path(), out);
        }
    }
}

/// Does nothing unless `killed_processes_lose_nothing` starts it.
#[test]
fn child() {
    let Some(root) = std::env::var_os("CRASH_ROOT").map(PathBuf::from) else { return };
    // Only ever in a folder that the tests made.
    assert!(root.parent().and_then(Path::parent) == Some(&common::dir::test_dir()));
    let ops = Ops::new(b(&root), b(&root.join(".bin"))).unwrap();
    let mut seed: u64 = std::env::var("CRASH_SEED").unwrap().parse().unwrap();
    let mut random = move |n: usize| {
        seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
        (seed >> 33) as usize % n
    };
    let no = AtomicBool::new(false);
    loop {
        let mut all = Vec::new();
        walk(&root, &mut all);
        all.retain(|p| {
            !p.starts_with(root.join(".bin")) && !p.to_string_lossy().contains(".blitz-")
        });
        let mut dirs: Vec<_> = all.iter().filter(|p| p.is_dir()).cloned().collect();
        dirs.push(root.join("d0"));
        let mode = [Conflict::Skip, Conflict::KeepBoth, Conflict::Replace, Conflict::Replace]
            [random(4)];
        let dest = dirs[random(dirs.len())].clone();
        let pick = (!all.is_empty()).then(|| all[random(all.len())].clone());
        match (random(5), pick) {
            (0, Some(p)) => drop(ops.trash(&[b(&p)])),
            (1, Some(p)) => drop(ops.move_to(&[b(&p)], b(&dest), mode, |_| {}, &no)),
            (2, Some(p)) if all.len() < 80 => {
                drop(ops.copy(&[b(&p)], b(&dest), mode, |_| {}, &no));
            }
            (3, Some(p)) => {
                let name: &[u8] = [b"x".as_slice(), b"X", b"y", b"f"][random(4)];
                let _ = ops.rename(b(&p), name);
            }
            _ => {
                let ids = ids(&ops);
                if !ids.is_empty() {
                    ops.restore(&[ids[random(ids.len())].clone()], mode);
                }
            }
        }
    }
}

/// Does nothing unless `a_killed_deletion_is_never_taken_for_whole` starts it.
#[test]
fn deleting_child() {
    let Some(root) = std::env::var_os("DELETE_ROOT").map(PathBuf::from) else { return };
    assert!(root.parent().and_then(Path::parent) == Some(&common::dir::test_dir()));
    let ops = Ops::new(b(&root), b(&root.join(".bin"))).unwrap();
    let ids = ids(&ops);
    std::fs::write(root.join("go"), b"").unwrap();
    ops.delete_forever(&ids);
}

#[test]
fn a_killed_deletion_is_never_taken_for_whole() {
    let runs: u64 = std::env::var("CRASH_RUNS").map_or(25, |n| n.parse().unwrap());
    let (mut partial, mut whole, mut finished) = (0, 0, 0);
    for run in 0..runs {
        let t = Temp::new();
        for i in 0..150 {
            t.file(&format!("album/s{}/f{i}", i % 5), b"x");
        }
        let ops = Ops::new(b(&t.root), b(&t.path(".bin"))).unwrap();
        done(&ops.trash(&[b(&t.path("album"))])[0]);
        let deleted_at = ops.list_trash().unwrap()[0].deleted_at;
        let mut child = Command::new(std::env::current_exe().unwrap())
            .args(["deleting_child", "--exact"])
            .env("DELETE_ROOT", &t.root)
            .stdout(Stdio::null())
            .spawn()
            .unwrap();
        while !t.path("go").exists() {
            // It may have written the file and finished since the line above.
            if child.try_wait().unwrap().is_some() {
                assert!(t.path("go").exists(), "run {run}: the child died by itself");
                break;
            }
            std::thread::sleep(std::time::Duration::from_micros(100));
        }
        std::thread::sleep(std::time::Duration::from_micros(run * 37 % 12000));
        let _ = child.kill();
        child.wait().unwrap();

        let Some(item) = ops.list_trash().unwrap().pop() else {
            finished += 1;
            continue;
        };
        assert_eq!(item.original_path.as_deref(), Some(b(&t.path("album"))), "run {run}");
        assert_eq!(item.deleted_at, deleted_at, "run {run}");
        let mut left = Vec::new();
        walk(&t.path(".bin/files"), &mut left);
        let files = left.iter().filter(|p| p.is_file()).count();
        assert!(item.incomplete || files == 150, "run {run}: {files} files, not marked");
        let result = ops.restore(&[&item.id], Conflict::Skip);
        let path = b(&t.path("album")).to_vec();
        if item.incomplete {
            partial += 1;
            assert_eq!(result, [Outcome::Partial { path, skipped: Vec::new() }], "run {run}");
        } else {
            whole += 1;
            assert_eq!(result, [Outcome::Done(path)], "run {run}");
        }
    }
    println!("delete kills {runs}: finished {finished}, untouched {whole}, marked {partial}");
}

#[test]
fn killed_processes_lose_nothing() {
    let runs: u64 = std::env::var("CRASH_RUNS").map_or(25, |n| n.parse().unwrap());
    let (mut bad, mut temps, mut renames) = (0, 0, 0);
    for run in 0..runs {
        let t = Temp::new();
        let ops = t.ops();
        let mut want = HashSet::new();
        for i in 0..12 {
            let content = format!("orig-{i}");
            let rel = format!("d{}/{}/{}", i % 3, ["x", "y"][i % 2], ["f", "g", "x"][i / 4]);
            t.file(&rel, content.as_bytes());
        }
        let mut all = Vec::new();
        walk(&t.root, &mut all);
        for p in all.iter().filter(|p| p.is_file()) {
            want.insert(read(p));
        }
        let mut child = Command::new(std::env::current_exe().unwrap())
            .args(["child", "--exact"])
            .env("CRASH_ROOT", &t.root)
            .env("CRASH_SEED", (run * 7919 + 1).to_string())
            .stdout(Stdio::null())
            .spawn()
            .unwrap();
        std::thread::sleep(std::time::Duration::from_micros(8000 + run * 997 % 90000));
        assert!(child.try_wait().unwrap().is_none(), "run {run}: the child died by itself");
        child.kill().unwrap();
        child.wait().unwrap();

        let listed: HashSet<_> = ops
            .list_trash()
            .unwrap()
            .into_iter()
            .filter(|i| i.original_path.is_some())
            .map(|i| t.path(".bin/files").join(p(&i.id)))
            .collect();
        // The next start, which clears away what a killed fallback reserved.
        Ops::new(b(&t.root), b(&t.path(".bin"))).unwrap();
        let mut all = Vec::new();
        walk(&t.root, &mut all);
        for q in all {
            let name = q.to_string_lossy().into_owned();
            if name.contains(".blitz-tmp-") {
                temps += 1;
                continue;
            }
            if name.contains("blitz-rename-") {
                renames += 1;
            }
            let in_bin = q.starts_with(t.path(".bin/files"));
            if (in_bin && !listed.iter().any(|l| q.starts_with(l)))
                || q.starts_with(t.path(".bin/records"))
            {
                continue;
            }
            if q.is_file() {
                want.remove(&read(&q));
            }
        }
        if !want.is_empty() {
            bad += 1;
            println!("run {run}: missing {}", want.len());
        }
    }
    println!("kills {runs}; lost or unlisted {bad}; temp entries {temps}; blitz-rename {renames}");
    assert_eq!(bad, 0);
}
