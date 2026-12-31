//! Several volumes, each with its own [`Ops`] and its own bin. Every item is acted on by the
//! volume that holds it; what goes from one to another is copied, and a move then removes the
//! original only once the copy is verified.

use crate::sys::Res;
use crate::{Conflict, Ops, Outcome, Progress, TrashItem};
use std::sync::atomic::AtomicBool;
use std::sync::Arc;

/// A card or USB drive that is there now.
#[derive(Clone, Debug)]
pub struct Volume {
    pub root: Vec<u8>,
    /// The largest file it takes.
    pub max_file: u64,
}

/// Internal storage and the cards and drives. Made for one call and dropped after it, so that no
/// descriptor stays open on a volume: Android ends a process that holds one when it is ejected.
pub struct Router {
    internal: Arc<Ops>,
    volumes: Vec<Volume>,
    bin: String,
}

/// Which volume: 0 is internal storage.
type At = usize;

fn inside(path: &[u8], root: &[u8]) -> bool {
    path.strip_prefix(root).is_some_and(|rest| rest.is_empty() || rest[0] == b'/')
}

impl Router {
    /// `bin` is the name of the bin at the top of every volume.
    pub fn new(internal: Arc<Ops>, volumes: Vec<Volume>, bin: &str) -> Router {
        Router { internal, volumes, bin: bin.into() }
    }

    fn at(&self, path: &[u8]) -> Res<At> {
        let held = self
            .volumes
            .iter()
            .enumerate()
            .filter(|(_, v)| inside(path, &v.root))
            .max_by_key(|(_, v)| v.root.len());
        match held {
            Some((i, _)) => Ok(i + 1),
            None if inside(path, &self.internal.root) => Ok(0),
            // A card or drive that has gone.
            None if path.starts_with(b"/storage/") => Err(libc::ENODEV),
            None => Ok(0),
        }
    }

    fn open(&self, at: At) -> Res<Arc<Ops>> {
        let Some(volume) = at.checked_sub(1).and_then(|i| self.volumes.get(i)) else {
            return Ok(self.internal.clone());
        };
        let bin = [&volume.root, &b"/"[..], self.bin.as_bytes()].concat();
        match Ops::new(&volume.root, bin) {
            Ok(ops) => Ok(Arc::new(ops.removable(volume.max_file))),
            Err(libc::ENOENT) => Err(libc::ENODEV),
            Err(e) => Err(e),
        }
    }

    /// Runs `call` once for the items of each volume, and returns their outcomes in the items'
    /// own order.
    fn grouped<S: AsRef<[u8]>>(
        &self,
        items: &[S],
        at: impl Fn(&[u8]) -> Res<At>,
        mut call: impl FnMut(At, &[&[u8]]) -> Vec<Outcome>,
    ) -> Vec<Outcome> {
        let places: Vec<Res<At>> = items.iter().map(|i| at(i.as_ref())).collect();
        let mut results: Vec<Outcome> = places
            .iter()
            .map(|p| Outcome::Failed(p.err().unwrap_or(libc::EIO)))
            .collect();
        for volume in 0..=self.volumes.len() {
            let group: Vec<usize> = (0..items.len()).filter(|&i| places[i] == Ok(volume)).collect();
            if group.is_empty() {
                continue;
            }
            let part: Vec<&[u8]> = group.iter().map(|&i| items[i].as_ref()).collect();
            for (&i, outcome) in group.iter().zip(call(volume, &part)) {
                results[i] = outcome;
            }
        }
        results
    }

    /// The volume whose bin has `id`; internal storage if none does, which then says so.
    fn holder(&self, id: &[u8]) -> Res<At> {
        let found = (0..=self.volumes.len()).find(|&at| self.open(at).is_ok_and(|o| o.holds(id)));
        Ok(found.unwrap_or(0))
    }

