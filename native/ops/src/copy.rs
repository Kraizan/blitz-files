//! copy and move_to.

use crate::sys::{self, Id, Res};
use crate::{
    within, Comps, Conflict, Dir, Guard, Ops, Outcome, Placed, Progress, SkipReason,
    Source, HOLDS_ANOTHER_SOURCE,
};
use std::collections::{HashMap, HashSet};
use std::os::fd::OwnedFd;
use std::sync::atomic::{AtomicBool, AtomicI32, AtomicU64, AtomicUsize, Ordering::SeqCst};
use std::sync::{mpsc, Mutex};
use std::time::{Duration, Instant};

const BUFFER: usize = 1024 * 1024;
const MAX_DEPTH: usize = 512;
/// About 30 progress calls a second.
const TICK: Duration = Duration::from_millis(34);

/// A number that no other call in this or an earlier process run will produce.
pub(crate) fn unique() -> String {
    static NEXT: AtomicU64 = AtomicU64::new(0);
    let now = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map_or(0, |d| d.as_nanos());
    format!("{now:x}-{:x}-{:x}", std::process::id(), NEXT.fetch_add(1, SeqCst))
}

pub(crate) const TEMP_PREFIX: &[u8] = b".blitz-tmp-";
/// What copies were called before: one that was cut short then is still a leftover.
const OLD_TEMP_PREFIX: &[u8] = b".bolt-tmp-";

/// The temporary names that copies in this process are using right now.
static ACTIVE: Mutex<Vec<Vec<u8>>> = Mutex::new(Vec::new());

fn active() -> std::sync::MutexGuard<'static, Vec<Vec<u8>>> {
    ACTIVE.lock().unwrap_or_else(|e| e.into_inner())
}

/// Keeps a temporary name of another kind of work off the list of leftovers while it is used.
pub(crate) struct Active(Vec<u8>);

impl Active {
    pub(crate) fn new(name: Vec<u8>) -> Active {
        active().push(name.clone());
        Active(name)
    }
}

impl Drop for Active {
    fn drop(&mut self) {
        active().retain(|t| *t != self.0);
    }
}

struct Folder {
    rel: Comps,
    mtime: (i64, i64),
    /// The identity of the temporary folder we created for it.
    made: Option<Id>,
    /// Position of the folder above; the first folder is its own.
    parent: usize,
    /// Identity of the source folder, to tell when another has taken its name.
    source: Id,
}

/// A source file as it was when copied: identity, size and time.
type Stamp = (Id, u64, (i64, i64));

fn stamp(st: &libc::stat) -> Stamp {
    (sys::id_of(st), st.st_size as u64, sys::mtime_of(st))
}

/// Which volume is read from, with the identities that may not be acted on there.
struct From<'a> {
    ops: &'a Ops,
    guard: &'a Guard,
}

struct FileCopy {
    folder: usize,
    name: Vec<u8>,
    size: u64,
}

/// One source that is being copied.
struct Plan {
    index: usize,
    src: Comps,
    id: Id,
    parents: Vec<Id>,
    temp: Vec<u8>,
    is_dir: bool,
    /// Folders, parents before children; empty for a single file.
    folders: Vec<Folder>,
    files: Vec<FileCopy>,
    skipped: Vec<(Vec<u8>, SkipReason)>,
    error: AtomicI32,
    /// Files that no worker has finished with yet.
    left: AtomicUsize,
    /// Identity of each file we created, by position in `files`.
    made: Vec<Mutex<Option<Id>>>,
    /// Each source file as it was copied, by position in `files`.
    copied: Vec<Mutex<Option<Stamp>>>,
}

impl Drop for Plan {
    fn drop(&mut self) {
        active().retain(|t| *t != self.temp);
    }
}

impl Plan {
    fn fail(&self, errno: i32) {
        let _ = self.error.compare_exchange(0, errno, SeqCst, SeqCst);
    }

    fn src_rel(&self, rel: &[Vec<u8>]) -> Comps {
        self.src.iter().chain(rel).cloned().collect()
    }
}

/// The temporary folder made for `folder`, opened by name from `dest`, each step checked to be
/// the folder that was made.
fn made_folder(plan: &Plan, dest: &OwnedFd, folder: usize) -> Res<OwnedFd> {
    let mut chain = vec![folder];
    let mut at = folder;
    while at != 0 {
        at = plan.folders[at].parent;
        chain.push(at);
    }
    let mut fd = sys::open_dir_at(dest, b".")?;
    for &i in chain.iter().rev() {
        let name = plan.folders[i].rel.last().unwrap_or(&plan.temp);
        fd = sys::open_dir_at(&fd, name)?;
        if Some(sys::id_of(&sys::fstat(&fd)?)) != plan.folders[i].made {
            return Err(libc::ESTALE);
        }
    }
    Ok(fd)
}

/// The fsync after publishing.
fn sync_names(dir: &OwnedFd) -> Res<()> {
    #[cfg(test)]
    if crate::faults::take(crate::faults::Fault::FinalSync) {
        return Err(libc::EIO);
    }
    sys::fsync(dir)
}

