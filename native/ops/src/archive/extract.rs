//! Taking things out of an archive. Everything goes into a new folder under a temporary name,
//! which gets its real name only when it is complete. The archive is only read.

use super::crypto::{self, Aes, Classic};
use super::packed::{self, Sink};
use super::read::{self, Archive, Entry, Lock, DEFLATED, LOCAL, STORED};
use super::{damaged, Opened, Why, E_DAMAGED, E_PASSWORD, E_UNSAFE, E_UNSUPPORTED, E_WRONG_PASSWORD};
use crate::sys::{self, Res};
use crate::{Conflict, Ops, Outcome, Placed, Progress, SkipReason};
use super::Crc;
use flate2::{Decompress, FlushDecompress, Status};
use std::os::fd::OwnedFd;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicBool, Ordering::SeqCst};

/// What is always left free, so that nothing extracted can fill the phone.
const RESERVE: u64 = 64 << 20;
const BUFFER: usize = 256 * 1024;
/// How much is written between looks at the free space, which others use too.
const CHECK_EVERY: u64 = 16 << 20;
const BLOCK: u64 = 4096;
/// What a cancelled extraction returns; no errno.
const CANCELLED: i32 = -1;

/// Why one entry didn't come out, or why nothing more can.
enum Stop {
    /// This entry only.
    Entry(Why),
    All(i32),
}

impl From<i32> for Stop {
    fn from(errno: i32) -> Stop {
        Stop::All(errno)
    }
}

/// An entry's data as it was before compressing and locking.
enum Unlock {
    None,
    Classic(Classic),
    Aes(Box<Aes>),
}

/// Where the data of `entry` starts, its stored length without what locking adds, and the key.
/// Checks the password as far as the format can before the data is read.
fn unlock(archive: &Archive, entry: &Entry, password: Option<&[u8]>) -> Result<(u64, u64, Unlock), Stop> {
    // Every length is checked against the file, so a failed read is the storage's: a drive gone.
    let bad = Stop::All;
    let header = read::read_at(&archive.file, entry.offset, 30).map_err(bad)?;
    if header[..4] != LOCAL.to_le_bytes() {
        return Err(Stop::Entry(Why::Damaged));
    }
    let skip = |at: usize| u64::from(u16::from_le_bytes([header[at], header[at + 1]]));
    let start = entry.offset + 30 + skip(26) + skip(28);
    let end = start.checked_add(entry.stored);
    if end.is_none_or(|end| end > archive.data_end) {
        return Err(Stop::Entry(Why::Damaged));
    }
    if !matches!(entry.method, STORED | DEFLATED) {
        return Err(Stop::Entry(Why::Unsupported));
    }
    let extra = match entry.lock {
        Lock::None => return Ok((start, entry.stored, Unlock::None)),
        Lock::Other => return Err(Stop::Entry(Why::Unsupported)),
        Lock::Classic(_) => crypto::CLASSIC_HEADER,
        Lock::Aes { strength, .. } => crypto::salt_len(strength) + crypto::AES_VERIFY + crypto::AES_TAG,
    } as u64;
    let password = password.ok_or(Stop::All(E_PASSWORD))?;
    let length = entry.stored.checked_sub(extra).ok_or(Stop::Entry(Why::Damaged))?;
    match entry.lock {
        Lock::Classic(check) => {
            let mut head = read::read_at(&archive.file, start, crypto::CLASSIC_HEADER).map_err(bad)?;
            let mut keys = Classic::new(password);
            keys.decrypt(&mut head);
            if head.last() != Some(&check) {
                return Err(Stop::All(E_WRONG_PASSWORD));
            }
            Ok((start + extra, length, Unlock::Classic(keys)))
        }
        Lock::Aes { strength, .. } => {
            let salt = crypto::salt_len(strength);
            let head = read::read_at(&archive.file, start, salt + crypto::AES_VERIFY).map_err(bad)?;
            let (keys, verify) = Aes::new(password, &head[..salt], strength)
                .ok_or(Stop::Entry(Why::Damaged))?;
            if head[salt..] != verify {
                return Err(Stop::All(E_WRONG_PASSWORD));
            }
            Ok((start + head.len() as u64, length, Unlock::Aes(Box::new(keys))))
        }
        Lock::None | Lock::Other => Err(Stop::Entry(Why::Unsupported)),
    }
}