    #[allow(clippy::too_many_arguments)]
    fn transfer<S: AsRef<[u8]>>(
        &self,
        moving: bool,
        sources: &[S],
        dest_dir: &[u8],
        on_conflict: Conflict,
        mut progress: impl FnMut(Progress),
        cancel: &AtomicBool,
    ) -> Vec<Outcome> {
        let (to, dest) = match self.at(dest_dir).and_then(|to| Ok((to, self.open(to)?))) {
            Ok(found) => found,
            Err(e) => return vec![Outcome::Failed(e); sources.len()],
        };
        // What earlier volumes' items came to.
        let mut before = [0u64; 2];
        self.grouped(sources, |s| self.at(s), |at, part| {
            let mut last = [0u64; 2];
            let report = |p: Progress| {
                last = [p.bytes_total, p.files_total];
                progress(Progress {
                    bytes_done: before[0] + p.bytes_done,
                    bytes_total: before[0] + p.bytes_total,
                    files_done: before[1] + p.files_done,
                    files_total: before[1] + p.files_total,
                });
            };
            let outcomes = match self.open(at) {
                Err(e) => vec![Outcome::Failed(e); part.len()],
                Ok(from) if on_conflict.merges() => {
                    let from = if at == to { &dest } else { &from };
                    dest.merge(from, moving, part, dest_dir, on_conflict, report, cancel)
                }
                Ok(from) => match (at == to, moving) {
                    (true, false) => dest.copy(part, dest_dir, on_conflict, report, cancel),
                    (true, true) => dest.move_to(part, dest_dir, on_conflict, report, cancel),
                    (false, false) => {
                        dest.copy_from(&from, part, dest_dir, on_conflict, report, cancel)
                    }
                    (false, true) => {
                        dest.move_from(&from, part, dest_dir, on_conflict, report, cancel)
                    }
                },
            };
            before = [before[0] + last[0], before[1] + last[1]];
            outcomes
        })
    }

    pub fn copy<S: AsRef<[u8]>>(
        &self,
        sources: &[S],
        dest_dir: &[u8],
        on_conflict: Conflict,
        progress: impl FnMut(Progress),
        cancel: &AtomicBool,
    ) -> Vec<Outcome> {
        self.transfer(false, sources, dest_dir, on_conflict, progress, cancel)
    }

    pub fn move_to<S: AsRef<[u8]>>(
        &self,
        sources: &[S],
        dest_dir: &[u8],
        on_conflict: Conflict,
        progress: impl FnMut(Progress),
        cancel: &AtomicBool,
    ) -> Vec<Outcome> {
        self.transfer(true, sources, dest_dir, on_conflict, progress, cancel)
    }

    pub fn rename(&self, path: &[u8], new_name: &[u8]) -> Res<Vec<u8>> {
        self.open(self.at(path)?)?.rename(path, new_name)
    }

    /// See [`Ops::stamp`]; empty if the item can't be looked at.
    pub fn stamp(&self, path: &[u8]) -> Vec<u8> {
        self.at(path).and_then(|at| self.open(at)).map_or_else(|_| Vec::new(), |o| o.stamp(path))
    }

    /// See [`Ops::put_back`]. EXDEV if the two are on different volumes.
    pub fn put_back(&self, now: &[u8], stamp: &[u8], was: &[u8]) -> Outcome {
        let one = || -> Res<Arc<Ops>> {
            let at = self.at(now)?;
            if self.at(was)? != at {
                return Err(libc::EXDEV);
            }
            self.open(at)
        };
        one().map_or_else(Outcome::Failed, |ops| ops.put_back(now, stamp, was))
    }

    pub fn create_dir(&self, parent: &[u8], name: &[u8]) -> Res<Vec<u8>> {
        self.open(self.at(parent)?)?.create_dir(parent, name)
    }