/// Copies one file to a name that must not exist, and checks the result.
#[allow(clippy::too_many_arguments)]
fn copy_file(
    from: &OwnedFd,
    name: &[u8],
    to: &OwnedFd,
    to_name: &[u8],
    made: &Mutex<Option<Id>>,
    buf: &mut [u8],
    cancel: &AtomicBool,
    bytes: &AtomicU64,
    copied: &Mutex<Option<Stamp>>,
    must_date: bool,
) -> Res<()> {
    // O_NONBLOCK so that a pipe swapped in here can't hang us.
    let source = sys::open_at(from, name, libc::O_RDONLY | libc::O_NONBLOCK, 0)?;
    let before = sys::fstat(&source)?;
    if sys::kind_of(&before) != libc::S_IFREG {
        return Err(libc::ESTALE);
    }
    let size = before.st_size as u64;
    let flags = libc::O_WRONLY | libc::O_CREAT | libc::O_EXCL;
    #[allow(clippy::unnecessary_cast)]
    let target = sys::open_at(to, to_name, flags, before.st_mode as u32 & 0o777)?;
    *made.lock().unwrap_or_else(|e| e.into_inner()) = Some(sys::id_of(&sys::fstat(&target)?));

    let mut done = 0u64;
    let after_chunk = |n: u64| -> Res<()> {
        bytes.fetch_add(n, SeqCst);
        #[cfg(test)]
        crate::faults::chunk(name);
        if cancel.load(SeqCst) {
            return Err(libc::ECANCELED);
        }
        Ok(())
    };
    if cancel.load(SeqCst) {
        return Err(libc::ECANCELED);
    }
    #[cfg(any(target_os = "linux", target_os = "android"))]
    {
        use std::os::fd::AsRawFd;
        while done < size {
            let want = (size - done).min(4 * BUFFER as u64) as usize;
            // SAFETY: valid descriptors; null offsets use and advance the file positions.
            let n = unsafe {
                libc::syscall(
                    libc::SYS_copy_file_range,
                    source.as_raw_fd(),
                    std::ptr::null_mut::<i64>(),
                    target.as_raw_fd(),
                    std::ptr::null_mut::<i64>(),
                    want,
                    0u32,
                )
            };
            if n > 0 {
                done += n as u64;
                after_chunk(n as u64)?;
                continue;
            }
            if n < 0 {
                match sys::errno() {
                    libc::EINTR => continue,
                    libc::EXDEV | libc::EINVAL | libc::ENOSYS | libc::EOPNOTSUPP => {}
                    e => return Err(e),
                }
            }
            break;
        }
    }
    // The fallback, and everywhere the only method on macOS. It continues where the file
    // positions are and reads to the end, so growth is noticed.
    loop {
        let n = sys::read(&source, buf)?;
        if n == 0 {
            break;
        }
        done += n as u64;
        if done > size {
            return Err(libc::ESTALE);
        }
        sys::write_all(&target, &buf[..n])?;
        after_chunk(n as u64)?;
    }
    let after = sys::fstat(&source)?;
    if done != size
        || after.st_size as u64 != size
        || sys::mtime_of(&after) != sys::mtime_of(&before)
    {
        return Err(libc::ESTALE);
    }
    if sys::fstat(&target)?.st_size as u64 != size {
        return Err(libc::EIO);
    }
    let dated = sys::set_mtime(&target, sys::mtime_of(&before));
    if must_date {
        dated?;
    }
    // Every file, and checked: a later sync of the volume may not report a failed write, and the
    // caller may delete the source once this succeeds.
    sys::fsync(&target)?;
    sys::close(target)?;
    *copied.lock().unwrap_or_else(|e| e.into_inner()) = Some(stamp(&before));
    Ok(())
}

impl Ops {
    /// Opens a source folder by name, and checks that it is still the same one.
    fn open_source(&self, guard: &Guard, comps: &[Vec<u8>], id: Id) -> Res<Dir> {
        let dir = self.open(guard, comps)?;
        if dir.id() != id {
            return Err(libc::ESTALE);
        }
        Ok(dir)
    }

    /// Lists a source folder completely before anything is created.
    fn scan(&self, guard: &Guard, plan: &mut Plan, cancel: &AtomicBool) -> Res<()> {
        // `self` is the volume that holds the source.
        let mut next = 0;
        while next < plan.folders.len() {
            if cancel.load(SeqCst) {
                return Err(libc::ECANCELED);
            }
            let rel = plan.folders[next].rel.clone();
            if rel.len() > MAX_DEPTH {
                return Err(libc::ENAMETOOLONG);
            }
            let dir = self.open_source(guard, &plan.src_rel(&rel), plan.folders[next].source)?;
            plan.folders[next].mtime = sys::mtime_of(&sys::fstat(&dir.fd)?);
            for name in sys::list(&dir.fd)? {
                let st = sys::stat_at(&dir.fd, &name)?;
                if sys::id_of(&st).0 != self.root_dev {
                    return Err(libc::EXDEV);
                }
                let child = || rel.iter().cloned().chain([name.clone()]).collect::<Comps>();
                match sys::kind_of(&st) {
                    libc::S_IFDIR => {
                        let folder = Folder {
                            rel: child(),
                            mtime: (0, 0),
                            made: None,
                            parent: next,
                            source: sys::id_of(&st),
                        };
                        plan.folders.push(folder);
                    }
                    libc::S_IFREG => {
                        let size = st.st_size as u64;
                        plan.files.push(FileCopy { folder: next, name, size });
                    }
                    kind => {
                        let reason = if kind == libc::S_IFLNK {
                            SkipReason::Symlink
                        } else {
                            SkipReason::Special
                        };
                        let path = self.full_path(&plan.src_rel(&child()));
                        plan.skipped.push((path, reason));
                    }
                }
            }
            next += 1;
        }
        Ok(())
    }

