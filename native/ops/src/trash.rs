//! The bin: `<bin_dir>/files/<id>` holds the items, `<bin_dir>/records/<batch>.rec` says where
//! each came from. Moving in and out is one rename.

use crate::sys::{self, Id, Log, Res};
use crate::{same_letters, tail, valid_name, Comps, Conflict, Kind, Ops, Outcome, Placed, SkipReason, TrashItem};
use std::collections::{HashMap, HashSet};
use std::os::fd::OwnedFd;
use std::sync::{Condvar, Mutex, MutexGuard};
use std::thread::ThreadId;

const FILES: &[u8] = b"files";
const RECORDS: &[u8] = b"records";
const MAGIC: &[u8; 8] = b"BOLTBIN1";
const MAX_RECORD: usize = 64 * 1024 * 1024;

/// Keeps a record from being tidied away while its batch is still moving.
static BIN_LOCK: Mutex<()> = Mutex::new(());

/// The bin items that an operation is working on. Shared by every `Ops`.
static CLAIMS: Mutex<Vec<Claimed>> = Mutex::new(Vec::new());
static RELEASED: Condvar = Condvar::new();

struct Claimed {
    item: Id,
    name: Vec<u8>,
    owner: ThreadId,
}

fn claims() -> MutexGuard<'static, Vec<Claimed>> {
    CLAIMS.lock().unwrap_or_else(|e| e.into_inner())
}

/// The only right to restore or delete one item in the bin, under every name it gets, until
/// dropped.
struct Claim(Id);

impl Claim {
    /// Waits for whoever has the item. ENOENT if it is gone by then; EBUSY if this very thread
    /// has it, from inside its own operation. Another spelling of the id on storage that ignores
    /// case is the same claim.
    fn take(files: &OwnedFd, id: &[u8]) -> Res<Claim> {
        let mut held = claims();
        loop {
            let item = sys::id_of(&sys::stat_at(files, id)?);
            let other = held.iter().find(|c| c.item == item && same_letters(&c.name, id));
            match other {
                None => {
                    let owner = std::thread::current().id();
                    held.push(Claimed { item, name: id.to_vec(), owner });
                    return Ok(Claim(item));
                }
                Some(c) if c.owner == std::thread::current().id() => return Err(libc::EBUSY),
                Some(_) => held = RELEASED.wait(held).unwrap_or_else(|e| e.into_inner()),
            }
        }
    }

    /// Claims a name the item is about to get.
    fn also(&self, name: &[u8]) {
        let owner = std::thread::current().id();
        claims().push(Claimed { item: self.0, name: name.to_vec(), owner });
    }
}

impl Drop for Claim {
    fn drop(&mut self) {
        let me = std::thread::current().id();
        claims().retain(|c| c.item != self.0 || c.owner != me);
        RELEASED.notify_all();
    }
}

/// Says that a folder in the bin may have lost some of its contents. Written and fsynced before
/// anything in it is removed.
struct Mark {
    /// The record file in `records` that holds it.
    file: Vec<u8>,
    /// The id the item was deleted under, which its record names.
    id: Vec<u8>,
    /// The name it has while it is being emptied.
    private: Vec<u8>,
}

impl Mark {
    fn is_of(&self, name: &[u8]) -> bool {
        same_letters(&self.private, name) || same_letters(&self.id, name)
    }
}

/// An error means that it is unknown which items are whole.
fn read_marks(records: &OwnedFd) -> Res<Vec<Mark>> {
    let mut marks = Vec::new();
    for file in sys::list(records)? {
        if !file.ends_with(b".part") {
            continue;
        }
        let fd = match sys::open_at(records, &file, libc::O_RDONLY | libc::O_NONBLOCK, 0) {
            Ok(fd) => fd,
            Err(libc::ENOENT) => continue,
            Err(e) => return Err(e),
        };
        let mut data = vec![0u8; 1024];
        let mut len = 0;
        loop {
            match sys::read(&fd, &mut data[len..])? {
                0 => break,
                n => len += n,
            }
        }
        // A damaged one was never finished, so nothing was removed under it.
        let Some((body, sum)) = data[..len].split_at_checked(len.saturating_sub(8)) else {
            continue;
        };
        if sum.try_into().map(u64::from_le_bytes).ok() != Some(checksum(body)) {
            continue;
        }
        let mut names = body.split(|&b| b == 0).map(<[u8]>::to_vec);
        if let (Some(id), Some(private)) = (names.next(), names.next()) {
            marks.push(Mark { file, id, private });
        }
    }
    Ok(marks)
}

