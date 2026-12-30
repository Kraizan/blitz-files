//! Times the library against `cp -R` and `mv`, inside a temporary folder that it creates and
//! removes. Run with `cargo run --release --bin bench`.

use blitz_ops::{Conflict, Ops, Outcome};
use std::fs;
use std::io::Write;
use std::os::unix::ffi::OsStrExt;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::atomic::AtomicBool;
use std::time::Instant;

#[path = "../../tests/common/dir.rs"]
mod dir;

fn b(p: &Path) -> &[u8] {
    p.as_os_str().as_bytes()
}

struct Temp(PathBuf);

impl Drop for Temp {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

fn check(results: Vec<Outcome>) {
    assert!(results.iter().all(|r| matches!(r, Outcome::Done(_))), "{results:?}");
}

/// Flushes earlier writes so they aren't charged to the next measurement.
fn settle() {
    assert!(Command::new("sync").status().unwrap().success());
    std::thread::sleep(std::time::Duration::from_secs(1));
}

fn time(label: &str, run: impl FnOnce()) {
    settle();
    let start = Instant::now();
    run();
    println!("{label:<52}{:>10.1} ms", start.elapsed().as_secs_f64() * 1000.0);
}

fn command(name: &str, args: &[&Path]) {
    let mut c = Command::new(name);
    if name == "cp" {
        c.arg("-R");
    }
    assert!(c.args(args).status().unwrap().success());
}

/// The library syncs before it reports success; this is `cp` doing the same.
fn command_synced(name: &str, args: &[&Path]) {
    command(name, args);
    assert!(Command::new("sync").status().unwrap().success());
}

fn files(dir: &Path, count: usize, size: usize) -> Vec<PathBuf> {
    fs::create_dir_all(dir).unwrap();
    let data = vec![0x5a; size];
    (0..count)
        .map(|i| {
            let path = dir.join(format!("f{i:05}"));
            fs::write(&path, &data).unwrap();
            path
        })
        .collect()
}

fn main() {
    let stamp = std::time::UNIX_EPOCH.elapsed().unwrap().as_nanos();
    let base = dir::test_dir().join(format!("blitz-bench-{}-{stamp}", std::process::id()));
    fs::create_dir(&base).unwrap();
    dir::report_rename(&base);
    let base = Temp(base);
    let root = &base.0;
    let ops = Ops::new(b(root), b(&root.join(".bin"))).unwrap();
    let no = AtomicBool::new(false);
    let dir = |name: &str| {
        let path = root.join(name);
        fs::create_dir_all(&path).unwrap();
        path
    };
    let copy = |src: &Path, dst: &Path| {
        check(ops.copy(&[b(src)], b(dst), Conflict::Skip, |_| {}, &no));
    };
    let mv = |src: &Path, dst: &Path| {
        check(ops.move_to(&[b(src)], b(dst), Conflict::Skip, |_| {}, &no));
    };

    let small = root.join("small");
    files(&small, 1000, 10 * 1024);
    let (d1, d2, d3) = (dir("d1"), dir("d2"), dir("d3"));
    time("copy 1,000 x 10 KB: library (synced)", || copy(&small, &d1));
    time("copy 1,000 x 10 KB: cp -R", || command("cp", &[&small, &d2]));
    time("copy 1,000 x 10 KB: cp -R then sync", || command_synced("cp", &[&small, &d3]));
    time("move that folder: library", || mv(&d1.join("small"), &dir("m1")));
    time("move that folder: mv", || command("mv", &[&d2.join("small"), &dir("m2")]));

    let big = root.join("big");
    {
        let mut f = fs::File::create(&big).unwrap();
        let chunk: Vec<u8> = (0..1 << 20).map(|i: u32| (i % 251) as u8).collect();
        for _ in 0..1024 {
            f.write_all(&chunk).unwrap();
        }
    }
    let (g1, g2) = (dir("g1"), dir("g2"));
    time("copy 1 GB: library (synced)", || copy(&big, &g1));
    fs::remove_file(g1.join("big")).unwrap();
    time("copy 1 GB: cp -R (macOS cp may not clone here)", || command("cp", &[&big, &g2]));
    fs::remove_file(g2.join("big")).unwrap();
    time("copy 1 GB: cp -R then sync", || command_synced("cp", &[&big, &g2]));
    fs::remove_file(g2.join("big")).unwrap();

    let many = files(&root.join("t1"), 1000, 10);
    let refs: Vec<&[u8]> = many.iter().map(|p| b(p)).collect();
    time("trash 1,000 files: library", || check(ops.trash(&refs)));
    let ids: Vec<_> = ops.list_trash().unwrap().into_iter().map(|i| i.id).collect();
    time("restore those 1,000 files: library", || check(ops.restore(&ids, Conflict::Skip)));
    let items = dir("items");
    time("copy those 1,000 files as 1,000 items: library", || {
        check(ops.copy(&refs, b(&items), Conflict::Skip, |_| {}, &no));
    });
    let other = files(&root.join("t2"), 1000, 10);
    let elsewhere = dir("t2-bin");
    time("move 1,000 files: one mv command", || {
        let mut args: Vec<&Path> = other.iter().map(PathBuf::as_path).collect();
        args.push(&elsewhere);
        command("mv", &args);
    });

    let huge = root.join("huge");
    files(&huge, 10_000, 10);
    time("trash one folder of 10,000 files: library", || check(ops.trash(&[b(&huge)])));
    let huge2 = root.join("huge2");
    files(&huge2, 10_000, 10);
    time("move one folder of 10,000 files: mv", || command("mv", &[&huge2, &dir("h")]));
}
