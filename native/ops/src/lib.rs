//! File operations for Blitz Files. They act on people's real files, so the order of priorities is:
//! never lose data, then speed.
//!
//! - Nothing is ever overwritten. A replaced item goes to the bin.
//! - Only [`Ops::delete_forever`] permanently removes user data.
//! - Every parent folder is opened from the root's descriptor one component at a time without
//!   following symlinks.
//! - One volume only; anything that would cross volumes is EXDEV.

pub mod archive;
mod copy;
mod older;
#[cfg(test)]
mod fault_tests;
#[cfg(test)]
mod faults;
mod merge;
mod undo;
#[cfg(test)]
mod volume_tests;
mod sys;
mod trash;
mod volumes;

pub use older::open_adopting;
pub use volumes::{Router, Volume};

use std::os::fd::OwnedFd;
use std::os::unix::ffi::OsStrExt;
use sys::{Id, Res};

/// What to do when the destination name is taken.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Conflict {
    Skip,
    /// Uses "name (1).ext", "name (2).ext", and so on.
    KeepBoth,
    /// Moves the existing item to the bin first.
    Replace,
    /// A folder meeting a folder is merged with it (see `Ops::merge`). Any other clash is as
    /// `Skip`.
    MergeSkip,
    /// As `MergeSkip`, with any other clash as `KeepBoth`.
    MergeKeepBoth,
    /// As `MergeSkip`, where a file meeting a file is as `Replace`. A file is never put in the
    /// place of a folder or a link, nor they in the place of anything: those are as `KeepBoth`.
    MergeReplace,
}