fn write_mark(records: &OwnedFd, unique: &str, id: &[u8], private: &[u8]) -> Res<Vec<u8>> {
    let file = format!("{unique}.part").into_bytes();
    let mut data = [id, b"\0", private].concat();
    let sum = checksum(&data);
    data.extend_from_slice(&sum.to_le_bytes());
    let flags = libc::O_WRONLY | libc::O_CREAT | libc::O_EXCL;
    let fd = sys::open_at(records, &file, flags, 0o600)?;
    sys::write_all(&fd, &data)
        .and_then(|()| sys::fsync(&fd))
        .and_then(|()| sys::close(fd))
        .and_then(|()| sys::fsync(records))
        .inspect_err(|_| {
            let _ = sys::remove_at(records, &file, false);
        })?;
    Ok(file)
}

/// The id that the item called `name` was deleted under.
fn recorded_id<'a>(marks: &'a [Mark], name: &'a [u8]) -> &'a [u8] {
    marks.iter().find(|m| m.is_of(name)).map_or(name, |m| &m.id)
}

fn forget_marks(records: &OwnedFd, marks: &[Mark], name: &[u8]) {
    for mark in marks.iter().filter(|m| m.is_of(name) || m.id == recorded_id(marks, name)) {
        let _ = sys::remove_at(records, &mark.file, false);
    }
}

/// How a permanent removal ended, short of an error that left the item whole.
enum Removed {
    All,
    Part,
}

/// The folder `name` in `dir`, both below the root.
fn child(dir: &[Vec<u8>], name: &[u8]) -> Comps {
    dir.iter().cloned().chain([name.to_vec()]).collect()
}

struct Bin {
    /// Below the root.
    at: Comps,
    files: OwnedFd,
    records: OwnedFd,
}

#[derive(Debug, PartialEq)]
pub(crate) struct Entry {
    pub(crate) id: Vec<u8>,
    /// Relative to the root, components joined with '/'.
    pub(crate) path: Vec<u8>,
    pub(crate) kind: u8,
}

fn kind_code(mode: libc::mode_t) -> u8 {
    match mode {
        libc::S_IFREG => 0,
        libc::S_IFDIR => 1,
        libc::S_IFLNK => 2,
        _ => 3,
    }
}

pub(crate) fn checksum(data: &[u8]) -> u64 {
    // FNV-1a.
    data.iter().fold(0xcbf2_9ce4_8422_2325, |h, &b| (h ^ u64::from(b)).wrapping_mul(0x100_0000_01b3))
}

pub(crate) fn encode(deleted_at: u64, entries: &[Entry]) -> Vec<u8> {
    let mut out = MAGIC.to_vec();
    out.extend_from_slice(&deleted_at.to_le_bytes());
    out.extend_from_slice(&(entries.len() as u32).to_le_bytes());
    for e in entries {
        for field in [&e.id, &e.path] {
            out.extend_from_slice(&(field.len() as u32).to_le_bytes());
            out.extend_from_slice(field);
        }
        out.push(e.kind);
    }
    let sum = checksum(&out);
    out.extend_from_slice(&sum.to_le_bytes());
    out
}

/// None for anything damaged or truncated.
pub(crate) fn decode(data: &[u8]) -> Option<(u64, Vec<Entry>)> {
    let (body, sum) = data.split_at_checked(data.len().checked_sub(8)?)?;
    if checksum(body) != u64::from_le_bytes(sum.try_into().ok()?) {
        return None;
    }
    let mut rest = body.strip_prefix(MAGIC)?;
    fn take<'a>(rest: &mut &'a [u8], n: usize) -> Option<&'a [u8]> {
        let (head, tail) = rest.split_at_checked(n)?;
        *rest = tail;
        Some(head)
    }
    fn field(rest: &mut &[u8]) -> Option<Vec<u8>> {
        let n = u32::from_le_bytes(take(rest, 4)?.try_into().ok()?);
        take(rest, n as usize).map(<[u8]>::to_vec)
    }
    let deleted_at = u64::from_le_bytes(take(&mut rest, 8)?.try_into().ok()?);
    let count = u32::from_le_bytes(take(&mut rest, 4)?.try_into().ok()?);
    let mut entries = Vec::new();
    for _ in 0..count {
        let id = field(&mut rest)?;
        let path = field(&mut rest)?;
        let kind = take(&mut rest, 1)?[0];
        entries.push(Entry { id, path, kind });
    }
    rest.is_empty().then_some((deleted_at, entries))
}