/// Checks the password against the first locked file among `entries`, before anything is made.
fn check_password(
    archive: &Archive, entries: impl Iterator<Item = usize>, password: Option<&[u8]>,
) -> Res<()> {
    for i in entries {
        let entry = &archive.entries[i];
        if entry.lock == Lock::None || entry.lock == Lock::Other {
            continue;
        }
        return match unlock(archive, entry, password) {
            Err(Stop::All(e)) => Err(e),
            _ => Ok(()),
        };
    }
    Ok(())
}

/// Writes the contents of `entry` to `out`, never more than the size it declares, and checks its
/// length and checksum. `wrote` is called after each chunk and may stop the work.
fn write_entry(
    archive: &Archive, entry: &Entry, password: Option<&[u8]>, out: &OwnedFd,
    wrote: &mut dyn FnMut(u64) -> Res<()>,
) -> Result<(), Stop> {
    let broken = Stop::Entry(Why::Damaged);
    let (mut at, mut left, mut key) = unlock(archive, entry, password)?;
    let tag_at = at + left;
    let mut input = vec![0; left.clamp(1, BUFFER as u64) as usize];
    let mut output = vec![0; BUFFER];
    let mut inflate = (entry.method == DEFLATED).then(|| Decompress::new(false));
    let mut crc = Crc::new();
    let mut size = 0u64;
    let mut ended = false;
    while left > 0 && !ended {
        let n = input.len().min(left.min(BUFFER as u64) as usize);
        let chunk = &mut input[..n];
        std::os::unix::fs::FileExt::read_exact_at(&archive.file, chunk, at)
            .map_err(|e| Stop::All(e.raw_os_error().unwrap_or(libc::EIO)))?;
        at += n as u64;
        left -= n as u64;
        match &mut key {
            Unlock::None => {}
            Unlock::Classic(keys) => keys.decrypt(chunk),
            Unlock::Aes(keys) => keys.decrypt(chunk),
        }
        let mut emit = |data: &[u8]| -> Result<(), Stop> {
            size += data.len() as u64;
            // More than it said: a bomb, or damage.
            if size > entry.size {
                return Err(Stop::Entry(Why::Damaged));
            }
            crc.update(data);
            sys::write_all(out, data)?;
            wrote(data.len() as u64)?;
            Ok(())
        };
        match &mut inflate {
            None => emit(chunk)?,
            Some(stream) => {
                let mut from = 0;
                loop {
                    let (in_before, out_before) = (stream.total_in(), stream.total_out());
                    let status = stream
                        .decompress(&chunk[from..], &mut output, FlushDecompress::None)
                        .map_err(|_| Stop::Entry(Why::Damaged))?;
                    from += (stream.total_in() - in_before) as usize;
                    let made = (stream.total_out() - out_before) as usize;
                    emit(&output[..made])?;
                    if status == Status::StreamEnd {
                        ended = true;
                        break;
                    }
                    if from == chunk.len() && made < output.len() {
                        break;
                    }
                    if made == 0 && stream.total_in() == in_before {
                        return Err(broken);
                    }
                }
            }
        }
    }
    let mut checked = true;
    if let Unlock::Aes(keys) = key {
        // The tag covers all of the stored data, also what the stream didn't need.
        if left > 0 {
            return Err(broken);
        }
        let tag = read::read_at(&archive.file, tag_at, crypto::AES_TAG).map_err(Stop::All)?;
        if !keys.matches(&tag) {
            return Err(broken);
        }
        checked = !matches!(entry.lock, Lock::Aes { no_crc: true, .. });
    }
    if inflate.is_some() && !ended || size != entry.size || checked && crc.sum() != entry.crc {
        return Err(broken);
    }
    Ok(())
}

/// The room that `sizes` need, rounded up to blocks.
fn needed(sizes: impl Iterator<Item = u64>) -> u64 {
    sizes.fold(0u64, |sum, size| sum.saturating_add(size.div_ceil(BLOCK).saturating_mul(BLOCK).max(BLOCK)))
}