    /// Validates one source and lists what there is to copy.
    #[allow(clippy::too_many_arguments)]
    fn plan(
        &self,
        from: &From,
        index: usize,
        source: &[u8],
        dest: &Dir,
        dest_comps: &[Vec<u8>],
        conflict: Conflict,
        cancel: &AtomicBool,
    ) -> Result<Plan, Outcome> {
        let failed = Outcome::Failed;
        let src = from.ops.parse(source).map_err(failed)?;
        let (parent, st) = from.ops.item(from.guard, &src).map_err(failed)?;
        let is_dir = match sys::kind_of(&st) {
            libc::S_IFDIR => true,
            libc::S_IFREG => false,
            libc::S_IFLNK => return Err(Outcome::Skipped(SkipReason::Symlink)),
            _ => return Err(Outcome::Skipped(SkipReason::Special)),
        };
        let id = sys::id_of(&st);
        // By whole paths, since the two may be under different roots.
        let parts = |path: Vec<u8>| path.split(|&b| b == b'/').map(<[u8]>::to_vec).collect::<Comps>();
        let inside = || within(&parts(self.full_path(dest_comps)), &parts(from.ops.full_path(&src)));
        if is_dir && (dest.chain.contains(&id) || inside()) {
            return Err(failed(libc::EINVAL));
        }
        let name = src.last().ok_or(failed(libc::EPERM))?;
        let target: Comps = dest_comps.iter().chain([name]).cloned().collect();
        if self.reserved(&target) {
            return Err(failed(libc::EPERM));
        }
        match sys::stat_at(&dest.fd, name) {
            Ok(existing)
                if !matches!(conflict, Conflict::KeepBoth | Conflict::MergeKeepBoth)
                    && sys::id_of(&existing) == id =>
            {
                return Err(Outcome::Skipped(SkipReason::SameItem))
            }
            Ok(_) if matches!(conflict, Conflict::Skip | Conflict::MergeSkip) => {
                return Err(Outcome::Skipped(SkipReason::Exists))
            }
            Ok(_) | Err(libc::ENOENT) => {}
            Err(e) => return Err(failed(e)),
        }
        let mut plan = Plan {
            index,
            id,
            parents: parent.chain,
            temp: {
                let temp = [TEMP_PREFIX, unique().as_bytes()].concat();
                active().push(temp.clone());
                temp
            },
            is_dir,
            folders: Vec::new(),
            files: Vec::new(),
            skipped: Vec::new(),
            error: AtomicI32::new(0),
            left: AtomicUsize::new(0),
            made: Vec::new(),
            copied: Vec::new(),
            src,
        };
        if is_dir {
            let rel = Vec::new();
            plan.folders.push(Folder { rel, mtime: (0, 0), made: None, parent: 0, source: id });
            from.ops.scan(from.guard, &mut plan, cancel).map_err(|e| match e {
                libc::ECANCELED => Outcome::Skipped(SkipReason::Cancelled),
                e => failed(e),
            })?;
        } else {
            let name = plan.src.last().cloned().unwrap_or_default();
            plan.files.push(FileCopy { folder: 0, name, size: st.st_size as u64 });
        }
        // Said before anything of this item is written.
        let top = plan.src.last().map_or(&[][..], |n| n.as_slice());
        let names = plan.folders.iter().filter_map(|f| f.rel.last()).chain(plan.files.iter().map(|f| &f.name));
        std::iter::once(top)
            .chain(names.map(|n| n.as_slice()))
            .try_for_each(|name| self.fitting(name))
            .map_err(failed)?;
        if plan.files.iter().any(|f| f.size > self.max_file) {
            return Err(failed(libc::EFBIG));
        }
        plan.left = AtomicUsize::new(plan.files.len());
        plan.copied = plan.files.iter().map(|_| Mutex::new(None)).collect();
        plan.made = plan.files.iter().map(|_| Mutex::new(None)).collect();
        Ok(plan)
    }

    fn make_folders(&self, plan: &mut Plan, dest: &OwnedFd) -> Res<()> {
        for i in 0..plan.folders.len() {
            let parent = if i == 0 {
                sys::open_dir_at(dest, b".")?
            } else {
                made_folder(plan, dest, plan.folders[i].parent)?
            };
            let name = plan.folders[i].rel.last().unwrap_or(&plan.temp);
            sys::mkdir_at(&parent, name)?;
            plan.folders[i].made = Some(sys::id_of(&sys::stat_at(&parent, name)?));
        }
        Ok(())
    }

