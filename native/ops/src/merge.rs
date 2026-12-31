//! Merging a folder into the folder that has its name. It walks the two side by side and hands
//! everything that only one side has, and every file, to `copy`, `copy_from`, `move_to` or
//! `move_from`, a folder at a time: what those promise about a single item therefore holds for
//! each entry of a merge. Nothing that was at the destination is removed; a replaced file goes
//! to the bin. A move removes a source folder only once it is empty.

use crate::sys::{self, Id, Res};
use crate::{Comps, Conflict, Guard, Ops, Outcome, Progress, SkipReason};
use std::collections::HashSet;
use std::os::fd::OwnedFd;
use std::sync::atomic::{AtomicBool, Ordering::SeqCst};

const MAX_DEPTH: usize = 512;

/// What merging one folder, with everything below it, came to.
#[derive(Default)]
struct Tally {
    /// Something was put at the destination, or taken from the source.
    changed: bool,
    skipped: Vec<(Vec<u8>, SkipReason)>,
    unconfirmed: Option<i32>,
}

impl Tally {
    /// Takes in what one entry, at `path`, came to.
    fn take(&mut self, path: Vec<u8>, outcome: Outcome) {
        match outcome {
            Outcome::Done(_) => self.changed = true,
            Outcome::Partial { skipped, .. } => {
                self.changed = true;
                self.skipped.extend(skipped);
            }
            Outcome::Unconfirmed { skipped, error, .. } => {
                self.changed = true;
                self.unconfirmed = Some(error);
                self.skipped.extend(skipped);
            }
            Outcome::Skipped(reason) => self.skipped.push((path, reason)),
            Outcome::Failed(e) => self.skipped.push((path, SkipReason::Failed(e))),
        }
    }

    fn add(&mut self, below: Tally) {
        self.changed |= below.changed;
        self.unconfirmed = self.unconfirmed.or(below.unconfirmed);
        self.skipped.extend(below.skipped);
    }

    /// What it came to for the folder as one item, which is now part of the folder at `path`.
    fn outcome(self, path: Vec<u8>) -> Outcome {
        let Tally { changed, skipped, unconfirmed } = self;
        if let Some(error) = unconfirmed {
            return Outcome::Unconfirmed { path, skipped, error };
        }
        if skipped.is_empty() {
            return Outcome::Done(path);
        }
        // Nothing at all was done: said as for any other item.
        if !changed {
            let failed = skipped.iter().find_map(|s| match s.1 {
                SkipReason::Failed(e) => Some(e),
                _ => None,
            });
            if let Some(e) = failed {
                return Outcome::Failed(e);
            }
            let first = skipped[0].1;
            let simple = matches!(first, SkipReason::Exists | SkipReason::Cancelled);
            if simple && skipped.iter().all(|s| s.1 == first) {
                return Outcome::Skipped(first);
            }
        }
        Outcome::Partial { path, skipped }
    }
}

/// What a source meets at the destination.
enum Meets {
    /// Nothing, under its name.
    Nothing,
    /// Something that the chosen conflict mode decides about.
    Clash,
    /// Something that must not be replaced.
    Keep,
    /// A folder, and it is one: they are merged.
    Folder,
}

/// One item's end: what a single call said, or what a merge of it came to and where.
enum End {
    Item(Outcome),
    Merged(Tally, Vec<u8>),
}

struct Merge<'a> {
    to: &'a Ops,
    from: &'a Ops,
    to_guard: Guard,
    from_guard: Guard,
    moving: bool,
    /// Source and destination are on one volume.
    same: bool,
    conflict: Conflict,
    progress: &'a mut dyn FnMut(Progress),
    cancel: &'a AtomicBool,
    /// Never replaced: the items asked for, and what this call has put under a name twice asked.
    untouchable: HashSet<Id>,
    done: Progress,
}

/// Names that storage may take for one.
fn folded(name: &[u8]) -> Vec<u8> {
    match std::str::from_utf8(name) {
        Ok(name) => name.to_lowercase().into_bytes(),
        Err(_) => name.to_ascii_lowercase(),
    }
}

fn is_folder(st: &libc::stat) -> bool {
    sys::kind_of(st) == libc::S_IFDIR
}