impl Conflict {
    pub fn merges(self) -> bool {
        matches!(self, Conflict::MergeSkip | Conflict::MergeKeepBoth | Conflict::MergeReplace)
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SkipReason {
    /// The name is taken and the mode was Skip.
    Exists,
    /// The source already is the item at the destination.
    SameItem,
    /// Symlinks are not copied.
    Symlink,
    /// Sockets, pipes and devices are not copied.
    Special,
    /// A bin item with no readable record has no place to be restored to.
    NoRecord,
    Cancelled,
    /// A move to another volume copied this item but did not remove all of the original.
    Kept,
    /// A name in an archive that would lead outside its folder, or can't be a file's name.
    Unsafe,
    /// An archive's entry that isn't what the archive says.
    Damaged,
    /// An archive's entry packed in a way this can't read.
    Unsupported,
    /// Inside a merged folder: nothing was done with this entry; an errno value.
    Failed(i32),
    /// Not put back: it is not as it was when it was moved.
    Changed,
}

/// What happened to one item.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Outcome {
    /// Completely done; the item's final path.
    Done(Vec<u8>),
    /// A folder was copied to `path`, but the listed things inside it were NOT copied. With
    /// nothing listed: the folder is incomplete. From `restore` and `restore_to`, a deletion had
    /// already removed some of it; from `delete_forever`, only some of it could be removed.
    Partial { path: Vec<u8>, skipped: Vec<(Vec<u8>, SkipReason)> },
    /// The item is at `path`, but the storage did not confirm that its name is on disk. Do not
    /// repeat the operation, and do not delete a source on the strength of this. `skipped` is as
    /// in `Partial`. With `error` ESTALE, the destination folder was moved as the item arrived,
    /// and `path` is where the item is now.
    Unconfirmed { path: Vec<u8>, skipped: Vec<(Vec<u8>, SkipReason)>, error: i32 },
    /// Nothing was done.
    Skipped(SkipReason),
    /// Nothing was done; an errno value.
    Failed(i32),
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Progress {
    pub bytes_done: u64,
    pub bytes_total: u64,
    pub files_done: u64,
    pub files_total: u64,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Kind {
    File,
    Folder,
    Symlink,
    Other,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TrashItem {
    pub id: Vec<u8>,
    /// None when the item has no readable record.
    pub original_path: Option<Vec<u8>>,
    /// Seconds since 1970; None when the item has no readable record.
    pub deleted_at: Option<u64>,
    /// Set when the item's record could not be read (an errno value): trying again may work.
    pub record_error: Option<i32>,
    /// A permanent deletion removed, or may have removed, part of this folder.
    pub incomplete: bool,
    pub kind: Kind,
    /// Where the bin keeps it now: an absolute path.
    pub stored_at: Vec<u8>,
}

/// Path components below the root.
pub(crate) type Comps = Vec<Vec<u8>>;

pub struct Ops {
    pub(crate) root: Vec<u8>,
    pub(crate) root_fd: OwnedFd,
    pub(crate) root_dev: u64,
    pub(crate) bin: Comps,
    /// A second bin that is listed, restored from and deleted from, and never put into.
    pub(crate) older: Option<Comps>,
    pub(crate) workers: usize,
    /// Set for a card or drive; see [`Ops::removable`].
    pub(crate) removable: bool,
    /// The largest file this storage takes.
    pub(crate) max_file: u64,
}

/// An open folder below the root, with the identity of every folder from the root down to it.
pub(crate) struct Dir {
    pub(crate) fd: OwnedFd,
    pub(crate) chain: Vec<Id>,
}

impl Dir {
    pub(crate) fn id(&self) -> Id {
        self.chain.last().copied().unwrap_or_default()
    }
}

/// The identities that no operation may act on, taken when an operation starts.
pub(crate) struct Guard {
    /// The root, every folder that contains a bin, and the bins.
    protected: Vec<Id>,
    bins: Vec<Id>,
}

impl Guard {
    pub(crate) fn protects(&self, id: Id) -> bool {
        self.protected.contains(&id)
    }
}

pub(crate) fn valid_name(name: &[u8]) -> Res<()> {
    if name.is_empty() || name == b"." || name == b".." || name.contains(&b'/') || name.contains(&0)
    {
        return Err(libc::EINVAL);
    }
    if name.len() > 255 {
        return Err(libc::ENAMETOOLONG);
    }
    Ok(())
}

/// At most the last `max` bytes of a name, not starting inside a UTF-8 character.
pub(crate) fn tail(name: &[u8], max: usize) -> &[u8] {
    let mut from = name.len().saturating_sub(max);
    while from < name.len() && name[from] & 0xC0 == 0x80 {
        from += 1;
    }
    &name[from..]
}

/// Whether `path` is `prefix` or lies inside it, ignoring ASCII case. Storage ignores case; the
/// identity checks cover other letters.
pub(crate) fn within(path: &[Vec<u8>], prefix: &[Vec<u8>]) -> bool {
    path.len() >= prefix.len() && path.iter().zip(prefix).all(|(a, b)| a.eq_ignore_ascii_case(b))
}

fn same_letters(a: &[u8], b: &[u8]) -> bool {
    match (std::str::from_utf8(a), std::str::from_utf8(b)) {
        (Ok(a), Ok(b)) => a.to_lowercase() == b.to_lowercase(),
        _ => a.eq_ignore_ascii_case(b),
    }
}

/// The name in `dir` of the item `id`, trying `likely` first.
fn name_of(dir: &OwnedFd, id: Id, likely: &[u8]) -> Option<Vec<u8>> {
    let is = |name: &[u8]| sys::stat_at(dir, name).is_ok_and(|s| sys::id_of(&s) == id);
    if !likely.is_empty() && is(likely) {
        return Some(likely.to_vec());
    }
    sys::list(dir).ok()?.into_iter().find(|n| is(n))
}

/// "name (n).ext", kept within 255 bytes. Folders have no extension.
fn numbered(name: &[u8], n: u32, is_dir: bool) -> Vec<u8> {
    let dot = name.iter().rposition(|&b| b == b'.');
    let split = match dot {
        Some(i) if !is_dir && i > 0 && name.len() - i <= 32 => i,
        _ => name.len(),
    };
    let (stem, ext) = name.split_at(split);
    let suffix = format!(" ({n})");
    let mut keep = stem.len().min(255 - suffix.len() - ext.len());
    // Don't cut a UTF-8 character in half.
    while keep > 0 && keep < stem.len() && stem[keep] & 0xC0 == 0x80 {
        keep -= 1;
    }
    [&stem[..keep], suffix.as_bytes(), ext].concat()
}

/// The source of a copy or move, so that Replace can't bin the source or a folder holding it.
pub(crate) struct Source<'a> {
    pub(crate) id: Id,
    pub(crate) parents: &'a [Id],
}

/// `move_to` with `Conflict::Replace` fails with this errno, and does nothing, for an item that
/// would replace a folder holding another of the items being moved.
pub const HOLDS_ANOTHER_SOURCE: i32 = libc::EBUSY;

pub(crate) enum Placed {
    At(Vec<u8>),
    /// The destination folder moved as the item arrived; its full path now.
    Stranded(Vec<u8>),
    Skip(SkipReason),
}

impl Ops {
    /// `bin_dir` must be strictly inside `root`. It is created when first needed. Also removes
    /// the empty placeholders that a killed process left; see `sys::rename_noreplace`.
    pub fn new(root: impl AsRef<[u8]>, bin_dir: impl AsRef<[u8]>) -> Result<Ops, i32> {
        let mut root = root.as_ref().to_vec();
        if root.first() != Some(&b'/') || root.contains(&0) {
            return Err(libc::EINVAL);
        }
        while root.last() == Some(&b'/') {
            root.pop();
        }
        let root_fd = sys::open_root(if root.is_empty() { b"/" } else { &root })?;
        let root_dev = sys::id_of(&sys::fstat(&root_fd)?).0;
        let mut ops = Ops { root, root_fd, root_dev, bin: Vec::new(), older: None, workers: 4, removable: false, max_file: u64::MAX };
        ops.bin = ops.parse(bin_dir.as_ref())?;
        sys::recover(&ops.root_fd, &ops.bin);
        Ok(ops)
    }

    /// Also shows, restores from and deletes from the bin at `older`, if there is one there.
    pub fn with_older_bin(mut self, older: impl AsRef<[u8]>) -> Result<Ops, i32> {
        let older = self.parse(older.as_ref())?;
        sys::recover(&self.root_fd, &older);
        self.older = Some(older);
        Ok(self)
    }

    /// The bin, and the older one.
    pub(crate) fn bins(&self) -> impl Iterator<Item = &Comps> {
        std::iter::once(&self.bin).chain(&self.older)
    }

    /// Number of threads that copy files; 4 by default.
    pub fn with_workers(mut self, workers: usize) -> Ops {
        self.workers = workers.clamp(1, 32);
        self
    }

    /// For a card or USB drive, which is FAT or exFAT: names those can't keep are refused, a file
    /// over `max_file` bytes is refused before any of its item is copied, and storage that
    /// won't take a file's date does not fail the copy.
    pub fn removable(mut self, max_file: u64) -> Ops {
        self.removable = true;
        self.max_file = max_file;
        self
    }

    /// Whether this volume's bin has the item `id`.
    pub fn holds(&self, id: &[u8]) -> bool {
        valid_name(id).is_ok()
            && self.bins().any(|bin| {
                let comps: Comps =
                    bin.iter().cloned().chain([b"files".to_vec(), id.to_vec()]).collect();
                std::fs::symlink_metadata(std::ffi::OsStr::from_bytes(&self.full_path(&comps)))
                    .is_ok()
            })
    }

    /// EILSEQ for a name that this storage can't keep as it is.
    pub(crate) fn fitting(&self, name: &[u8]) -> Res<()> {
        let bad = |b: &u8| *b < 32 || b"\"*:<>?\\|".contains(b);
        if self.removable && (name.iter().any(bad) || matches!(name.last(), Some(b'.' | b' '))) {
            return Err(libc::EILSEQ);
        }
        Ok(())
    }

    /// Splits an absolute path strictly inside the root into its components.
    pub(crate) fn parse(&self, path: &[u8]) -> Res<Comps> {
        if path.first() != Some(&b'/') {
            return Err(libc::EINVAL);
        }
        if path == self.root {
            return Err(libc::EPERM);
        }
        let rest = path
            .strip_prefix(self.root.as_slice())
            .and_then(|r| r.strip_prefix(b"/"))
            .ok_or(libc::EPERM)?;
        rest.split(|&b| b == b'/').map(|c| valid_name(c).map(|()| c.to_vec())).collect()
    }

    /// Like `parse`, also accepting the root itself: for a folder that something is put into.
    pub(crate) fn parse_dir(&self, path: &[u8]) -> Res<Comps> {
        let is_root = if self.root.is_empty() { path == b"/" } else { path == self.root };
        if is_root {
            Ok(Comps::new())
        } else {
            self.parse(path)
        }
    }

    pub(crate) fn full_path(&self, comps: &[Vec<u8>]) -> Vec<u8> {
        let mut path = self.root.clone();
        for c in comps {
            path.push(b'/');
            path.extend_from_slice(c);
        }
        path
    }

    pub(crate) fn guard(&self) -> Res<Guard> {
        let mut guard =
            Guard { protected: vec![sys::id_of(&sys::fstat(&self.root_fd)?)], bins: Vec::new() };
        for bin in self.bins() {
            let mut fd = sys::open_dir_at(&self.root_fd, b".")?;
            for (i, name) in bin.iter().enumerate() {
                fd = match sys::open_dir_at(&fd, name) {
                    Ok(fd) => fd,
                    Err(libc::ENOENT) => break,
                    Err(e) => return Err(e),
                };
                let id = sys::id_of(&sys::fstat(&fd)?);
                guard.protected.push(id);
                if i + 1 == bin.len() {
                    guard.bins.push(id);
                }
            }
        }
        Ok(guard)
    }

    fn step(&self, dir: &mut Dir, guard: &Guard, name: &[u8]) -> Res<()> {
        let fd = sys::open_dir_at(&dir.fd, name)?;
        let id = sys::id_of(&sys::fstat(&fd)?);
        if id.0 != self.root_dev {
            return Err(libc::EXDEV);
        }
        if guard.bins.contains(&id) {
            return Err(libc::EPERM);
        }
        dir.fd = fd;
        dir.chain.push(id);
        Ok(())
    }

    fn top(&self) -> Res<Dir> {
        Ok(Dir {
            fd: sys::open_dir_at(&self.root_fd, b".")?,
            chain: vec![sys::id_of(&sys::fstat(&self.root_fd)?)],
        })
    }

    /// Opens a folder without following any symlink. Refuses the bin and anything inside it.
    pub(crate) fn open(&self, guard: &Guard, comps: &[Vec<u8>]) -> Res<Dir> {
        if self.inside_a_bin(comps) {
            return Err(libc::EPERM);
        }
        let mut dir = self.top()?;
        for name in comps {
            self.step(&mut dir, guard, name)?;
        }
        Ok(dir)
    }

    /// Like `open`, creating what is missing.
    pub(crate) fn open_creating(&self, guard: &Guard, comps: &[Vec<u8>]) -> Res<Dir> {
        if self.inside_a_bin(comps) {
            return Err(libc::EPERM);
        }
        let mut dir = self.top()?;
        for name in comps {
            match sys::mkdir_at(&dir.fd, name) {
                Ok(()) | Err(libc::EEXIST) => {}
                Err(e) => return Err(e),
            }
            self.step(&mut dir, guard, name)?;
        }
        Ok(dir)
    }

    fn inside_a_bin(&self, comps: &[Vec<u8>]) -> bool {
        self.bins().any(|bin| within(comps, bin))
    }

    /// Whether a path is a bin, contains one or is inside one.
    pub(crate) fn reserved(&self, comps: &[Vec<u8>]) -> bool {
        self.bins().any(|bin| within(comps, bin) || within(bin, comps))
    }

    /// An existing item that may be acted on: its parent, its identity and its stat.
    pub(crate) fn item(&self, guard: &Guard, comps: &[Vec<u8>]) -> Res<(Dir, libc::stat)> {
        if self.reserved(comps) {
            return Err(libc::EPERM);
        }
        let (name, parents) = comps.split_last().ok_or(libc::EPERM)?;
        let parent = self.open(guard, parents)?;
        let st = sys::stat_at(&parent.fd, name)?;
        if guard.protects(sys::id_of(&st)) {
            return Err(libc::EPERM);
        }
        if sys::id_of(&st).0 != self.root_dev {
            return Err(libc::EXDEV);
        }
        Ok((parent, st))
    }

    /// Fails unless the path `comps` still leads to the folder we hold.
    fn confirm(&self, guard: &Guard, comps: &[Vec<u8>], held: &Dir) -> Res<()> {
        match self.open(guard, comps) {
            Ok(now) if now.id() == held.id() => Ok(()),
            Ok(_) | Err(libc::ENOENT | libc::ENOTDIR | libc::ELOOP | libc::EPERM) => {
                Err(libc::ESTALE)
            }
            Err(e) => Err(e),
        }
    }

    /// The names that lead from the root to an open folder, wherever it has been moved.
    fn path_of(&self, dir: &OwnedFd) -> Option<Comps> {
        let root = sys::id_of(&sys::fstat(&self.root_fd).ok()?);
        let mut fd = sys::open_dir_at(dir, b".").ok()?;
        let mut comps = Comps::new();
        loop {
            let me = sys::id_of(&sys::fstat(&fd).ok()?);
            if me == root {
                comps.reverse();
                return Some(comps);
            }
            let up = sys::open_dir_at(&fd, b"..").ok()?;
            if sys::id_of(&sys::fstat(&up).ok()?) == me {
                return None;
            }
            comps.push(name_of(&up, me, b"")?);
            fd = up;
        }
    }

    /// Gives `from_name` the name `name` in `to`, only if `comps` still names that folder. Some
    /// means that it moved just then and the item could not be taken back: where the item is.
    #[allow(clippy::too_many_arguments)]
    fn publish_as(
        &self,
        guard: &Guard,
        from: &OwnedFd,
        from_comps: &[Vec<u8>],
        from_name: &[u8],
        to: &Dir,
        comps: &[Vec<u8>],
        name: &[u8],
    ) -> Res<Option<Vec<u8>>> {
        #[cfg(test)]
        faults::chunk(name);
        self.confirm(guard, comps, to)?;
        let mine = sys::id_of(&sys::stat_at(from, from_name)?);
        sys::rename_noreplace(from, from_name, &to.fd, name, &self.log(comps))?;
        #[cfg(test)]
        faults::chunk(&[b"after:", name].concat());
        let Err(e) = self.confirm(guard, comps, to) else { return Ok(None) };
        // Moved in between. Only the item published here is taken back.
        let ours = sys::stat_at(&to.fd, name).is_ok_and(|s| sys::id_of(&s) == mine);
        let log = self.log(from_comps);
        if ours && sys::rename_noreplace(&to.fd, name, from, from_name, &log).is_ok() {
            return Err(e);
        }
        // Otherwise say where it is, if it is still in that folder.
        let Some(actual) = name_of(&to.fd, mine, name) else { return Err(e) };
        let Some(mut path) = self.path_of(&to.fd) else { return Err(e) };
        path.push(actual);
        Ok(Some(self.full_path(&path)))
    }

    /// The only way anything is put at a destination name. It never overwrites.
    /// `comps` is the destination folder's path.
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn place(
        &self,
        guard: &Guard,
        from: &OwnedFd,
        from_comps: &[Vec<u8>],
        from_name: &[u8],
        to: &Dir,
        comps: &[Vec<u8>],
        name: &[u8],
        conflict: Conflict,
        source: Option<&Source>,
    ) -> Res<Placed> {
        let target = |n: &[u8]| -> Comps {
            comps.iter().cloned().chain([n.to_vec()]).collect()
        };
        if self.reserved(&target(name)) {
            return Err(libc::EPERM);
        }
        let put = |name: &[u8]| -> Res<Placed> {
            Ok(match self.publish_as(guard, from, from_comps, from_name, to, comps, name)? {
                None => Placed::At(name.to_vec()),
                Some(path) => Placed::Stranded(path),
            })
        };
        match put(name) {
            Ok(placed) => return Ok(placed),
            Err(libc::EEXIST) => {}
            Err(e) => return Err(e),
        }
        let conflict = match conflict {
            Conflict::MergeSkip => Conflict::Skip,
            Conflict::MergeKeepBoth => Conflict::KeepBoth,
            Conflict::MergeReplace => {
                let file = |dir: &OwnedFd, name: &[u8]| -> Res<bool> {
                    Ok(sys::kind_of(&sys::stat_at(dir, name)?) == libc::S_IFREG)
                };
                if file(from, from_name)? && file(&to.fd, name)? {
                    Conflict::Replace
                } else {
                    Conflict::KeepBoth
                }
            }
            other => other,
        };
        match conflict {
            Conflict::MergeSkip | Conflict::MergeKeepBoth | Conflict::MergeReplace => Err(libc::EINVAL),
            Conflict::Skip => Ok(Placed::Skip(SkipReason::Exists)),
            Conflict::KeepBoth => {
                let is_dir = sys::kind_of(&sys::stat_at(from, from_name)?) == libc::S_IFDIR;
                for n in 1..10_000 {
                    let candidate = numbered(name, n, is_dir);
                    if self.reserved(&target(&candidate)) {
                        continue;
                    }
                    match put(&candidate) {
                        Ok(placed) => return Ok(placed),
                        Err(libc::EEXIST) => {}
                        Err(e) => return Err(e),
                    }
                }
                Err(libc::EEXIST)
            }
            Conflict::Replace => {
                let existing = sys::id_of(&sys::stat_at(&to.fd, name)?);
                if guard.protects(existing) {
                    return Err(libc::EPERM);
                }
                if let Some(source) = source {
                    if existing == source.id {
                        return Ok(Placed::Skip(SkipReason::SameItem));
                    }
                    if source.parents.contains(&existing) {
                        return Err(libc::EINVAL);
                    }
                }
                // Record it under the name it really has, which may differ in letter case.
                let names = sys::list(&to.fd)?;
                let actual = if names.iter().any(|n| n == name) {
                    name.to_vec()
                } else {
                    names
                        .into_iter()
                        .find(|n| {
                            sys::stat_at(&to.fd, n).is_ok_and(|s| sys::id_of(&s) == existing)
                        })
                        .ok_or(libc::EAGAIN)?
                };
                // The bin is reached by path, so the path must still lead to the folder we hold.
                self.confirm(guard, comps, to)?;
                let old = target(&actual);
                let id = self.bin_one(&old)?;
                put(name).inspect_err(|_| {
                    // If even this fails, the old item stays in the bin with its record.
                    self.unbin(&id, &to.fd, comps, &actual);
                })
            }
        }
    }

    /// Renames in place. Never overwrites; only the letter case of the same item may change onto
    /// an existing name. Returns the new path.
    pub fn rename(&self, path: &[u8], new_name: &[u8]) -> Result<Vec<u8>, i32> {
        let comps = self.parse(path)?;
        valid_name(new_name)?;
        self.fitting(new_name)?;
        let guard = self.guard()?;
        let (parent, st) = self.item(&guard, &comps)?;
        let old = comps.last().ok_or(libc::EPERM)?.as_slice();
        let mut new_comps = comps.clone();
        *new_comps.last_mut().ok_or(libc::EPERM)? = new_name.to_vec();
        let new_path = self.full_path(&new_comps);
        if old == new_name {
            return Ok(new_path);
        }
        let case_only = same_letters(old, new_name);
        if !case_only && self.reserved(&new_comps) {
            return Err(libc::EPERM);
        }
        let parents = &comps[..comps.len() - 1];
        let log = self.log(parents);
        let has = |name: &[u8]| -> Res<bool> { Ok(sys::list(&parent.fd)?.iter().any(|n| n == name)) };
        match sys::rename_noreplace(&parent.fd, old, &parent.fd, new_name, &log) {
            Ok(()) if !case_only || !has(old)? => return Ok(new_path),
            // Reported as done but the old spelling is still there.
            Ok(()) => {}
            Err(libc::EEXIST) => {
                let existing = sys::stat_at(&parent.fd, new_name)?;
                // A second entry spelled exactly like the new name is a different file.
                if !case_only || sys::id_of(&existing) != sys::id_of(&st) || has(new_name)? {
                    return Err(libc::EEXIST);
                }
                sys::rename_over(&parent.fd, old, &parent.fd, new_name)?;
                if has(new_name)? {
                    return Ok(new_path);
                }
            }
            Err(e) => return Err(e),
        }
        // The filesystem treated both spellings as the same entry: go through a third name. It is
        // visible, so a crash between the two renames doesn't hide the item.
        let mut through = format!("blitz-rename-{}-", copy::unique()).into_bytes();
        through.extend_from_slice(tail(old, 100));
        sys::rename_noreplace(&parent.fd, old, &parent.fd, &through, &log)?;
        if let Err(e) = sys::rename_noreplace(&parent.fd, &through, &parent.fd, new_name, &log) {
            sys::rename_noreplace(&parent.fd, &through, &parent.fd, old, &log)?;
            return Err(e);
        }
        Ok(new_path)
    }

    /// Returns the new folder's path. EEXIST if the name is taken.
    pub fn create_dir(&self, parent: &[u8], name: &[u8]) -> Result<Vec<u8>, i32> {
        let mut comps = self.parse_dir(parent)?;
        valid_name(name)?;
        self.fitting(name)?;
        let guard = self.guard()?;
        let dir = self.open(&guard, &comps)?;
        comps.push(name.to_vec());
        if self.reserved(&comps) {
            return Err(libc::EPERM);
        }
        sys::mkdir_at(&dir.fd, name)?;
        Ok(self.full_path(&comps))
    }
}