    /// Checks that no source folder changed while it was copied, then dates the copies and
    /// puts their lists of names on disk.
    fn finish_folders(&self, from: &From, plan: &Plan, dest: &OwnedFd) -> Res<()> {
        for (i, folder) in plan.folders.iter().enumerate().rev() {
            let source =
                from.ops.open_source(from.guard, &plan.src_rel(&folder.rel), folder.source)?;
            if sys::mtime_of(&sys::fstat(&source.fd)?) != folder.mtime {
                return Err(libc::ESTALE);
            }
            let copy = made_folder(plan, dest, i)?;
            // Some storage refuses to date folders; the files in them are still dated.
            let _ = sys::set_mtime(&copy, folder.mtime);
            sys::fsync(&copy)?;
        }
        Ok(())
    }

    /// Called once, when no worker will touch the plan again.
    fn seal(&self, from: &From, plan: &Plan, dest: &OwnedFd) {
        if plan.error.load(SeqCst) == 0 {
            if let Err(e) = self.finish_folders(from, plan, dest) {
                plan.fail(e);
            }
        }
    }

    /// Removes the temporary copy: only the files and folders this call created, one by one,
    /// each checked to still be the same one. Anything another app put there stays.
    fn discard(&self, plan: &Plan, dest: &OwnedFd) {
        let remove = |parent: Res<OwnedFd>, name: &[u8], made: Id, is_dir: bool| {
            let Ok(parent) = parent else { return };
            if sys::stat_at(&parent, name).is_ok_and(|s| sys::id_of(&s) == made) {
                // A leftover temporary file is harmless, so a failure here is not reported.
                let _ = sys::remove_at(&parent, name, is_dir);
            }
        };
        let top = || sys::open_dir_at(dest, b".");
        for (file, made) in plan.files.iter().zip(&plan.made) {
            let Some(made) = *made.lock().unwrap_or_else(|e| e.into_inner()) else { continue };
            if plan.is_dir {
                remove(made_folder(plan, dest, file.folder), &file.name, made, false);
            } else {
                remove(top(), &plan.temp, made, false);
            }
        }
        for folder in plan.folders.iter().enumerate().rev() {
            let (i, Some(made)) = (folder.0, folder.1.made) else { continue };
            let parent = if i == 0 { top() } else { made_folder(plan, dest, folder.1.parent) };
            remove(parent, folder.1.rel.last().unwrap_or(&plan.temp), made, true);
        }
    }

    /// Runs the worker pool over every file of every plan. Every tick, `publish` is called on this
    /// thread with a flag per plan that says it is complete; progress is reported from here too.
    fn run(
        &self,
        from: &From,
        plans: &[Plan],
        dest: &OwnedFd,
        progress: &mut dyn FnMut(Progress),
        cancel: &AtomicBool,
        publish: &mut dyn FnMut(&[bool]),
    ) {
        let tasks: Vec<(usize, usize)> = plans
            .iter()
            .enumerate()
            .flat_map(|(p, plan)| (0..plan.files.len()).map(move |f| (p, f)))
            .collect();
        let bytes = AtomicU64::new(0);
        let files = AtomicU64::new(0);
        let next = AtomicUsize::new(0);
        let total: u64 = plans.iter().flat_map(|p| &p.files).map(|f| f.size).sum();
        let now = || Progress {
            bytes_done: bytes.load(SeqCst),
            bytes_total: total,
            files_done: files.load(SeqCst),
            files_total: tasks.len() as u64,
        };
        progress(now());
        let mut ready = vec![false; plans.len()];
        for (p, plan) in plans.iter().enumerate() {
            if plan.files.is_empty() {
                self.seal(from, plan, dest);
                ready[p] = true;
            }
        }
        #[cfg(test)]
        let fault = crate::faults::armed();
        std::thread::scope(|scope| {
            let (complete, completed) = mpsc::channel::<usize>();
            for _ in 0..self.workers.min(tasks.len()) {
                let complete = complete.clone();
                let (tasks, bytes, files, next) = (&tasks, &bytes, &files, &next);
                // If a thread can't start, its files stay undone and their items fail.
                let _ = std::thread::Builder::new().spawn_scoped(scope, move || {
                    #[cfg(test)]
                    crate::faults::arm(fault);
                    let mut buf = vec![0u8; BUFFER];
                    // The last pair of folders used: (plan for folder copies, source path).
                    let mut open: Option<((Option<usize>, Comps), OwnedFd, OwnedFd)> = None;
                    while let Some(&(p, f)) = tasks.get(next.fetch_add(1, SeqCst)) {
                        let plan = &plans[p];
                        let file = &plan.files[f];
                        if cancel.load(SeqCst) {
                            plan.fail(libc::ECANCELED);
                        }
                        if plan.error.load(SeqCst) == 0 {
                            let result = (|| -> Res<()> {
                                let (src, src_id, to_name) = if plan.is_dir {
                                    let folder = &plan.folders[file.folder];
                                    let src = plan.src_rel(&folder.rel);
                                    (src, folder.source, file.name.as_slice())
                                } else {
                                    let parent = plan.src[..plan.src.len() - 1].to_vec();
                                    let id = plan.parents.last().copied().unwrap_or_default();
                                    (parent, id, plan.temp.as_slice())
                                };
                                let key = (plan.is_dir.then_some(p), src);
                                if open.as_ref().is_none_or(|o| o.0 != key) {
                                    let from =
                                        from.ops.open_source(from.guard, &key.1, src_id)?.fd;
                                    let to = if plan.is_dir {
                                        made_folder(plan, dest, file.folder)?
                                    } else {
                                        sys::open_dir_at(dest, b".")?
                                    };
                                    open = Some((key, from, to));
                                }
                                let (_, from, to) = open.as_ref().ok_or(libc::EIO)?;
                                let made = &plan.made[f];
                                copy_file(
                                    from, &file.name, to, to_name, made, &mut buf, cancel, bytes,
                                    &plan.copied[f], !self.removable,
                                )
                            })();
                            match result {
                                Ok(()) => {
                                    files.fetch_add(1, SeqCst);
                                }
                                Err(e) => plan.fail(e),
                            }
                        }
                        if plan.left.fetch_sub(1, SeqCst) == 1 {
                            self.seal(from, plan, dest);
                            let _ = complete.send(p);
                        }
                    }
                });
            }
            drop(complete);
            let mut last = Instant::now();
            loop {
                match completed.recv_timeout(TICK) {
                    Ok(p) => {
                        ready[p] = true;
                        completed.try_iter().for_each(|p| ready[p] = true);
                    }
                    Err(mpsc::RecvTimeoutError::Timeout) => {}
                    Err(mpsc::RecvTimeoutError::Disconnected) => break,
                }
                if last.elapsed() >= TICK {
                    last = Instant::now();
                    progress(now());
                    // What has finished since the last tick gets its names as one chunk.
                    publish(&ready);
                }
            }
        });
        for (plan, ready) in plans.iter().zip(&mut ready) {
            if plan.left.load(SeqCst) != 0 {
                plan.fail(libc::EIO);
            }
            *ready = true;
        }
        progress(now());
        publish(&ready);
    }