fn room(dir: &OwnedFd, need: u64) -> Res<()> {
    if sys::free_space(dir)? < need.saturating_add(RESERVE) {
        return Err(libc::ENOSPC);
    }
    Ok(())
}

/// A node to take out: which one, and the position in the list of the folder it goes in
/// (None for the new folder itself).
struct Wanted {
    node: usize,
    into: Option<usize>,
}

/// The chosen nodes and everything under them, folders before what is in them.
fn wanted(archive: &Opened, chosen: &[usize]) -> Vec<Wanted> {
    let mut all: Vec<Wanted> = chosen.iter().map(|&node| Wanted { node, into: None }).collect();
    let mut at = 0;
    while at < all.len() {
        let node = &archive.tree().nodes[all[at].node];
        all.extend(node.children.iter().map(|&child| Wanted { node: child, into: Some(at) }));
        at += 1;
    }
    all
}

/// Creates `name` in `dir`, taking the next free number if the storage says it is taken, which
/// also covers names that differ only in letter case.
fn create(dir: &OwnedFd, name: &[u8], folder: bool) -> Res<(Vec<u8>, Option<OwnedFd>)> {
    let mut next = name.to_vec();
    for n in 1..10_000 {
        let made = if folder {
            sys::mkdir_at(dir, &next).map(|()| None)
        } else {
            let flags = libc::O_WRONLY | libc::O_CREAT | libc::O_EXCL;
            sys::open_at(dir, &next, flags, 0o666).map(Some)
        };
        match made {
            Ok(fd) => return Ok((next, fd)),
            Err(libc::EEXIST) => next = crate::numbered(name, n, folder),
            Err(e) => return Err(e),
        }
    }
    Err(libc::EEXIST)
}

/// A name the storage itself won't take, as FAT won't a colon.
fn refused_name(errno: i32) -> bool {
    matches!(errno, libc::EINVAL | libc::ENAMETOOLONG | libc::EILSEQ)
}

/// Removes our own temporary folder and what we put in it. Never follows a link.
fn remove_tree(dir: &OwnedFd, name: &[u8], depth: usize) -> Res<()> {
    let is_dir = sys::kind_of(&sys::stat_at(dir, name)?) == libc::S_IFDIR;
    if is_dir && depth < 256 {
        let fd = sys::open_dir_at(dir, name)?;
        for child in sys::list(&fd)? {
            let _ = remove_tree(&fd, &child, depth + 1);
        }
    }
    sys::remove_at(dir, name, is_dir)
}

struct Run<'a> {
    /// The volume written to.
    dest: &'a Ops,
    password: Option<&'a [u8]>,
    cancel: &'a AtomicBool,
    progress: &'a mut dyn FnMut(Progress),
    at: Progress,
    since_check: u64,
    skipped: Vec<(Vec<u8>, SkipReason)>,
}