/// The id is the bin name. It ends with the original name, so an item whose record is lost can
/// still be recognised.
fn item_id(batch: &str, index: usize, name: &[u8]) -> Vec<u8> {
    let mut id = format!("{batch}.{index}~").into_bytes();
    id.extend_from_slice(tail(name, 255 - id.len()));
    id
}

/// Ok(None) is a record that is not there or is damaged. An error means it could not be read
/// now, which says nothing about what is in it.
fn read_record(records: &OwnedFd, name: &[u8]) -> Res<Option<(u64, Vec<Entry>)>> {
    #[cfg(test)]
    if crate::faults::take(crate::faults::Fault::RecordRead) {
        return Err(libc::EIO);
    }
    let fd = match sys::open_at(records, name, libc::O_RDONLY | libc::O_NONBLOCK, 0) {
        Ok(fd) => fd,
        Err(libc::ENOENT | libc::ELOOP) => return Ok(None),
        Err(e) => return Err(e),
    };
    let st = sys::fstat(&fd)?;
    if sys::kind_of(&st) != libc::S_IFREG || st.st_size as u64 > MAX_RECORD as u64 {
        return Ok(None);
    }
    let mut data = Vec::new();
    let mut buf = [0u8; 16 * 1024];
    loop {
        match sys::read(&fd, &mut buf)? {
            0 => return Ok(decode(&data)),
            n => data.extend_from_slice(&buf[..n]),
        }
        if data.len() > MAX_RECORD {
            return Ok(None);
        }
    }
}

struct Records {
    /// By item id: (path, deletion time).
    found: HashMap<Vec<u8>, (Vec<u8>, u64)>,
    /// By batch: why its record could not be read.
    unreadable: HashMap<Vec<u8>, i32>,
}

impl Records {
    /// Why the record that would name this item could not be read.
    fn error(&self, id: &[u8]) -> Option<i32> {
        let batch = id.split(|&b| b == b'.').next()?;
        self.unreadable.get(batch).copied()
    }
}

/// Every record that can be read, and which ones could not.
fn read_records(records: &OwnedFd) -> Res<Records> {
    let mut all = Records { found: HashMap::new(), unreadable: HashMap::new() };
    for name in sys::list(records)? {
        let Some(batch) = name.strip_suffix(b".rec") else { continue };
        match read_record(records, &name) {
            Ok(Some((at, entries))) => {
                all.found.extend(entries.into_iter().map(|e| (e.id, (e.path, at))));
            }
            Ok(None) => {}
            Err(e) => {
                all.unreadable.insert(batch.to_vec(), e);
            }
        }
    }
    Ok(all)
}

/// The name an item had before it got its id.
fn original_name(id: &[u8]) -> &[u8] {
    let Some(at) = id.iter().position(|&b| b == b'~') else { return id };
    let (ours, name) = (&id[..at], &id[at + 1..]);
    if (ours.contains(&b'.') || ours.starts_with(b"deleting-")) && valid_name(name).is_ok() {
        name
    } else {
        id
    }
}

/// Writes and syncs a batch's record under a temporary name, then gives it its real name. Every
/// step is checked; nothing may move unless this succeeds.
fn write_record(records: &OwnedFd, batch: &str, data: &[u8], log: &Log) -> Res<Vec<u8>> {
    let temp = format!("{batch}.tmp").into_bytes();
    let name = format!("{batch}.rec").into_bytes();
    let flags = libc::O_WRONLY | libc::O_CREAT | libc::O_EXCL;
    let fd = sys::open_at(records, &temp, flags, 0o600)?;
    let mut current = &temp;
    let result = sys::write_all(&fd, data)
        .and_then(|()| sys::fsync(&fd))
        .and_then(|()| sys::close(fd))
        .and_then(|()| sys::rename_noreplace(records, &temp, records, &name, log))
        .and_then(|()| {
            current = &name;
            sys::fsync(records)
        });
    match result {
        Ok(()) => Ok(name),
        Err(e) => {
            // Our own bookkeeping file, not user data.
            let _ = sys::remove_at(records, current, false);
            Err(e)
        }
    }
}