    /// Gives a complete copy its real name, or removes it.
    fn publish_plan(
        &self,
        guard: &Guard,
        plan: &Plan,
        dest: &Dir,
        comps: &[Vec<u8>],
        conflict: Conflict,
    ) -> Outcome {
        let outcome = match plan.error.load(SeqCst) {
            libc::ECANCELED => Outcome::Skipped(SkipReason::Cancelled),
            0 => {
                let name = plan.src.last().map_or(&[][..], |n| n.as_slice());
                let source = Source { id: plan.id, parents: &plan.parents };
                let placed = self.place(
                    guard,
                    &dest.fd,
                    comps,
                    &plan.temp,
                    dest,
                    comps,
                    name,
                    conflict,
                    Some(&source),
                );
                match placed {
                    Ok(Placed::At(name)) => {
                        let mut path = self.full_path(comps);
                        path.push(b'/');
                        path.extend_from_slice(&name);
                        if plan.skipped.is_empty() {
                            Outcome::Done(path)
                        } else {
                            Outcome::Partial { path, skipped: plan.skipped.clone() }
                        }
                    }
                    Ok(Placed::Stranded(path)) => Outcome::Unconfirmed {
                        path,
                        skipped: plan.skipped.clone(),
                        error: libc::ESTALE,
                    },
                    Ok(Placed::Skip(reason)) => Outcome::Skipped(reason),
                    Err(e) => Outcome::Failed(e),
                }
            }
            e => Outcome::Failed(e),
        };
        if matches!(outcome, Outcome::Skipped(_) | Outcome::Failed(_)) {
            self.discard(plan, &dest.fd);
        }
        outcome
    }

    /// Copies files and folders into `dest_dir`. Symlinks and special files are not copied.
    ///
    /// Everything is first written under a temporary name, and every file and folder of it is
    /// fsynced before it gets its real name, so a real name never refers to incomplete data.
    /// Items get their names as they finish: one that was published stays, whatever happens to
    /// the rest of the call or to the process.
    pub fn copy<S: AsRef<[u8]>>(
        &self,
        sources: &[S],
        dest_dir: &[u8],
        on_conflict: Conflict,
        progress: impl FnMut(Progress),
        cancel: &AtomicBool,
    ) -> Vec<Outcome> {
        match self.guard() {
            Ok(guard) => {
                let from = From { ops: self, guard: &guard };
                self.copy_between(&from, sources, dest_dir, on_conflict, progress, cancel).0
            }
            Err(e) => vec![Outcome::Failed(e); sources.len()],
        }
    }

    /// [`Ops::copy`] of sources that lie on another volume, `from`.
    pub fn copy_from<S: AsRef<[u8]>>(
        &self,
        from: &Ops,
        sources: &[S],
        dest_dir: &[u8],
        on_conflict: Conflict,
        progress: impl FnMut(Progress),
        cancel: &AtomicBool,
    ) -> Vec<Outcome> {
        match from.guard() {
            Ok(guard) => {
                let from = From { ops: from, guard: &guard };
                self.copy_between(&from, sources, dest_dir, on_conflict, progress, cancel).0
            }
            Err(e) => vec![Outcome::Failed(e); sources.len()],
        }
    }