impl Run<'_> {
    fn skip(&mut self, name: &[u8], why: Why) {
        self.skipped.push((name.to_vec(), why.reason()));
    }

    /// A new file for the entry called `entry` in `dir`, or None if the storage won't have the
    /// name, which is then skipped.
    fn start(&mut self, dir: &OwnedFd, name: &[u8], entry: &[u8]) -> Res<Option<(Vec<u8>, OwnedFd)>> {
        match self.dest.fitting(name).and_then(|()| create(dir, name, false)) {
            Ok((name, Some(fd))) => Ok(Some((name, fd))),
            Ok(_) => Err(libc::EIO),
            Err(e) if refused_name(e) => {
                self.skip(entry, Why::Unsafe);
                Ok(None)
            }
            Err(e) => Err(e),
        }
    }

    /// Counts `n` bytes written, and stops the work if asked to or if the room is running out.
    fn wrote(&mut self, dir: &OwnedFd, n: u64) -> Res<()> {
        self.at.bytes_done += n;
        self.since_check += n;
        (self.progress)(self.at);
        if self.cancel.load(SeqCst) {
            return Err(CANCELLED);
        }
        if self.since_check >= CHECK_EVERY {
            self.since_check = 0;
            room(dir, 0)?;
        }
        Ok(())
    }

    /// Gives a file that has arrived whole its time, and makes sure of it.
    fn finish(&mut self, fd: OwnedFd, mtime: i64) -> Res<()> {
        if mtime > 0 {
            // Storage that refuses a time still has the file.
            let _ = sys::set_mtime(&fd, (mtime, 0));
        }
        sys::fsync(&fd)?;
        sys::close(fd)
    }

    /// One file of a ZIP into `dir`. Removes what it made unless all of it arrived.
    fn file(&mut self, dir: &OwnedFd, name: &[u8], archive: &Archive, entry: &Entry) -> Res<()> {
        let Some((name, fd)) = self.start(dir, name, &entry.name)? else { return Ok(()) };
        let password = self.password;
        let mut wrote = |n: u64| -> Res<()> {
            #[cfg(test)]
            crate::faults::chunk(&name);
            self.wrote(dir, n)
        };
        let done = write_entry(archive, entry, password, &fd, &mut wrote)
            .and_then(|()| Ok(self.finish(fd, entry.mtime)?));
        match done {
            Ok(()) => Ok(()),
            Err(stop) => {
                sys::remove_at(dir, &name, false)?;
                match stop {
                    Stop::Entry(why) => {
                        self.skip(&entry.name, why);
                        Ok(())
                    }
                    Stop::All(e) => Err(e),
                }
            }
        }
    }

    /// Everything wanted, into `top`.
    fn tree(&mut self, top: &OwnedFd, archive: &Opened, all: &[Wanted]) -> Res<Vec<Place>> {
        // Where the files of a RAR or 7z go: they are written later, as they are decoded.
        let mut places = Vec::new();
        // Each folder's path below `top`, by its names as made; None where it could not be.
        let mut paths: Vec<Option<Vec<Vec<u8>>>> = Vec::with_capacity(all.len());
        let mut open: Option<(Vec<Vec<u8>>, OwnedFd)> = None;
        for item in all {
            if self.cancel.load(SeqCst) {
                return Err(CANCELLED);
            }
            let node = &archive.tree().nodes[item.node];
            let into = match item.into {
                None => Some(Vec::new()),
                Some(i) => paths[i].clone(),
            };
            let Some(into) = into else {
                paths.push(None);
                continue;
            };
            if open.as_ref().is_none_or(|(path, _)| *path != into) {
                open = Some((into.clone(), open_below(top, &into)?));
            }
            let Some((_, dir)) = &open else { return Err(libc::EIO) };
            let mut path = None;
            if node.folder {
                match self.dest.fitting(&node.name).and_then(|()| create(dir, &node.name, true)) {
                    Ok((name, _)) => path = Some(into.into_iter().chain([name]).collect()),
                    Err(e) if refused_name(e) => self.skip(&node.name, Why::Unsafe),
                    Err(e) => return Err(e),
                }
            } else if let Some(i) = node.entry {
                match archive {
                    Opened::Zip(zip) => {
                        self.file(dir, &node.name, zip, &zip.entries[i])?;
                        self.at.files_done += 1;
                        (self.progress)(self.at);
                    }
                    Opened::Packed(_) => {
                        places.push(Place { entry: i, folder: into, name: node.name.clone() });
                    }
                }
            }
            paths.push(path);
        }
        Ok(places)
    }

    /// The files of a RAR or 7z, into the folders made for them. What has arrived whole stays if
    /// the archive turns out damaged further on; the rest is counted as skipped.
    fn stream(&mut self, top: &OwnedFd, archive: &mut packed::Archive, places: Vec<Place>) -> Res<()> {
        let count = archive.index.entries.len();
        let mut at_entry: Vec<Option<Place>> = (0..count).map(|_| None).collect();
        let mut want = vec![false; count];
        for place in places {
            let i = place.entry;
            want[i] = true;
            at_entry[i] = Some(place);
        }
        let decode = archive.decoded(&want);
        let entries = &archive.index.entries;
        self.at.bytes_total = (0..count)
            .filter(|&i| decode[i])
            .fold(0u64, |sum, i| sum.saturating_add(entries[i].size));
        let password = self.password;
        let mut into = Into {
            top,
            facts: entries.iter().map(|e| (e.size, e.mtime, e.name.clone())).collect(),
            places: at_entry,
            open: None,
            seen: 0,
            limit: 0,
            run: self,
        };
        let ran = archive.unpack(&want, password, &mut into);
        // Whatever was not finished is not left half written.
        if let Some(open) = into.open.take() {
            sys::remove_at(&open.dir, &open.name, false)?;
        }
        let left: Vec<usize> = into.places.iter().flatten().map(|p| p.entry).collect();
        let why = match ran {
            Ok(()) => Why::Damaged,
            Err(E_DAMAGED) if self.at.files_done > 0 => Why::Damaged,
            Err(E_UNSUPPORTED) if self.at.files_done > 0 => Why::Unsupported,
            Err(e) => return Err(e),
        };
        for i in left {
            self.skip(&archive.index.entries[i].name, why);
        }
        Ok(())
    }
}