impl Ops {
    /// The bin's two folders. Without `create`, None if there is no bin yet.
    fn open_bin(&self, create: bool) -> Res<Option<Bin>> {
        self.open_bin_at(&self.bin, create)
    }

    /// Every bin that is there, the one that is put into first.
    fn open_bins(&self) -> Res<Vec<Bin>> {
        self.bins().filter_map(|at| self.open_bin_at(at, false).transpose()).collect()
    }

    fn open_bin_at(&self, at: &Comps, create: bool) -> Res<Option<Bin>> {
        let open = |parent: &OwnedFd, name: &[u8]| -> Res<OwnedFd> {
            if create {
                match sys::mkdir_at(parent, name) {
                    Ok(()) => sys::fsync(parent)?,
                    Err(libc::EEXIST) => {}
                    Err(e) => return Err(e),
                }
            }
            let fd = sys::open_dir_at(parent, name)?;
            if sys::id_of(&sys::fstat(&fd)?).0 != self.root_dev {
                return Err(libc::EXDEV);
            }
            Ok(fd)
        };
        let walk = || -> Res<Bin> {
            let mut dir = sys::open_dir_at(&self.root_fd, b".")?;
            for name in at {
                dir = open(&dir, name)?;
            }
            Ok(Bin { at: at.clone(), files: open(&dir, FILES)?, records: open(&dir, RECORDS)? })
        };
        match walk() {
            Ok(bin) => Ok(Some(bin)),
            Err(libc::ENOENT) if !create => Ok(None),
            Err(e) => Err(e),
        }
    }

    /// A folder of the bin, below the root.
    pub(crate) fn in_bin(&self, folder: &[u8]) -> Comps {
        child(&self.bin, folder)
    }

    pub(crate) fn log<'a>(&'a self, to: &'a [Vec<u8>]) -> Log<'a> {
        Log { root: &self.root_fd, bin: &self.bin, to }
    }

    /// Where `bin` keeps the item `id`.
    fn kept_at(&self, bin: &[Vec<u8>], id: &[u8]) -> Vec<u8> {
        let mut comps = child(bin, FILES);
        comps.push(id.to_vec());
        self.full_path(&comps)
    }

    /// Records a batch, then moves it into the bin. One result per item: its id.
    fn bin_items(&self, items: &[Res<Comps>]) -> Vec<Res<Vec<u8>>> {
        let _lock = BIN_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let prepare = || -> Res<_> {
            let guard = self.guard()?;
            // Look before creating anything, so a refused call leaves no trace.
            let found: Vec<Res<(Comps, libc::mode_t)>> = items
                .iter()
                .map(|item| {
                    let comps = item.clone()?;
                    let (_, st) = self.item(&guard, &comps)?;
                    Ok((comps, sys::kind_of(&st)))
                })
                .collect();
            Ok(found)
        };
        let found = match prepare() {
            Ok(found) => found,
            Err(e) => return items.iter().map(|_| Err(e)).collect(),
        };
        if found.iter().all(Result::is_err) {
            return found.into_iter().map(|f| f.map(|_| Vec::new())).collect();
        }
        let record = || -> Res<_> {
            let bin = self.open_bin(true)?.ok_or(libc::ENOENT)?;
            let guard = self.guard()?;
            let batch = crate::copy::unique();
            let entries: Vec<Entry> = found
                .iter()
                .enumerate()
                .filter_map(|(i, f)| {
                    let (comps, kind) = f.as_ref().ok()?;
                    Some(Entry {
                        id: item_id(&batch, i, comps.last()?),
                        path: comps.join(&b'/'),
                        kind: kind_code(*kind),
                    })
                })
                .collect();
            let now = std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .map_or(0, |d| d.as_secs());
            let data = encode(now, &entries);
            // A record too large to be read back would be no record at all.
            if data.len() > MAX_RECORD {
                return Err(libc::E2BIG);
            }
            let to = self.in_bin(RECORDS);
            let name = write_record(&bin.records, &batch, &data, &self.log(&to))?;
            Ok((bin, guard, batch, name))
        };
        let (bin, guard, batch, name) = match record() {
            Ok(r) => r,
            Err(e) => return found.into_iter().map(|f| f.and(Err(e))).collect(),
        };
        let results: Vec<Res<Vec<u8>>> = found
            .into_iter()
            .enumerate()
            .map(|(i, f)| {
                let (comps, _) = f?;
                // Resolved again: an earlier item of this batch may have held this one.
                let (parent, _) = self.item(&guard, &comps)?;
                let last = comps.last().ok_or(libc::EPERM)?;
                let id = item_id(&batch, i, last);
                let to = self.in_bin(FILES);
                sys::rename_noreplace(&parent.fd, last, &bin.files, &id, &self.log(&to))?;
                Ok(id)
            })
            .collect();
        if results.iter().all(Result::is_err) {
            let _ = sys::remove_at(&bin.records, &name, false);
        }
        // The items have moved whatever this returns; the record is already durable.
        let _ = sys::fsync(&bin.files);
        results
    }