    /// Moves from another volume, `from`: everything is copied as by [`Ops::copy`], and an
    /// original is removed only once its copy is complete, on disk under its name and looked at
    /// again. Whatever is in doubt stays where it was, so the worst outcome is two of a thing.
    pub fn move_from<S: AsRef<[u8]>>(
        &self,
        from: &Ops,
        sources: &[S],
        dest_dir: &[u8],
        on_conflict: Conflict,
        progress: impl FnMut(Progress),
        cancel: &AtomicBool,
    ) -> Vec<Outcome> {
        let guard = match from.guard() {
            Ok(guard) => guard,
            Err(e) => return vec![Outcome::Failed(e); sources.len()],
        };
        let source = From { ops: from, guard: &guard };
        let (mut results, plans) =
            self.copy_between(&source, sources, dest_dir, on_conflict, progress, cancel);
        for plan in &plans {
            let kept = (from.full_path(&plan.src), SkipReason::Kept);
            results[plan.index] = match results[plan.index].clone() {
                Outcome::Done(path) => match self.release(&source, plan, &path) {
                    Ok(()) => Outcome::Done(path),
                    Err(_) => Outcome::Partial { path, skipped: vec![kept] },
                },
                Outcome::Partial { path, mut skipped } => {
                    skipped.push(kept);
                    Outcome::Partial { path, skipped }
                }
                Outcome::Unconfirmed { path, mut skipped, error } => {
                    skipped.push(kept);
                    Outcome::Unconfirmed { path, skipped, error }
                }
                other => other,
            };
        }
        results
    }

    /// Removes the original of a move to another volume, whose copy is at `copy`. Both sides are
    /// looked at completely before the first thing is removed. Only the files that were copied
    /// are removed, each only if still as it was copied, and folders only once empty.
    fn release(&self, from: &From, plan: &Plan, copy: &[u8]) -> Res<()> {
        #[cfg(test)]
        crate::faults::chunk(&[&b"release:"[..], plan.src.last().map_or(&[][..], |n| n.as_slice())].concat());
        // The drive's path still leads to what was written to, not to nothing or to another.
        let there = sys::open_root(&self.root)?;
        if sys::id_of(&sys::fstat(&there)?) != sys::id_of(&sys::fstat(&self.root_fd)?) {
            return Err(libc::ESTALE);
        }
        drop(there);
        let guard = self.guard()?;
        let at = self.parse(copy)?;
        let stamps: Vec<Stamp> = plan
            .copied
            .iter()
            .map(|c| c.lock().unwrap_or_else(|e| e.into_inner()).ok_or(libc::EIO))
            .collect::<Res<_>>()?;
        let parent = &plan.src[..plan.src.len().saturating_sub(1)];
        let parent_id = plan.parents.last().copied().unwrap_or_default();
        let holding = |file: &FileCopy| -> Res<OwnedFd> {
            let dir = if plan.is_dir {
                let folder = &plan.folders[file.folder];
                from.ops.open_source(from.guard, &plan.src_rel(&folder.rel), folder.source)?
            } else {
                from.ops.open_source(from.guard, parent, parent_id)?
            };
            Ok(dir.fd)
        };
        // The copy is there, whole.
        for (file, &(_, size, _)) in plan.files.iter().zip(&stamps) {
            let mut comps = at.clone();
            if plan.is_dir {
                comps.extend(plan.folders[file.folder].rel.iter().cloned());
                comps.push(file.name.clone());
            }
            let (name, above) = comps.split_last().ok_or(libc::EIO)?;
            let st = sys::stat_at(&self.open(&guard, above)?.fd, name)?;
            if sys::kind_of(&st) != libc::S_IFREG || st.st_size as u64 != size {
                return Err(libc::EIO);
            }
        }
        for folder in &plan.folders {
            self.open(&guard, &at.iter().chain(&folder.rel).cloned().collect::<Comps>())?;
        }
        // The original is as it was copied.
        let unchanged = |dir: &OwnedFd, file: &FileCopy, copied: Stamp| -> Res<()> {
            if stamp(&sys::stat_at(dir, &file.name)?) == copied { Ok(()) } else { Err(libc::ESTALE) }
        };
        for (file, &copied) in plan.files.iter().zip(&stamps) {
            unchanged(&holding(file)?, file, copied)?;
        }
        for folder in &plan.folders {
            let dir = from.ops.open_source(from.guard, &plan.src_rel(&folder.rel), folder.source)?;
            if sys::mtime_of(&sys::fstat(&dir.fd)?) != folder.mtime {
                return Err(libc::ESTALE);
            }
        }
        for (file, &copied) in plan.files.iter().zip(&stamps) {
            let dir = holding(file)?;
            unchanged(&dir, file, copied)?;
            sys::remove_at(&dir, &file.name, false)?;
        }
        for folder in plan.folders.iter().rev() {
            let src = plan.src_rel(&folder.rel);
            let (name, above) = src.split_last().ok_or(libc::EIO)?;
            let id = if folder.rel.is_empty() { parent_id } else { plan.folders[folder.parent].source };
            let dir = from.ops.open_source(from.guard, above, id)?;
            if sys::id_of(&sys::stat_at(&dir.fd, name)?) != folder.source {
                return Err(libc::ESTALE);
            }
            // Fails, keeping it, if anything has been put in it.
            sys::remove_at(&dir.fd, name, true)?;
        }
        Ok(())
    }