/// A file still to come out of a RAR or 7z.
struct Place {
    entry: usize,
    /// Below the new folder.
    folder: Vec<Vec<u8>>,
    name: Vec<u8>,
}

fn open_below(top: &OwnedFd, folder: &[Vec<u8>]) -> Res<OwnedFd> {
    let mut fd = sys::open_dir_at(top, b".")?;
    for part in folder {
        fd = sys::open_dir_at(&fd, part)?;
    }
    Ok(fd)
}

struct Writing {
    entry: usize,
    dir: OwnedFd,
    name: Vec<u8>,
    fd: OwnedFd,
}

/// Where the files of a RAR or 7z land.
struct Into<'r, 'a> {
    run: &'r mut Run<'a>,
    top: &'r OwnedFd,
    /// Each entry's size, time and name.
    facts: Vec<(u64, i64, Vec<u8>)>,
    places: Vec<Option<Place>>,
    /// None while what is decoded is only needed for what follows.
    open: Option<Writing>,
    seen: u64,
    limit: u64,
}

impl Sink for Into<'_, '_> {
    fn begin(&mut self, entry: usize) -> Res<()> {
        if self.run.cancel.load(SeqCst) {
            return Err(CANCELLED);
        }
        (self.seen, self.limit) = (0, self.facts[entry].0);
        let Some(place) = &self.places[entry] else { return Ok(()) };
        let dir = open_below(self.top, &place.folder)?;
        match self.run.start(&dir, &place.name, &self.facts[entry].2)? {
            Some((name, fd)) => self.open = Some(Writing { entry, dir, name, fd }),
            // Skipped, and said so.
            None => self.places[entry] = None,
        }
        Ok(())
    }

    fn data(&mut self, data: &[u8]) -> Res<()> {
        self.seen += data.len() as u64;
        // More than it said: a bomb, or damage.
        if self.seen > self.limit {
            return Err(E_DAMAGED);
        }
        if let Some(open) = &self.open {
            sys::write_all(&open.fd, data)?;
            #[cfg(test)]
            crate::faults::chunk(&open.name);
            return self.run.wrote(&open.dir, data.len() as u64);
        }
        self.run.wrote(self.top, data.len() as u64)
    }

    fn end(&mut self, result: Result<(), Why>) -> Res<()> {
        let Some(open) = self.open.take() else { return Ok(()) };
        let i = open.entry;
        self.places[i] = None;
        let result = result.and(if self.seen == self.limit { Ok(()) } else { Err(Why::Damaged) });
        match result {
            Ok(()) => {
                if let Err(e) = self.run.finish(open.fd, self.facts[i].1) {
                    sys::remove_at(&open.dir, &open.name, false)?;
                    return Err(e);
                }
                self.run.at.files_done += 1;
                (self.run.progress)(self.run.at);
            }
            Err(why) => {
                sys::remove_at(&open.dir, &open.name, false)?;
                self.run.skip(&self.facts[i].2, why);
            }
        }
        Ok(())
    }
}