    /// For Replace.
    pub(crate) fn bin_one(&self, comps: &[Vec<u8>]) -> Res<Vec<u8>> {
        self.bin_items(&[Ok(comps.to_vec())]).pop().unwrap_or(Err(libc::EIO))
    }

    /// Puts a just-replaced item back. If it can't, it stays listed in the bin.
    pub(crate) fn unbin(&self, id: &[u8], to: &OwnedFd, comps: &[Vec<u8>], name: &[u8]) {
        let Ok(Some(bin)) = self.open_bin(false) else { return };
        let Ok(_claim) = Claim::take(&bin.files, id) else { return };
        if sys::rename_noreplace(&bin.files, id, to, name, &self.log(comps)).is_ok() {
            let _lock = BIN_LOCK.lock().unwrap_or_else(|e| e.into_inner());
            tidy(&bin, &HashSet::from([id.to_vec()]));
        }
    }

    /// Moves items to the bin. Done carries the item's path inside the bin.
    pub fn trash<S: AsRef<[u8]>>(&self, paths: &[S]) -> Vec<Outcome> {
        let items: Vec<_> = paths.iter().map(|p| self.parse(p.as_ref())).collect();
        self.bin_items(&items)
            .into_iter()
            .map(|r| match r {
                Ok(id) => Outcome::Done(self.kept_at(&self.bin, &id)),
                Err(e) => Outcome::Failed(e),
            })
            .collect()
    }

    /// Everything in the bin, with or without a readable record.
    pub fn list_trash(&self) -> Result<Vec<TrashItem>, i32> {
        let mut items: Vec<TrashItem> = Vec::new();
        for bin in self.open_bins()? {
            let listed: HashSet<Vec<u8>> = items.iter().map(|i| i.id.clone()).collect();
            for item in self.list_one(&bin)? {
                // An id in both bins names the first until that one is gone.
                if !listed.contains(&item.id) {
                    items.push(item);
                }
            }
        }
        Ok(items)
    }

    fn list_one(&self, bin: &Bin) -> Res<Vec<TrashItem>> {
        // Names first: an item trashed meanwhile has its record before it appears.
        let mut names = sys::list(&bin.files)?;
        names.sort();
        let records = read_records(&bin.records)?;
        let marks = read_marks(&bin.records)?;
        let mut items = Vec::new();
        for id in names {
            let st = match sys::stat_at(&bin.files, &id) {
                Ok(st) => st,
                Err(libc::ENOENT) => continue,
                Err(e) => return Err(e),
            };
            let deleted_as = recorded_id(&marks, &id);
            let record = records.found.get(deleted_as);
            items.push(TrashItem {
                original_path: record.map(|(path, _)| {
                    let mut full = self.root.clone();
                    full.push(b'/');
                    full.extend_from_slice(path);
                    full
                }),
                deleted_at: record.map(|(_, at)| *at),
                record_error: record.map_or_else(|| records.error(deleted_as), |_| None),
                incomplete: marks.iter().any(|m| m.is_of(&id)),
                kind: match sys::kind_of(&st) {
                    libc::S_IFREG => Kind::File,
                    libc::S_IFDIR => Kind::Folder,
                    libc::S_IFLNK => Kind::Symlink,
                    _ => Kind::Other,
                },
                stored_at: self.kept_at(&bin.at, &id),
                id,
            });
        }
        Ok(items)
    }

    /// Puts items back where they were, recreating missing folders.
    pub fn restore<S: AsRef<[u8]>>(&self, ids: &[S], on_conflict: Conflict) -> Vec<Outcome> {
        self.take_out(ids, None, on_conflict)
    }