    fn copy_between<S: AsRef<[u8]>>(
        &self,
        from: &From,
        sources: &[S],
        dest_dir: &[u8],
        on_conflict: Conflict,
        mut progress: impl FnMut(Progress),
        cancel: &AtomicBool,
    ) -> (Vec<Outcome>, Vec<Plan>) {
        let all = |e: i32| (vec![Outcome::Failed(e); sources.len()], Vec::new());
        let same = self.root == from.ops.root;
        let setup = || -> Res<(Comps, Guard, Dir)> {
            let comps = self.parse_dir(dest_dir)?;
            let guard = self.guard()?;
            let dest = self.open(&guard, &comps)?;
            Ok((comps, guard, dest))
        };
        let (comps, guard, dest) = match setup() {
            Ok(s) => s,
            Err(e) => return all(e),
        };
        let mut free = match sys::free_space(&dest.fd) {
            Ok(free) => free,
            Err(e) => return all(e),
        };
        let mut results: Vec<Option<Outcome>> = vec![None; sources.len()];
        let mut plans = Vec::new();
        for (i, source) in sources.iter().enumerate() {
            if cancel.load(SeqCst) {
                results[i] = Some(Outcome::Skipped(SkipReason::Cancelled));
                continue;
            }
            let source = source.as_ref();
            let mut plan =
                match self.plan(from, i, source, &dest, &comps, on_conflict, cancel) {
                    Ok(plan) => plan,
                    Err(outcome) => {
                        results[i] = Some(outcome);
                        continue;
                    }
                };
            let need = plan.files.iter().map(|f| f.size.div_ceil(4096) * 4096).sum::<u64>()
                + plan.folders.len() as u64 * 4096;
            if need > free {
                results[i] = Some(Outcome::Failed(libc::ENOSPC));
                continue;
            }
            free -= need;
            if let Err(e) = self.make_folders(&mut plan, &dest.fd) {
                self.discard(&plan, &dest.fd);
                results[i] = Some(Outcome::Failed(e));
                continue;
            }
            plans.push(plan);
        }

        // Items that publishing must keep in order: ones that want the same name, and one whose
        // source lies under the name that another would replace.
        let lower = |name: &[u8]| match std::str::from_utf8(name) {
            Ok(name) => name.to_lowercase().into_bytes(),
            Err(_) => name.to_ascii_lowercase(),
        };
        let keys: Vec<(Vec<u8>, Option<Vec<u8>>)> = plans
            .iter()
            .map(|p| {
                let name = lower(p.src.last().map_or(&[][..], |n| n.as_slice()));
                let under = (same && p.src.len() > comps.len() && within(&p.src, &comps))
                    .then(|| lower(&p.src[comps.len()]))
                    .filter(|_| on_conflict == Conflict::Replace);
                (name, under)
            })
            .collect();
        let mut published = vec![false; plans.len()];
        self.run(from, &plans, &dest.fd, &mut progress, cancel, &mut |ready| {
            let read_from: HashSet<&[u8]> = (0..plans.len())
                .filter(|&p| !ready[p])
                .filter_map(|p| keys[p].1.as_deref())
                .collect();
            let mut taken: HashSet<&[u8]> = HashSet::new();
            let mut chunk = Vec::new();
            for (p, plan) in plans.iter().enumerate() {
                if published[p] {
                    continue;
                }
                let name = keys[p].0.as_slice();
                let held = !ready[p] || taken.contains(name) || read_from.contains(name);
                if held {
                    taken.insert(name);
                    continue;
                }
                let outcome = self.publish_plan(&guard, plan, &dest, &comps, on_conflict);
                results[plan.index] = Some(outcome);
                published[p] = true;
                chunk.push(plan.index);
            }
            if !chunk.iter().any(|&i| {
                matches!(results[i], Some(Outcome::Done(_) | Outcome::Partial { .. }))
            }) {
                return;
            }
            // Makes the new names durable.
            let Err(error) = sync_names(&dest.fd) else { return };
            for i in chunk {
                results[i] = match results[i].take() {
                    Some(Outcome::Done(path)) => {
                        Some(Outcome::Unconfirmed { path, skipped: Vec::new(), error })
                    }
                    Some(Outcome::Partial { path, skipped }) => {
                        Some(Outcome::Unconfirmed { path, skipped, error })
                    }
                    other => other,
                };
            }
        });
        (results.into_iter().map(|r| r.unwrap_or(Outcome::Failed(libc::EIO))).collect(), plans)
    }

    /// Temporary copies that are still lying around, anywhere outside the bin: what a killed
    /// copy left behind. Copies running in this process are left out. Nothing removes them by
    /// itself; `trash` moves them to the bin. Do that only while no copy is running.
    pub fn list_leftovers(&self) -> Result<Vec<Vec<u8>>, i32> {
        let guard = self.guard()?;
        let mut found = Vec::new();
        let mut todo = vec![Comps::new()];
        while let Some(comps) = todo.pop() {
            let listing = self.open(&guard, &comps).and_then(|d| Ok((sys::list(&d.fd)?, d)));
            let (names, dir) = match listing {
                Ok(listing) => listing,
                // Not ours to look into, or gone by now.
                Err(
                    libc::EACCES
                    | libc::EPERM
                    | libc::ENOENT
                    | libc::ENOTDIR
                    | libc::ELOOP
                    | libc::EXDEV,
                ) if !comps.is_empty() => continue,
                Err(e) => return Err(e),
            };
            for name in names {
                let child = || comps.iter().cloned().chain([name.clone()]).collect::<Comps>();
                if name.starts_with(TEMP_PREFIX) || name.starts_with(OLD_TEMP_PREFIX) {
                    if !active().contains(&name) {
                        found.push(self.full_path(&child()));
                    }
                } else if sys::stat_at(&dir.fd, &name)
                    .is_ok_and(|s| sys::kind_of(&s) == libc::S_IFDIR)
                {
                    todo.push(child());
                }
            }
        }
        found.sort();
        Ok(found)
    }