/// The new folder's name: the archive's without ".zip", ".7z" or ".rar", or ".part1.rar".
fn folder_name(path: &[u8]) -> Vec<u8> {
    let name = path.rsplit(|&b| b == b'/').next().unwrap_or(path);
    let ending = [&b".zip"[..], b".rar", b".7z"].into_iter().find(|end| packed::ends_with(name, end));
    let mut stem = ending.map_or(name, |end| &name[..name.len() - end.len()]);
    if ending == Some(b".rar") {
        let digits = stem.iter().rev().take_while(|b| b.is_ascii_digit()).count();
        let before = &stem[..stem.len() - digits];
        if digits > 0 && before.len() > 5 && packed::ends_with(before, b".part") {
            stem = &before[..before.len() - 5];
        }
    }
    match stem {
        b"" | b"." | b".." => b"Extracted".to_vec(),
        _ => stem.to_vec(),
    }
}

impl Ops {
    /// Extracts `chosen` (paths inside the archive as listed; empty for everything) into a new
    /// folder in `dest_dir`, named after the archive. Nothing that exists is touched.
    pub fn extract(
        &self,
        zip: &[u8],
        chosen: &[Vec<u8>],
        dest_dir: &[u8],
        password: Option<&[u8]>,
        progress: impl FnMut(Progress),
        cancel: &AtomicBool,
    ) -> Outcome {
        self.extract_from(self, zip, chosen, dest_dir, password, progress, cancel)
    }