    /// Puts items into the existing folder `dest_dir`, under the names they had. For items whose
    /// record is lost, damaged or unreadable; works for any item.
    pub fn restore_to<S: AsRef<[u8]>>(
        &self,
        ids: &[S],
        dest_dir: &[u8],
        on_conflict: Conflict,
    ) -> Vec<Outcome> {
        match self.parse_dir(dest_dir) {
            Ok(comps) => self.take_out(ids, Some(&comps), on_conflict),
            Err(e) => vec![Outcome::Failed(e); ids.len()],
        }
    }

    fn take_out<S: AsRef<[u8]>>(
        &self,
        ids: &[S],
        dest: Option<&Comps>,
        on_conflict: Conflict,
    ) -> Vec<Outcome> {
        let failed = |e| vec![Outcome::Failed(e); ids.len()];
        let bins = match self.open_bins() {
            Ok(bins) if bins.is_empty() => return failed(libc::ENOENT),
            Ok(bins) => bins,
            Err(e) => return failed(e),
        };
        let mut read = Vec::new();
        for bin in &bins {
            match read_records(&bin.records).and_then(|r| Ok((r, read_marks(&bin.records)?))) {
                Ok(found) => read.push(found),
                Err(e) => return failed(e),
            }
        }
        let mut restored = vec![HashSet::new(); bins.len()];
        let results = ids
            .iter()
            .map(|id| {
                let id = id.as_ref();
                let mut one = || -> Res<Outcome> {
                    valid_name(id)?;
                    let at = holding(&bins, id);
                    let (bin, (records, _)) = (&bins[at], &read[at]);
                    let _claim = Claim::take(&bin.files, id)?;
                    // Looked up again under the claim: a deletion may just have marked it.
                    let marks = read_marks(&bin.records)?;
                    let deleted_as = recorded_id(&marks, id);
                    let incomplete = marks.iter().any(|m| m.is_of(id));
                    let recorded = match records.found.get(deleted_as) {
                        Some((path, _)) => Some(
                            path.split(|&b| b == b'/')
                                .map(|c| valid_name(c).map(|()| c.to_vec()))
                                .collect::<Res<Comps>>()?,
                        ),
                        None => None,
                    };
                    let guard = self.guard()?;
                    let (comps, name, parent) = match (dest, recorded) {
                        (Some(dest), recorded) => {
                            let name = recorded
                                .and_then(|mut r| r.pop())
                                .unwrap_or_else(|| original_name(deleted_as).to_vec());
                            (dest.clone(), name, self.open(&guard, dest)?)
                        }
                        (None, Some(mut comps)) => {
                            let name = comps.pop().ok_or(libc::EINVAL)?;
                            let parent = self.open_creating(&guard, &comps)?;
                            (comps, name, parent)
                        }
                        (None, None) => {
                            return match records.error(deleted_as) {
                                Some(e) => Err(e),
                                None => Ok(Outcome::Skipped(SkipReason::NoRecord)),
                            }
                        }
                    };
                    let from = child(&bin.at, FILES);
                    let placed = self.place(
                        &guard,
                        &bin.files,
                        &from,
                        id,
                        &parent,
                        &comps,
                        &name,
                        on_conflict,
                        None,
                    )?;
                    let (path, stranded) = match placed {
                        Placed::At(name) => {
                            let mut path = comps;
                            path.push(name);
                            (self.full_path(&path), false)
                        }
                        Placed::Stranded(path) => (path, true),
                        Placed::Skip(reason) => return Ok(Outcome::Skipped(reason)),
                    };
                    restored[at].insert(deleted_as.to_vec());
                    restored[at].insert(id.to_vec());
                    Ok(if incomplete {
                        forget_marks(&bin.records, &marks, id);
                        Outcome::Partial { path, skipped: Vec::new() }
                    } else if stranded {
                        Outcome::Unconfirmed { path, skipped: Vec::new(), error: libc::ESTALE }
                    } else {
                        Outcome::Done(path)
                    })
                };
                one().unwrap_or_else(Outcome::Failed)
            })
            .collect();
        let _lock = BIN_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        for (bin, gone) in bins.iter().zip(&restored) {
            tidy(bin, gone);
        }
        results
    }

