//! Threads kept for searching, so that a search doesn't wait for new ones to start. With nothing
//! to do they sleep: no timer and no spinning.

use std::panic::{catch_unwind, resume_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Condvar, Mutex, MutexGuard, OnceLock};

/// Threads at most, the caller's own among them.
const MOST_THREADS: usize = 8;
/// Parts to split a big search into: many more than threads, so that a fast core takes more of
/// them than a slow one.
pub(crate) const PARTS: usize = 64;
/// A caller at this priority or lower is background work. It stays on its own thread: threads it
/// started would be held back with it, for every later search.
const BACKGROUND: i32 = 10;
const STACK: usize = 512 * 1024;

struct Job {
    id: u64,
    /// Lives until its caller has seen `active` reach zero.
    work: *const (dyn Fn() + Sync + 'static),
    /// Helpers that may still join.
    slots: usize,
    active: usize,
    panicked: bool,
    priority: i32,
}

// SAFETY: `work` is `Sync`, and `broadcast` keeps it alive while any other thread has it.
unsafe impl Send for Job {}

#[derive(Default)]
struct Jobs {
    waiting: Vec<Job>,
    next: u64,
}

struct Pool {
    jobs: Mutex<Jobs>,
    ready: Condvar,
    done: Condvar,
    helpers: OnceLock<usize>,
    /// The process the threads are in: a child made by `fork` has none of them.
    process: u32,
}

impl Pool {
    fn lock(&self) -> MutexGuard<'_, Jobs> {
        self.jobs.lock().unwrap_or_else(|e| e.into_inner())
    }
}

fn pool() -> &'static Pool {
    static POOL: OnceLock<Pool> = OnceLock::new();
    POOL.get_or_init(|| Pool {
        jobs: Mutex::default(),
        ready: Condvar::new(),
        done: Condvar::new(),
        helpers: OnceLock::new(),
        process: std::process::id(),
    })
}

/// How many threads help, started when first needed. Fewer, or none, if they can't be.
fn helpers(pool: &'static Pool) -> usize {
    *pool.helpers.get_or_init(|| {
        // The processors there are, not those this thread may use just now.
        // SAFETY: a plain query.
        let cores = unsafe { libc::sysconf(libc::_SC_NPROCESSORS_CONF) };
        let wanted = usize::try_from(cores).unwrap_or(1).clamp(1, MOST_THREADS) - 1;
        (0..wanted)
            .take_while(|_| {
                std::thread::Builder::new()
                    .name("blitz-pool".into())
                    .stack_size(STACK)
                    .spawn(move || help(pool))
                    .is_ok()
            })
            .count()
    })
}

#[cfg(any(target_os = "linux", target_os = "android"))]
fn priority() -> i32 {
    // On Linux, each thread has a priority of its own, and 0 means the calling one.
    // SAFETY: a plain query.
    unsafe { libc::getpriority(libc::PRIO_PROCESS as _, 0) }
}

#[cfg(any(target_os = "linux", target_os = "android"))]
fn set_priority(priority: i32) {
    // SAFETY: changes only the calling thread. Refused, it stays as it is.
    unsafe { libc::setpriority(libc::PRIO_PROCESS as _, 0, priority) };
}

// Elsewhere a priority is the whole process's.
#[cfg(not(any(target_os = "linux", target_os = "android")))]
fn priority() -> i32 {
    0
}

#[cfg(not(any(target_os = "linux", target_os = "android")))]
fn set_priority(_priority: i32) {}

fn help(pool: &'static Pool) {
    let mut jobs = pool.lock();
    loop {
        let Some(job) = jobs.waiting.iter_mut().find(|job| job.slots > 0) else {
            jobs = pool.ready.wait(jobs).unwrap_or_else(|e| e.into_inner());
            continue;
        };
        job.slots -= 1;
        job.active += 1;
        let (id, work, wanted) = (job.id, job.work, job.priority);
        drop(jobs);
        // As a thread the caller had just started would be.
        if priority() != wanted {
            set_priority(wanted);
        }
        // SAFETY: `active` counts this thread, so the caller is still waiting.
        let ran = catch_unwind(AssertUnwindSafe(|| unsafe { (*work)() }));
        jobs = pool.lock();
        if let Some(job) = jobs.waiting.iter_mut().find(|job| job.id == id) {
            job.active -= 1;
            job.panicked |= ran.is_err();
            if job.active == 0 {
                pool.done.notify_all();
            }
        }
    }
}

