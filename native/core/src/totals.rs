//! What each of a folder's subfolders holds, all the way down, for sorting by size. No link is
//! followed, and a folder that can't be read counts as empty.

use crate::list::{open_dir, scan_dir, stat_at, SCAN_BUFFER};
use crate::packed::EntryType;
use std::sync::atomic::{AtomicBool, AtomicUsize, AtomicI64, Ordering};
use std::sync::{Condvar, Mutex};

/// Gentle: the screen and the listing come first.
const THREADS: usize = 3;

struct Queue {
    /// (which of the asked folders, a folder under it or itself).
    work: Vec<(usize, Vec<u8>)>,
    /// Folders queued or being read.
    pending: usize,
}

/// The bytes of the files under each of `names` in `dir`, or -1 for those that `cancel` cut
/// short. Without `hidden`, what is hidden is left out, as the listing leaves it out.
pub fn folder_totals(dir: &[u8], names: &[&[u8]], hidden: bool, cancel: &AtomicBool) -> Vec<i64> {
    let totals: Vec<AtomicI64> = names.iter().map(|_| AtomicI64::new(0)).collect();
    // Folders of each still to be read.
    let left: Vec<AtomicUsize> = names.iter().map(|_| AtomicUsize::new(1)).collect();
    let work = names.iter().enumerate().map(|(i, name)| (i, [dir, b"/", name].concat()));
    let queue = Mutex::new(Queue { work: work.rev().collect(), pending: names.len() });
    let ready = Condvar::new();
    let walk = || {
        let mut buffer = vec![0u8; SCAN_BUFFER];
        let mut files = Vec::new();
        let mut folders = Vec::new();
        loop {
            let (top, path) = {
                let mut q = queue.lock().unwrap_or_else(|e| e.into_inner());
                loop {
                    if q.pending == 0 || cancel.load(Ordering::Relaxed) {
                        ready.notify_all();
                        return;
                    }
                    if let Some(next) = q.work.pop() {
                        break next;
                    }
                    q = ready.wait(q).unwrap_or_else(|e| e.into_inner());
                }
            };
            files.clear();
            folders.clear();
            let _ = scan_dir(&path, &mut buffer, |name, kind| {
                if !hidden && name.first() == Some(&b'.') {
                    return;
                }
                match kind {
                    EntryType::Directory => folders.push([&path, &b"/"[..], name].concat()),
                    EntryType::File => files.push(name.to_vec()),
                    _ => {}
                }
            });
            if let Ok(open) = open_dir(&path) {
                let mut bytes = 0;
                for name in &files {
                    if cancel.load(Ordering::Relaxed) {
                        break;
                    }
                    bytes += stat_at(&open, name).map_or(0, |s| s.st_size as i64);
                }
                totals[top].fetch_add(bytes, Ordering::Relaxed);
            }
            let mut q = queue.lock().unwrap_or_else(|e| e.into_inner());
            // Cut short: it stays unfinished.
            if !cancel.load(Ordering::Relaxed) {
                left[top].fetch_add(folders.len(), Ordering::Relaxed);
                left[top].fetch_sub(1, Ordering::Relaxed);
            }
            q.pending += folders.len();
            q.pending -= 1;
            q.work.extend(folders.drain(..).map(|folder| (top, folder)));
            ready.notify_all();
        }
    };
    std::thread::scope(|scope| {
        for _ in 1..THREADS {
            scope.spawn(walk);
        }
        walk();
    });
    totals
        .iter()
        .zip(&left)
        .map(|(total, left)| match left.load(Ordering::Relaxed) {
            0 => total.load(Ordering::Relaxed),
            _ => -1,
        })
        .collect()
}