    /// Permanently removes items in the bin. The only function that destroys user data. Done
    /// carries the path the item had inside the bin. `Partial` (with nothing listed as skipped)
    /// means that some of a folder was removed and the rest could not be: the rest stays in the
    /// bin at that path, marked incomplete.
    pub fn delete_forever<S: AsRef<[u8]>>(&self, ids: &[S]) -> Vec<Outcome> {
        let bins = match self.open_bins() {
            Ok(bins) if bins.is_empty() => return vec![Outcome::Failed(libc::ENOENT); ids.len()],
            Ok(bins) => bins,
            Err(e) => return vec![Outcome::Failed(e); ids.len()],
        };
        let mut removed = vec![HashSet::new(); bins.len()];
        let results = ids
            .iter()
            .map(|id| {
                let id = id.as_ref();
                let at = holding(&bins, id);
                let bin = &bins[at];
                // A valid name has no '/' and isn't "..", so it is directly inside the bin.
                let one = valid_name(id).and_then(|()| {
                    let claim = Claim::take(&bin.files, id)?;
                    let marks = read_marks(&bin.records)?;
                    let deleted_as = recorded_id(&marks, id).to_vec();
                    let how = self.destroy(bin, id, &claim, &marks)?;
                    Ok((how, deleted_as))
                });
                match one {
                    Ok((Removed::All, deleted_as)) => {
                        removed[at].insert(id.to_vec());
                        removed[at].insert(deleted_as);
                        Outcome::Done(self.kept_at(&bin.at, id))
                    }
                    Ok((Removed::Part, _)) => {
                        Outcome::Partial { path: self.kept_at(&bin.at, id), skipped: Vec::new() }
                    }
                    Err(e) => Outcome::Failed(e),
                }
            })
            .collect();
        let _lock = BIN_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        for (bin, gone) in bins.iter().zip(&removed) {
            tidy(bin, gone);
        }
        results
    }

    /// Removes one item. A folder is first marked incomplete and gets a private name in the
    /// bin, so that nothing that knows its id can move it while it is being emptied. If that
    /// fails part way, what is left gets its id back and stays marked; after a crash it stays
    /// marked under the private name. Either way its record still says where it came from.
    fn destroy(&self, bin: &Bin, id: &[u8], claim: &Claim, marks: &[Mark]) -> Res<Removed> {
        let files = &bin.files;
        let st = sys::stat_at(files, id)?;
        if sys::kind_of(&st) != libc::S_IFDIR {
            sys::remove_at(files, id, false)?;
            return Ok(Removed::All);
        }
        let unique = crate::copy::unique();
        let deleted_as = recorded_id(marks, id);
        let was_incomplete = marks.iter().any(|m| m.is_of(id));
        let mut private = format!("deleting-{unique}~").into_bytes();
        private.extend_from_slice(tail(original_name(deleted_as), 255 - private.len()));
        claim.also(&private);
        let mark = write_mark(&bin.records, &unique, deleted_as, &private)?;
        let to = child(&bin.at, FILES);
        let mut removed_some = false;
        let result = sys::rename_noreplace(files, id, files, &private, &self.log(&to)).and_then(|()| {
            let result =
                self.empty_and_remove(files, &private, sys::id_of(&st), &mut removed_some);
            if result.is_err() {
                let _ = sys::rename_noreplace(files, &private, files, id, &self.log(&to));
            }
            result
        });
        match result {
            Ok(()) => {
                let _ = sys::remove_at(&bin.records, &mark, false);
                forget_marks(&bin.records, marks, id);
                Ok(Removed::All)
            }
            Err(_) if removed_some => Ok(Removed::Part),
            Err(e) => {
                // Nothing was removed by this call.
                let _ = sys::remove_at(&bin.records, &mark, false);
                if was_incomplete {
                    Ok(Removed::Part)
                } else {
                    Err(e)
                }
            }
        }
    }