    /// For each source, whether the item it would replace in `dest_dir` holds another source.
    fn holding_sources<S: AsRef<[u8]>>(&self, sources: &[S], dest_dir: &[u8]) -> Vec<bool> {
        let mut refused = vec![false; sources.len()];
        let setup = || -> Res<(Guard, Dir)> {
            let comps = self.parse_dir(dest_dir)?;
            let guard = self.guard()?;
            let dest = self.open(&guard, &comps)?;
            Ok((guard, dest))
        };
        // Whatever fails here fails again for the item itself.
        let Ok((guard, dest)) = setup() else { return refused };
        // Per source: its name, its identity and those of the folders above it.
        type Found = Option<(Vec<u8>, Id, Vec<Id>)>;
        let found: Vec<Found> = sources
            .iter()
            .map(|source| {
                let comps = self.parse(source.as_ref()).ok()?;
                let (parent, st) = self.item(&guard, &comps).ok()?;
                Some((comps.last()?.clone(), sys::id_of(&st), parent.chain))
            })
            .collect();
        // How many sources lie inside each folder.
        let mut holds: HashMap<Id, usize> = HashMap::new();
        for (_, _, parents) in found.iter().flatten() {
            for &id in parents {
                *holds.entry(id).or_default() += 1;
            }
        }
        for (refused, source) in refused.iter_mut().zip(&found) {
            let Some((name, id, parents)) = source else { continue };
            let Ok(existing) = sys::stat_at(&dest.fd, name) else { continue };
            let existing = sys::id_of(&existing);
            let own = usize::from(parents.contains(&existing));
            *refused = existing != *id && holds.get(&existing).is_some_and(|&n| n > own);
        }
        refused
    }

    /// Moves files and folders into `dest_dir`, one rename each. Symlinks move as links.
    pub fn move_to<S: AsRef<[u8]>>(
        &self,
        sources: &[S],
        dest_dir: &[u8],
        on_conflict: Conflict,
        mut progress: impl FnMut(Progress),
        cancel: &AtomicBool,
    ) -> Vec<Outcome> {
        let total = sources.len() as u64;
        let mut last: Option<Instant> = None;
        let mut report = |done: u64| {
            if done == total || last.is_none_or(|t| t.elapsed() >= TICK) {
                last = Some(Instant::now());
                progress(Progress {
                    bytes_done: 0,
                    bytes_total: 0,
                    files_done: done,
                    files_total: total,
                });
            }
        };
        let one = |source: &[u8]| -> Res<Outcome> {
            let comps = self.parse_dir(dest_dir)?;
            let guard = self.guard()?;
            let dest = self.open(&guard, &comps)?;
            let src = self.parse(source)?;
            let (parent, st) = self.item(&guard, &src)?;
            let id = sys::id_of(&st);
            let is_dir = sys::kind_of(&st) == libc::S_IFDIR;
            if is_dir && (dest.chain.contains(&id) || within(&comps, &src)) {
                return Err(libc::EINVAL);
            }
            let name = src.last().ok_or(libc::EPERM)?;
            if parent.id() == dest.id()
                && sys::stat_at(&dest.fd, name).is_ok_and(|s| sys::id_of(&s) == id)
            {
                return Ok(Outcome::Skipped(SkipReason::SameItem));
            }
            let info = Source { id, parents: &parent.chain };
            let placed = self.place(
                &guard,
                &parent.fd,
                &src[..src.len() - 1],
                name,
                &dest,
                &comps,
                name,
                on_conflict,
                Some(&info),
            )?;
            Ok(match placed {
                Placed::At(name) => {
                    let mut path = self.full_path(&comps);
                    path.push(b'/');
                    path.extend_from_slice(&name);
                    Outcome::Done(path)
                }
                Placed::Stranded(path) => {
                    Outcome::Unconfirmed { path, skipped: Vec::new(), error: libc::ESTALE }
                }
                Placed::Skip(reason) => Outcome::Skipped(reason),
            })
        };
        // Decided before anything moves: replacing one folder would take other sources with it.
        let refused = if on_conflict == Conflict::Replace {
            self.holding_sources(sources, dest_dir)
        } else {
            vec![false; sources.len()]
        };
        report(0);
        sources
            .iter()
            .enumerate()
            .map(|(i, source)| {
                let outcome = if refused[i] {
                    Outcome::Failed(HOLDS_ANOTHER_SOURCE)
                } else if cancel.load(SeqCst) {
                    Outcome::Skipped(SkipReason::Cancelled)
                } else {
                    one(source.as_ref()).unwrap_or_else(Outcome::Failed)
                };
                report(i as u64 + 1);
                outcome
            })
            .collect()
    }
}