/// The spelling that `dir` has for the entry `id`, which `name` leads to.
fn spelled(dir: &OwnedFd, id: Id, name: &[u8]) -> Res<Vec<u8>> {
    let names = sys::list(dir)?;
    if names.iter().any(|n| n == name) {
        return Ok(name.to_vec());
    }
    let is = |n: &Vec<u8>| sys::stat_at(dir, n).is_ok_and(|s| sys::id_of(&s) == id);
    names.into_iter().find(is).ok_or(libc::EAGAIN)
}

impl Merge<'_> {
    fn cancelled(&self) -> bool {
        self.cancel.load(SeqCst)
    }

    /// Bytes and files of everything at `comps`, for progress only.
    fn count(&mut self, comps: &[Vec<u8>]) {
        let mut todo = vec![comps.to_vec()];
        while let Some(at) = todo.pop() {
            let Some((name, above)) = at.split_last() else { continue };
            let Ok(parent) = self.from.open(&self.from_guard, above) else { continue };
            let Ok(st) = sys::stat_at(&parent.fd, name) else { continue };
            if is_folder(&st) {
                let below = self.from.open(&self.from_guard, &at).and_then(|d| sys::list(&d.fd));
                if at.len() <= MAX_DEPTH && !self.cancelled() {
                    for name in below.unwrap_or_default() {
                        todo.push(at.iter().cloned().chain([name]).collect());
                    }
                }
            } else if sys::kind_of(&st) == libc::S_IFREG {
                self.done.bytes_total += st.st_size as u64;
                self.done.files_total += 1;
            }
        }
    }

    /// Hands `sources` to the one call that does this kind of transfer.
    fn transfer(&mut self, sources: &[&Comps], dest: &[Vec<u8>], conflict: Conflict) -> Vec<Outcome> {
        if sources.is_empty() {
            return Vec::new();
        }
        let paths: Vec<Vec<u8>> = sources.iter().map(|s| self.from.full_path(s)).collect();
        let dest = self.to.full_path(dest);
        let (to, from, cancel) = (self.to, self.from, self.cancel);
        // A move on one volume renames, and counts the items asked for instead.
        if self.same && self.moving {
            return to.move_to(&paths, &dest, conflict, |_| {}, cancel);
        }
        let before = self.done;
        let mut last = before;
        let progress = &mut *self.progress;
        let report = |p: Progress| {
            last.bytes_done = (before.bytes_done + p.bytes_done).min(before.bytes_total);
            last.files_done = (before.files_done + p.files_done).min(before.files_total);
            progress(last);
        };
        let outcomes = match (self.same, self.moving) {
            (true, _) => to.copy(&paths, &dest, conflict, report, cancel),
            (false, false) => to.copy_from(from, &paths, &dest, conflict, report, cancel),
            (false, true) => to.move_from(from, &paths, &dest, conflict, report, cancel),
        };
        self.done = last;
        outcomes
    }

    /// Looks at what `source` meets in the folder `dest`. Err is its outcome already.
    fn meets(&self, source: &[Vec<u8>], dest: &[Vec<u8>]) -> Result<Meets, Outcome> {
        let failed = Outcome::Failed;
        let (parent, st) = self.from.item(&self.from_guard, source).map_err(failed)?;
        let name = source.last().ok_or(failed(libc::EPERM))?;
        let into = self.to.open(&self.to_guard, dest).map_err(failed)?;
        let existing = match sys::stat_at(&into.fd, name) {
            Ok(existing) => existing,
            Err(libc::ENOENT) => return Ok(Meets::Nothing),
            Err(e) => return Err(failed(e)),
        };
        let (id, there) = (sys::id_of(&st), sys::id_of(&existing));
        if id == there {
            return Ok(Meets::Clash);
        }
        if is_folder(&st) && is_folder(&existing) {
            let target: Comps = dest.iter().chain([name]).cloned().collect();
            if self.to.reserved(&target) || self.to_guard.protects(there) {
                return Err(failed(libc::EPERM));
            }
            // Into itself, or into a folder that holds it.
            if into.chain.contains(&id) || parent.chain.contains(&there) {
                return Err(failed(libc::EINVAL));
            }
            return Ok(Meets::Folder);
        }
        Ok(if self.untouchable.contains(&there) { Meets::Keep } else { Meets::Clash })
    }

    /// Puts each of `sources` into the folder `dest`; one end for each, in order.
    fn items(&mut self, sources: &[Comps], dest: &[Vec<u8>], depth: usize) -> Vec<End> {
        let mut ends: Vec<Option<End>> = sources.iter().map(|_| None).collect();
        let mut todo: Vec<usize> = (0..sources.len()).collect();
        while !todo.is_empty() {
            // Nothing there under its name, then what clashes, then what must keep both.
            let mut groups: [Vec<usize>; 3] = Default::default();
            let mut folders = Vec::new();
            // Of two that want one name, the second is looked at once the first is there.
            let mut later = Vec::new();
            let mut names = HashSet::new();
            for i in std::mem::take(&mut todo) {
                if self.cancelled() {
                    ends[i] = Some(End::Item(Outcome::Skipped(SkipReason::Cancelled)));
                    continue;
                }
                if !names.insert(folded(sources[i].last().map_or(&[][..], |n| n))) {
                    later.push(i);
                    continue;
                }
                match self.meets(&sources[i], dest) {
                    Ok(Meets::Nothing) => groups[0].push(i),
                    Ok(Meets::Clash) => groups[1].push(i),
                    Ok(Meets::Keep) => groups[2].push(i),
                    Ok(Meets::Folder) => folders.push(i),
                    Err(outcome) => ends[i] = Some(End::Item(outcome)),
                }
            }
            let keep = match self.conflict {
                Conflict::MergeSkip => Conflict::MergeSkip,
                _ => Conflict::MergeKeepBoth,
            };
            // A name that turns out to be taken after all keeps both: nothing is replaced that
            // wasn't seen to be there.
            let modes = [Conflict::MergeKeepBoth, self.conflict, keep];
            for (group, mode) in groups.iter().zip(modes) {
                let batch: Vec<&Comps> = group.iter().map(|&i| &sources[i]).collect();
                for (&i, outcome) in group.iter().zip(self.transfer(&batch, dest, mode)) {
                    if !later.is_empty() {
                        self.protect(&outcome);
                    }
                    ends[i] = Some(End::Item(outcome));
                }
            }
            for i in folders {
                ends[i] = Some(self.folder(&sources[i], dest, depth));
            }
            todo = later;
        }
        ends.into_iter().map(|e| e.unwrap_or(End::Item(Outcome::Failed(libc::EIO)))).collect()
    }

    /// Keeps what `outcome` put there from being replaced by another source of the same name.
    fn protect(&mut self, outcome: &Outcome) {
        let (Outcome::Done(path) | Outcome::Partial { path, .. }) = outcome else { return };
        let look = || -> Res<Id> {
            let comps = self.to.parse(path)?;
            let (name, above) = comps.split_last().ok_or(libc::EPERM)?;
            let dir = self.to.open(&self.to_guard, above)?;
            Ok(sys::id_of(&sys::stat_at(&dir.fd, name)?))
        };
        if let Ok(id) = look() {
            self.untouchable.insert(id);
        }
    }

    /// Merges the folder `source` into the folder of its name in `dest`.
    fn folder(&mut self, source: &[Vec<u8>], dest: &[Vec<u8>], depth: usize) -> End {
        let open = || -> Res<_> {
            if depth >= MAX_DEPTH {
                return Err(libc::ENAMETOOLONG);
            }
            let name = source.last().ok_or(libc::EPERM)?;
            let into = self.to.open(&self.to_guard, dest)?;
            let there = sys::id_of(&sys::stat_at(&into.fd, name)?);
            let target: Comps =
                dest.iter().cloned().chain([spelled(&into.fd, there, name)?]).collect();
            let dir = self.from.open(&self.from_guard, source)?;
            let mut names = sys::list(&dir.fd)?;
            names.sort();
            Ok((target, dir.id(), names))
        };
        let (target, id, names) = match open() {
            Ok(open) => open,
            Err(e) => return End::Item(Outcome::Failed(e)),
        };
        let children: Vec<Comps> =
            names.into_iter().map(|n| source.iter().cloned().chain([n]).collect()).collect();
        let mut tally = Tally::default();
        for (child, end) in children.iter().zip(self.items(&children, &target, depth + 1)) {
            match end {
                End::Item(outcome) => tally.take(self.from.full_path(child), outcome),
                End::Merged(below, _) => tally.add(below),
            }
        }
        if self.moving {
            match self.remove_emptied(source, id) {
                Ok(()) => tally.changed = true,
                // What was left out is why it isn't empty, and is listed already. Otherwise
                // something has appeared in it, or it can't be removed.
                Err(_) => {
                    let mut below = self.from.full_path(source);
                    below.push(b'/');
                    if !tally.skipped.iter().any(|s| s.0.starts_with(&below)) {
                        tally.skipped.push((self.from.full_path(source), SkipReason::Kept));
                    }
                }
            }
        }
        End::Merged(tally, self.to.full_path(&target))
    }

    /// Removes a source folder that a move has emptied. It fails if anything is in it.
    fn remove_emptied(&self, source: &[Vec<u8>], id: Id) -> Res<()> {
        let (name, above) = source.split_last().ok_or(libc::EPERM)?;
        let parent = self.from.open(&self.from_guard, above)?;
        #[cfg(test)]
        crate::faults::chunk(&[&b"rmdir:"[..], name].concat());
        if sys::id_of(&sys::stat_at(&parent.fd, name)?) != id {
            return Err(libc::ESTALE);
        }
        sys::remove_at(&parent.fd, name, true)
    }
}