    /// [`Ops::extract`] of an archive on the volume `from`, which may be another than this one.
    #[allow(clippy::too_many_arguments)]
    pub fn extract_from(
        &self,
        from: &Ops,
        zip: &[u8],
        chosen: &[Vec<u8>],
        dest_dir: &[u8],
        password: Option<&[u8]>,
        mut progress: impl FnMut(Progress),
        cancel: &AtomicBool,
    ) -> Outcome {
        match self.try_extract(from, zip, chosen, dest_dir, password, &mut progress, cancel) {
            Ok(outcome) => outcome,
            Err(CANCELLED) => Outcome::Skipped(SkipReason::Cancelled),
            Err(e) => Outcome::Failed(e),
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn try_extract(
        &self,
        from: &Ops,
        zip: &[u8],
        chosen: &[Vec<u8>],
        dest_dir: &[u8],
        password: Option<&[u8]>,
        progress: &mut dyn FnMut(Progress),
        cancel: &AtomicBool,
    ) -> Res<Outcome> {
        let comps = self.parse_dir(dest_dir)?;
        let guard = self.guard()?;
        let dest = self.open(&guard, &comps)?;
        let source = from.parse(zip)?;
        let (parent, st) = from.item(&from.guard()?, &source)?;
        if sys::kind_of(&st) != libc::S_IFREG {
            return Err(E_DAMAGED);
        }
        let name = source.last().ok_or(libc::EPERM)?;
        let fd = sys::open_at(&parent.fd, name, libc::O_RDONLY | libc::O_NONBLOCK, 0)?;
        let mut archive = Opened::read(fd.into(), zip, password)?;

        let mut gone = Vec::new();
        let roots: Vec<usize> = if chosen.is_empty() {
            archive.tree().nodes[0].children.clone()
        } else {
            chosen
                .iter()
                .filter_map(|path| {
                    let found = archive.tree().find(path).filter(|&n| n != 0);
                    if found.is_none() {
                        gone.push((path.clone(), Why::Damaged.reason()));
                    }
                    found
                })
                .collect()
        };
        let all = wanted(&archive, &roots);
        let files: Vec<usize> = all
            .iter()
            .filter_map(|w| {
                let node = &archive.tree().nodes[w.node];
                node.entry.filter(|_| !node.folder)
            })
            .collect();
        // Said before anything is written.
        if files.iter().any(|&i| archive.size(i) > self.max_file) {
            return Err(libc::EFBIG);
        }
        let total = files.iter().fold(0u64, |sum, &i| sum.saturating_add(archive.size(i)));
        let folders = all.iter().filter(|w| archive.tree().nodes[w.node].folder).count() as u64;
        room(&dest.fd, needed(files.iter().map(|&i| archive.size(i))).saturating_add(folders * BLOCK))?;
        match &archive {
            Opened::Zip(zip) => check_password(zip, files.iter().copied(), password)?,
            Opened::Packed(_) => {
                if password.is_none() && files.iter().any(|&i| archive.locked(i)) {
                    return Err(E_PASSWORD);
                }
            }
        }

        // What was left out of the tree belongs to the whole archive, or to a chosen folder.
        let under = |name: &[u8]| {
            chosen.is_empty()
                || chosen.iter().any(|c| name.strip_prefix(c.as_slice()).is_some_and(|r| r.starts_with(b"/")))
        };
        let skipped = archive
            .rejected()
            .iter()
            .filter(|(i, _)| under(archive.name(*i)))
            .map(|(i, why)| (archive.name(*i).to_vec(), why.reason()))
            .chain(gone)
            .collect();

        let temp = [crate::copy::TEMP_PREFIX, crate::copy::unique().as_bytes()].concat();
        let _active = crate::copy::Active::new(temp.clone());
        sys::mkdir_at(&dest.fd, &temp)?;
        let at = Progress {
            bytes_done: 0,
            bytes_total: total,
            files_done: 0,
            files_total: files.len() as u64,
        };
        let mut run = Run { dest: self, password, cancel, progress, at, since_check: 0, skipped };
        let ran = sys::open_dir_at(&dest.fd, &temp).and_then(|top| {
            // A reader's own bug must not leave the unfinished folder behind.
            catch_unwind(AssertUnwindSafe(|| {
                let places = run.tree(&top, &archive, &all)?;
                match &mut archive {
                    Opened::Zip(_) => Ok(()),
                    Opened::Packed(packed) => run.stream(&top, packed, places),
                }
            }))
            .unwrap_or(Err(E_DAMAGED))
        });
        let discard = || {
            let _ = remove_tree(&dest.fd, &temp, 0);
        };
        if let Err(e) = ran {
            discard();
            return Err(e);
        }
        // Nothing came out: an empty folder would only look like success.
        let came = sys::open_dir_at(&dest.fd, &temp).and_then(|d| sys::list(&d))?;
        if came.is_empty() && !run.skipped.is_empty() {
            discard();
            return Err(match run.skipped[0].1 {
                SkipReason::Damaged => E_DAMAGED,
                SkipReason::Unsupported => E_UNSUPPORTED,
                _ => E_UNSAFE,
            });
        }
        let mut name = folder_name(zip);
        // The archive's own name may be one this storage can't keep.
        if self.fitting(&name).is_err() {
            for byte in &mut name {
                if self.fitting(&[*byte, b'_']).is_err() {
                    *byte = b'_';
                }
            }
            while matches!(name.last(), Some(b'.' | b' ')) {
                name.pop();
            }
            if name.is_empty() {
                name = b"Extracted".to_vec();
            }
        }
        let placed = self.place(
            &guard, &dest.fd, &comps, &temp, &dest, &comps, &name, Conflict::KeepBoth, None,
        );
        let skipped = run.skipped;
        let (path, moved) = match placed {
            Ok(Placed::At(name)) => {
                let full: Vec<Vec<u8>> = comps.iter().cloned().chain([name]).collect();
                (self.full_path(&full), false)
            }
            Ok(Placed::Stranded(path)) => (path, true),
            Ok(Placed::Skip(reason)) => {
                discard();
                return Ok(Outcome::Skipped(reason));
            }
            Err(e) => {
                discard();
                return Err(e);
            }
        };
        let synced = sys::fsync(&dest.fd);
        Ok(match (moved, synced) {
            (true, _) => Outcome::Unconfirmed { path, skipped, error: libc::ESTALE },
            (false, Err(error)) => Outcome::Unconfirmed { path, skipped, error },
            (false, Ok(())) if skipped.is_empty() => Outcome::Done(path),
            (false, Ok(())) => Outcome::Partial { path, skipped },
        })
    }
}

/// One file of an archive, as `inner` lists it, written to `out` for looking at: under a
/// temporary name first. For the app's own cache, not for a user's folders.
pub fn extract_to_file(
    zip: &[u8],
    inner: &[u8],
    out: &[u8],
    password: Option<&[u8]>,
    mut progress: impl FnMut(Progress),
    cancel: &AtomicBool,
) -> Result<(), i32> {
    let mut archive = Opened::open(zip, password)?;
    let node = archive.tree().find(inner).map(|n| &archive.tree().nodes[n]);
    let entry = node.and_then(|n| n.entry.filter(|_| !n.folder)).ok_or(E_DAMAGED)?;
    let slash = out.iter().rposition(|&b| b == b'/').ok_or(libc::EINVAL)?;
    let dir = sys::open_root(&out[..slash])?;
    let name = &out[slash + 1..];
    crate::valid_name(name)?;
    let (size, mtime) = (archive.size(entry), archive.mtime(entry));
    room(&dir, needed([size].into_iter()))?;
    let temp = [crate::copy::TEMP_PREFIX, crate::copy::unique().as_bytes()].concat();
    let fd = sys::open_at(&dir, &temp, libc::O_WRONLY | libc::O_CREAT | libc::O_EXCL, 0o600)?;
    let mut at = Progress { bytes_done: 0, bytes_total: size, files_done: 0, files_total: 1 };
    let mut wrote = |n| {
        at.bytes_done += n;
        progress(at);
        if cancel.load(SeqCst) { Err(libc::ECANCELED) } else { Ok(()) }
    };
    let written = match &mut archive {
        Opened::Zip(zip) => write_entry(zip, &zip.entries[entry], password, &fd, &mut wrote),
        Opened::Packed(packed) => catch_unwind(AssertUnwindSafe(|| {
            let mut want = vec![false; packed.index.entries.len()];
            want[entry] = true;
            // With the files before it in a solid archive, which are decoded and dropped.
            let decode = packed.decoded(&want);
            let total = (0..want.len()).filter(|&i| decode[i]);
            at.bytes_total = total.fold(0, |sum, i| sum + packed.index.entries[i].size);
            let mut wrote = |n| {
                at.bytes_done += n;
                progress(at);
                if cancel.load(SeqCst) { Err(libc::ECANCELED) } else { Ok(()) }
            };
            let mut one = One { entry, size, fd: &fd, wrote: &mut wrote, here: false, seen: 0, whole: false };
            let ran = packed.unpack(&want, password, &mut one);
            match ran {
                _ if one.whole => Ok(()),
                Err(e) => Err(Stop::All(e)),
                Ok(()) => Err(Stop::Entry(Why::Damaged)),
            }
        }))
        .unwrap_or(Err(Stop::Entry(Why::Damaged))),
    };
    let done = written.and_then(|()| {
        if mtime > 0 {
            let _ = sys::set_mtime(&fd, (mtime, 0));
        }
        sys::close(fd)?;
        sys::rename_over(&dir, &temp, &dir, name)?;
        Ok(())
    });
    done.map_err(|stop| {
        let _ = sys::remove_at(&dir, &temp, false);
        match stop {
            Stop::Entry(Why::Unsupported) => E_UNSUPPORTED,
            Stop::Entry(_) => damaged(),
            Stop::All(e) => e,
        }
    })
}

/// Takes one file of a RAR or 7z, and lets the rest go by.
struct One<'a> {
    entry: usize,
    size: u64,
    fd: &'a OwnedFd,
    wrote: &'a mut dyn FnMut(u64) -> Res<()>,
    here: bool,
    seen: u64,
    whole: bool,
}

impl Sink for One<'_> {
    fn begin(&mut self, entry: usize) -> Res<()> {
        self.here = entry == self.entry;
        Ok(())
    }

    fn data(&mut self, data: &[u8]) -> Res<()> {
        if self.here {
            self.seen += data.len() as u64;
            if self.seen > self.size {
                return Err(E_DAMAGED);
            }
            sys::write_all(self.fd, data)?;
        }
        (self.wrote)(data.len() as u64)
    }

    fn end(&mut self, result: Result<(), Why>) -> Res<()> {
        self.whole |= self.here && result.is_ok() && self.seen == self.size;
        Ok(())
    }
}