    /// Into a new folder on `dest_dir`'s volume, from an archive on any.
    pub fn extract(
        &self,
        zip: &[u8],
        chosen: &[Vec<u8>],
        dest_dir: &[u8],
        password: Option<&[u8]>,
        progress: impl FnMut(Progress),
        cancel: &AtomicBool,
    ) -> Outcome {
        let both = self
            .at(zip)
            .and_then(|at| self.open(at))
            .and_then(|from| Ok((from, self.open(self.at(dest_dir)?)?)));
        match both {
            Ok((from, dest)) => {
                dest.extract_from(&from, zip, chosen, dest_dir, password, progress, cancel)
            }
            Err(e) => Outcome::Failed(e),
        }
    }

    /// A new ZIP on `dest_dir`'s volume, of sources on any.
    pub fn compress<S: AsRef<[u8]>>(
        &self,
        sources: &[S],
        dest_dir: &[u8],
        name: &[u8],
        progress: impl FnMut(Progress),
        cancel: &AtomicBool,
    ) -> Vec<Outcome> {
        let open = || -> Res<_> {
            let from = sources
                .iter()
                .map(|s| self.open(self.at(s.as_ref())?))
                .collect::<Res<Vec<_>>>()?;
            Ok((from, self.open(self.at(dest_dir)?)?))
        };
        match open() {
            Ok((from, dest)) => {
                let from: Vec<&Ops> = from.iter().map(Arc::as_ref).collect();
                dest.compress_from(&from, sources, dest_dir, name, progress, cancel)
            }
            Err(e) => vec![Outcome::Failed(e); sources.len()],
        }
    }

    /// Each item goes to the bin of its own volume, by one rename.
    pub fn trash<S: AsRef<[u8]>>(&self, paths: &[S]) -> Vec<Outcome> {
        self.grouped(paths, |p| self.at(p), |at, part| match self.open(at) {
            Ok(ops) => ops.trash(part),
            Err(e) => vec![Outcome::Failed(e); part.len()],
        })
    }

    /// What is in the bins of the volumes that are there. A card or drive whose bin can't be
    /// read is left out rather than hiding the others'.
    pub fn list_trash(&self) -> Res<Vec<TrashItem>> {
        let mut items = self.internal.list_trash()?;
        for at in 1..=self.volumes.len() {
            items.extend(self.open(at).and_then(|ops| ops.list_trash()).unwrap_or_default());
        }
        Ok(items)
    }

    pub fn list_leftovers(&self) -> Res<Vec<Vec<u8>>> {
        let mut found = self.internal.list_leftovers()?;
        for at in 1..=self.volumes.len() {
            found.extend(self.open(at).and_then(|ops| ops.list_leftovers()).unwrap_or_default());
        }
        found.sort();
        found.dedup();
        Ok(found)
    }

    pub fn restore<S: AsRef<[u8]>>(&self, ids: &[S], on_conflict: Conflict) -> Vec<Outcome> {
        self.grouped(ids, |id| self.holder(id), |at, part| match self.open(at) {
            Ok(ops) => ops.restore(part, on_conflict),
            Err(e) => vec![Outcome::Failed(e); part.len()],
        })
    }

    /// EXDEV for an item whose bin is on another volume than `dest_dir`.
    pub fn restore_to<S: AsRef<[u8]>>(
        &self,
        ids: &[S],
        dest_dir: &[u8],
        on_conflict: Conflict,
    ) -> Vec<Outcome> {
        let to = self.at(dest_dir);
        let at = |id: &[u8]| {
            let at = self.holder(id)?;
            if at == to? { Ok(at) } else { Err(libc::EXDEV) }
        };
        self.grouped(ids, at, |at, part| match self.open(at) {
            Ok(ops) => ops.restore_to(part, dest_dir, on_conflict),
            Err(e) => vec![Outcome::Failed(e); part.len()],
        })
    }

    pub fn delete_forever<S: AsRef<[u8]>>(&self, ids: &[S]) -> Vec<Outcome> {
        self.grouped(ids, |id| self.holder(id), |at, part| match self.open(at) {
            Ok(ops) => ops.delete_forever(part),
            Err(e) => vec![Outcome::Failed(e); part.len()],
        })
    }
}