impl Ops {
    /// Copies or moves `sources`, which lie on `from` (this volume, or another), into
    /// `dest_dir`, merging each folder that meets a folder of its name; `conflict` is one of the
    /// `Merge` modes and says what happens to every other clash, at any depth. One outcome per
    /// source: a merged folder is `Partial` if anything in it was left out, with that listed,
    /// and its path is the folder it is now part of.
    #[allow(clippy::too_many_arguments)]
    pub fn merge<S: AsRef<[u8]>>(
        &self,
        from: &Ops,
        moving: bool,
        sources: &[S],
        dest_dir: &[u8],
        conflict: Conflict,
        mut progress: impl FnMut(Progress),
        cancel: &AtomicBool,
    ) -> Vec<Outcome> {
        let setup = || -> Res<_> {
            if !conflict.merges() {
                return Err(libc::EINVAL);
            }
            let dest = self.parse_dir(dest_dir)?;
            let (to_guard, from_guard) = (self.guard()?, from.guard()?);
            self.open(&to_guard, &dest)?;
            Ok((dest, to_guard, from_guard))
        };
        let (dest, to_guard, from_guard) = match setup() {
            Ok(setup) => setup,
            Err(e) => return vec![Outcome::Failed(e); sources.len()],
        };
        let mut merge = Merge {
            to: self,
            from,
            to_guard,
            from_guard,
            moving,
            same: self.root == from.root,
            conflict,
            progress: &mut progress,
            cancel,
            untouchable: HashSet::new(),
            done: Progress { bytes_done: 0, bytes_total: 0, files_done: 0, files_total: 0 },
        };
        let parsed: Vec<Res<Comps>> = sources.iter().map(|s| from.parse(s.as_ref())).collect();
        for comps in parsed.iter().flatten() {
            if let Ok((_, st)) = from.item(&merge.from_guard, comps) {
                merge.untouchable.insert(sys::id_of(&st));
            }
        }
        let renames = merge.same && moving;
        if renames {
            merge.done.files_total = sources.len() as u64;
        } else {
            parsed.iter().flatten().for_each(|comps| merge.count(comps));
        }
        (merge.progress)(merge.done);
        let good: Vec<Comps> = parsed.iter().flatten().cloned().collect();
        // A renaming move goes item by item, for its progress; copies go together.
        let ends: Vec<End> = if renames {
            let mut ends = Vec::new();
            for source in good.chunks(1) {
                ends.extend(merge.items(source, &dest, 0));
                merge.done.files_done += 1;
                (merge.progress)(merge.done);
            }
            ends
        } else {
            merge.items(&good, &dest, 0)
        };
        let mut ends = ends.into_iter();
        let outcomes = parsed
            .iter()
            .map(|source| match source {
                Err(e) => Outcome::Failed(*e),
                Ok(_) => match ends.next() {
                    Some(End::Item(outcome)) => outcome,
                    Some(End::Merged(tally, path)) => tally.outcome(path),
                    None => Outcome::Failed(libc::EIO),
                },
            })
            .collect();
        merge.done.files_done = merge.done.files_total;
        merge.done.bytes_done = merge.done.bytes_total;
        if !cancel.load(SeqCst) {
            (merge.progress)(merge.done);
        }
        outcomes
    }
}