    /// Removes the folder `name`, which must be `item`, without recursion and with a fixed number
    /// of open descriptors: the way back up is "..". Before anything is removed, the folder
    /// holding it must still be inside the item, and the item still in the bin. Only an app that
    /// moves a folder out between that check and the removal right after it can lose one entry.
    fn empty_and_remove(
        &self,
        files: &OwnedFd,
        name: &[u8],
        item: Id,
        removed_some: &mut bool,
    ) -> Res<()> {
        struct Level {
            id: Id,
            name: Vec<u8>,
            left: Vec<Vec<u8>>,
        }
        let enter = |parent: &OwnedFd, name: &[u8]| -> Res<(OwnedFd, Level)> {
            let fd = sys::open_dir_at(parent, name)?;
            let id = sys::id_of(&sys::fstat(&fd)?);
            if id.0 != self.root_dev {
                return Err(libc::EXDEV);
            }
            let left = sys::list(&fd)?;
            Ok((fd, Level { id, name: name.to_vec(), left }))
        };
        let in_bin = || -> Res<()> {
            if sys::stat_at(files, name).is_ok_and(|s| sys::id_of(&s) == item) {
                Ok(())
            } else {
                Err(libc::EAGAIN)
            }
        };
        let (mut fd, top) = enter(files, name)?;
        if top.id != item {
            return Err(libc::EAGAIN);
        }
        let mut stack = vec![top];
        loop {
            let depth = stack.len() - 1;
            let level = stack.last_mut().ok_or(libc::EIO)?;
            if let Some(entry) = level.left.pop() {
                #[cfg(test)]
                crate::faults::chunk(&entry);
                in_bin()?;
                if ancestor(&fd, depth)? != item {
                    return Err(libc::EAGAIN);
                }
                if sys::kind_of(&sys::stat_at(&fd, &entry)?) == libc::S_IFDIR {
                    let (child, inside) = enter(&fd, &entry)?;
                    fd = child;
                    stack.push(inside);
                } else {
                    sys::remove_at(&fd, &entry, false)?;
                    *removed_some = true;
                }
                continue;
            }
            let emptied = stack.pop().ok_or(libc::EIO)?;
            in_bin()?;
            let Some(above) = stack.last() else {
                return sys::remove_at(files, name, true);
            };
            let parent = sys::open_dir_at(&fd, b"..")?;
            if sys::id_of(&sys::fstat(&parent)?) != above.id
                || ancestor(&parent, depth - 1)? != item
                || sys::id_of(&sys::stat_at(&parent, &emptied.name)?) != emptied.id
            {
                return Err(libc::EAGAIN);
            }
            fd = parent;
            sys::remove_at(&fd, &emptied.name, true)?;
            *removed_some = true;
        }
    }
}

/// The identity of the folder `up` levels above `dir`.
fn ancestor(dir: &OwnedFd, mut up: usize) -> Res<Id> {
    // Short enough for any path limit.
    const STEP: usize = 256;
    let mut held = None;
    while up > STEP {
        held = Some(sys::open_dir_at(held.as_ref().unwrap_or(dir), "../".repeat(STEP).as_bytes())?);
        up -= STEP;
    }
    let dir = held.as_ref().unwrap_or(dir);
    let st = if up == 0 {
        sys::fstat(dir)?
    } else {
        sys::stat_at(dir, "../".repeat(up).as_bytes())?
    };
    Ok(sys::id_of(&st))
}

/// Which of `bins` has the item `id`; the first if none does, which then says so.
fn holding(bins: &[Bin], id: &[u8]) -> usize {
    bins.iter().position(|bin| sys::stat_at(&bin.files, id).is_ok()).unwrap_or(0)
}

/// Removes records that mention one of `gone` and have no item left in the bin.
fn tidy(bin: &Bin, gone: &HashSet<Vec<u8>>) {
    if gone.is_empty() {
        return;
    }
    let Ok(names) = sys::list(&bin.records) else { return };
    // If it is unknown which items are under another name, every record stays.
    let Ok(marks) = read_marks(&bin.records) else { return };
    for name in names {
        if !name.ends_with(b".rec") {
            continue;
        }
        let Ok(Some((_, entries))) = read_record(&bin.records, &name) else { continue };
        // An item being deleted has another name for a while and may get this one back.
        let claimed = |id: &[u8]| {
            !gone.contains(id)
                && claims().iter().any(|c| c.name == id)
        };
        let unused = entries.iter().any(|e| gone.contains(&e.id))
            && entries.iter().all(|e| {
                let gone = |name: &[u8]| {
                    matches!(sys::stat_at(&bin.files, name), Err(libc::ENOENT))
                };
                !claimed(&e.id)
                    && gone(&e.id)
                    && marks.iter().filter(|m| m.id == e.id).all(|m| gone(&m.private))
            });
        if unused {
            let _ = sys::remove_at(&bin.records, &name, false);
        }
    }
    // Marks left by a killed process for items that are no longer there.
    for mark in marks {
        let gone = |name: &[u8]| matches!(sys::stat_at(&bin.files, name), Err(libc::ENOENT));
        let in_use = claims().iter().any(|c| c.name == mark.id || c.name == mark.private);
        if !in_use && gone(&mark.id) && gone(&mark.private) {
            let _ = sys::remove_at(&bin.records, &mark.file, false);
        }
    }
}