/// Runs `work` on this thread and, at the same time, on up to `most` others.
fn broadcast(most: usize, work: &(dyn Fn() + Sync)) {
    let pool = pool();
    let priority = priority();
    let others = if most == 0 || priority >= BACKGROUND || pool.process != std::process::id() {
        0
    } else {
        helpers(pool).min(most)
    };
    if others == 0 {
        return work();
    }
    // SAFETY: only the lifetime changes. This doesn't return, or unwind, while another has it.
    let erased = unsafe {
        std::mem::transmute::<&(dyn Fn() + Sync), &'static (dyn Fn() + Sync)>(work)
    };
    let mut jobs = pool.lock();
    jobs.next += 1;
    let id = jobs.next;
    jobs.waiting.push(Job { id, work: erased, slots: others, active: 0, panicked: false, priority });
    drop(jobs);
    for _ in 0..others {
        pool.ready.notify_one();
    }
    let ran = catch_unwind(AssertUnwindSafe(work));
    let mut jobs = pool.lock();
    let panicked = loop {
        let Some(at) = jobs.waiting.iter().position(|job| job.id == id) else { break false };
        jobs.waiting[at].slots = 0;
        if jobs.waiting[at].active == 0 {
            break jobs.waiting.swap_remove(at).panicked;
        }
        jobs = pool.done.wait(jobs).unwrap_or_else(|e| e.into_inner());
    };
    drop(jobs);
    match ran {
        Err(panic) => resume_unwind(panic),
        // Better an error than results with a part missing.
        Ok(()) if panicked => panic!("a search thread failed"),
        Ok(()) => {}
    }
}

/// Gives every one of `parts` to `each`, spread over the threads. Each thread that takes part
/// starts from `new` and folds its parts into it; all of those come back, in no order.
pub(crate) fn fold<P: Send, T: Send>(
    parts: impl Iterator<Item = P>, new: impl Fn() -> T + Sync, each: impl Fn(&mut T, P) + Sync,
) -> Vec<T> {
    let parts: Vec<Mutex<Option<P>>> = parts.map(|part| Mutex::new(Some(part))).collect();
    let next = AtomicUsize::new(0);
    let made = Mutex::new(Vec::new());
    broadcast(parts.len().saturating_sub(1), &|| {
        let mut own = None;
        while let Some(part) = parts.get(next.fetch_add(1, Ordering::Relaxed)) {
            let part = part.lock().unwrap_or_else(|e| e.into_inner()).take();
            if let Some(part) = part {
                each(own.get_or_insert_with(&new), part);
            }
        }
        if let Some(own) = own {
            made.lock().unwrap_or_else(|e| e.into_inner()).push(own);
        }
    });
    made.into_inner().unwrap_or_else(|e| e.into_inner())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sum(parts: u64) -> u64 {
        fold(0..parts, || 0, |total, n| *total += n).iter().sum()
    }

    #[test]
    fn every_part_is_done_once_however_many_ask_at_once() {
        std::thread::scope(|scope| {
            for _ in 0..8 {
                scope.spawn(|| {
                    for parts in [0, 1, 2, 7, 64, 500] {
                        assert_eq!(sum(parts), parts * parts.saturating_sub(1) / 2);
                    }
                });
            }
        });
    }

    #[test]
    fn a_failed_part_fails_the_search_and_the_threads_live_on() {
        for _ in 0..3 {
            let failed = catch_unwind(|| fold(0..64, || (), |_, n| assert!(n != 40)));
            assert!(failed.is_err());
            assert_eq!(sum(64), 2016);
        }
    }

    #[test]
    fn a_forked_child_works_alone() {
        assert_eq!(sum(64), 2016);
        // SAFETY: the child allocates, which the system allows after a fork, and leaves at once.
        let child = unsafe { libc::fork() };
        if child == 0 {
            let right = catch_unwind(|| sum(64) == 2016).unwrap_or(false);
            // SAFETY: leaves without running the test harness's ends.
            unsafe { libc::_exit(if right { 0 } else { 1 }) };
        }
        let mut status = 0;
        // SAFETY: the child is ours and `status` is valid.
        assert_eq!(unsafe { libc::waitpid(child, &mut status, 0) }, child);
        assert_eq!(status, 0);
    }
}
