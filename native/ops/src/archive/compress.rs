//! Making a ZIP. It is written under a temporary name and gets its real name when complete. Files
//! that are read are never changed.

use crate::sys::{self, Id, Res};
use crate::{valid_name, Conflict, Dir, Guard, Ops, Outcome, Placed, Progress, SkipReason};
use super::Crc;
use flate2::{Compress, Compression, FlushCompress, Status};
use std::collections::HashSet;
use std::fs::File;
use std::os::fd::OwnedFd;
use std::os::unix::fs::FileExt;
use std::sync::atomic::{AtomicBool, Ordering::SeqCst};

const BUFFER: usize = 256 * 1024;
const MAX_DEPTH: usize = 100;
const RESERVE: u64 = 64 << 20;
const CHECK_EVERY: u64 = 16 << 20;
const CANCELLED: i32 = -1;
/// Already compressed: deflating them again costs time and saves nothing.
const PACKED: &[&str] = &[
    "jpg", "jpeg", "png", "gif", "webp", "heic", "mp4", "mkv", "mov", "webm", "3gp", "mp3", "m4a",
    "aac", "ogg", "opus", "flac", "zip", "rar", "7z", "gz", "xz", "apk", "jar", "docx", "xlsx",
    "pptx",
];

struct Written {
    name: Vec<u8>,
    method: u16,
    time: (u16, u16),
    mtime: i64,
    crc: u32,
    stored: u64,
    size: u64,
    offset: u64,
    folder: bool,
    /// Its local header has the ZIP64 sizes.
    wide: bool,
}

/// Writes a ZIP to a file. Sizes and offsets from `limit` on take the ZIP64 form.
pub(super) struct Writer {
    file: File,
    at: u64,
    entries: Vec<Written>,
    limit: u64,
    /// The largest file the storage takes.
    max: u64,
}

fn put16(out: &mut Vec<u8>, v: u16) {
    out.extend_from_slice(&v.to_le_bytes());
}
fn put32(out: &mut Vec<u8>, v: u32) {
    out.extend_from_slice(&v.to_le_bytes());
}
fn put64(out: &mut Vec<u8>, v: u64) {
    out.extend_from_slice(&v.to_le_bytes());
}

fn io(e: std::io::Error) -> i32 {
    e.raw_os_error().unwrap_or(libc::EIO)
}

fn flags(name: &[u8]) -> u16 {
    if !name.is_ascii() && std::str::from_utf8(name).is_ok() { 0x800 } else { 0 }
}

/// The extended timestamp field.
fn stamp(out: &mut Vec<u8>, mtime: i64) {
    put16(out, 0x5455);
    put16(out, 5);
    out.push(1);
    put32(out, mtime.clamp(0, i64::from(i32::MAX)) as u32);
}

impl Writer {
    pub(super) fn new(file: File) -> Writer {
        Writer { file, at: 0, entries: Vec::new(), limit: u64::from(u32::MAX), max: u64::MAX }
    }

    #[cfg(test)]
    pub(super) fn with_limit(file: File, limit: u64) -> Writer {
        Writer { limit, ..Writer::new(file) }
    }

    fn write(&mut self, data: &[u8]) -> Res<()> {
        if self.at.saturating_add(data.len() as u64) > self.max {
            return Err(libc::EFBIG);
        }
        self.file.write_all_at(data, self.at).map_err(io)?;
        self.at += data.len() as u64;
        Ok(())
    }

    fn local(&self, e: &Written) -> Vec<u8> {
        let mut out = Vec::new();
        put32(&mut out, super::read::LOCAL);
        put16(&mut out, if e.wide { 45 } else { 20 });
        put16(&mut out, flags(&e.name));
        put16(&mut out, e.method);
        put16(&mut out, e.time.1);
        put16(&mut out, e.time.0);
        put32(&mut out, e.crc);
        put32(&mut out, if e.wide { u32::MAX } else { e.stored as u32 });
        put32(&mut out, if e.wide { u32::MAX } else { e.size as u32 });
        put16(&mut out, e.name.len() as u16);
        put16(&mut out, if e.wide { 29 } else { 9 });
        out.extend_from_slice(&e.name);
        if e.wide {
            put16(&mut out, 1);
            put16(&mut out, 16);
            put64(&mut out, e.size);
            put64(&mut out, e.stored);
        }
        stamp(&mut out, e.mtime);
        out
    }

    /// Adds a file or folder (`name` ends in "/"). `expected` is its size when looked at, `read`
    /// fills a buffer with what comes next and returns 0 at the end, and `wrote` hears how much
    /// was read and may stop the work.
    pub(super) fn add(
        &mut self,
        name: Vec<u8>,
        mtime: i64,
        expected: u64,
        compress: bool,
        read: &mut dyn FnMut(&mut [u8]) -> Res<usize>,
        wrote: &mut dyn FnMut(u64) -> Res<()>,
    ) -> Res<()> {
        if name.len() > usize::from(u16::MAX) {
            return Err(libc::ENAMETOOLONG);
        }
        let folder = name.ends_with(b"/");
        let mut entry = Written {
            method: if compress && expected > 0 { 8 } else { 0 },
            time: sys::to_dos(mtime),
            mtime,
            crc: 0,
            stored: 0,
            size: 0,
            offset: self.at,
            folder,
            // With room for deflate's own few bytes on data that doesn't compress.
            wide: expected >= self.limit - self.limit / 1000,
            name,
        };
        self.write(&self.local(&entry))?;
        let start = self.at;
        let mut crc = Crc::new();
        let mut input = vec![0; BUFFER];
        let mut output = vec![0; BUFFER];
        let mut deflate = (entry.method == 8).then(|| Compress::new(Compression::default(), false));
        loop {
            if folder {
                break;
            }
            let n = read(&mut input)?;
            crc.update(&input[..n]);
            entry.size += n as u64;
            match &mut deflate {
                None => self.write(&input[..n])?,
                Some(stream) => {
                    let flush = if n == 0 { FlushCompress::Finish } else { FlushCompress::None };
                    let mut from = 0;
                    loop {
                        let (before_in, before_out) = (stream.total_in(), stream.total_out());
                        let status = stream
                            .compress(&input[from..n], &mut output, flush)
                            .map_err(|_| libc::EIO)?;
                        from += (stream.total_in() - before_in) as usize;
                        let made = (stream.total_out() - before_out) as usize;
                        self.write(&output[..made])?;
                        let more = if n == 0 {
                            status != Status::StreamEnd
                        } else {
                            from < n || made == output.len()
                        };
                        if !more {
                            break;
                        }
                    }
                }
            }
            if n == 0 {
                break;
            }
            wrote(n as u64)?;
        }
        // Less than was there when looked at: cut short, as by a drive taken out.
        if !folder && entry.size < expected {
            return Err(libc::ESTALE);
        }
        entry.crc = crc.sum();
        entry.stored = self.at - start;
        // It grew past what its header has room for while it was read.
        if !entry.wide && entry.size.max(entry.stored) >= self.limit {
            return Err(libc::EFBIG);
        }
        self.file.write_all_at(&self.local(&entry), entry.offset).map_err(io)?;
        self.entries.push(entry);
        Ok(())
    }

    /// Writes the central directory and returns the file.
    pub(super) fn finish(mut self) -> Res<File> {
        let start = self.at;
        let limit = self.limit;
        let mut directory = Vec::new();
        for e in &self.entries {
            let big: Vec<u64> = [e.size, e.stored, e.offset].into_iter().filter(|&v| v >= limit).collect();
            let field = |v: u64| if v >= limit { u32::MAX } else { v as u32 };
            let extra = 9 + if big.is_empty() { 0 } else { 4 + big.len() as u16 * 8 };
            let mode: u32 = if e.folder { 0o040_755 } else { 0o100_644 };
            put32(&mut directory, 0x0201_4b50);
            // Made on Unix, by version 4.5.
            put16(&mut directory, 3 << 8 | 45);
            put16(&mut directory, if big.is_empty() && !e.wide { 20 } else { 45 });
            put16(&mut directory, flags(&e.name));
            put16(&mut directory, e.method);
            put16(&mut directory, e.time.1);
            put16(&mut directory, e.time.0);
            put32(&mut directory, e.crc);
            put32(&mut directory, field(e.stored));
            put32(&mut directory, field(e.size));
            put16(&mut directory, e.name.len() as u16);
            put16(&mut directory, extra);
            put16(&mut directory, 0);
            put16(&mut directory, 0);
            put16(&mut directory, 0);
            put32(&mut directory, mode << 16 | if e.folder { 0x10 } else { 0 });
            put32(&mut directory, field(e.offset));
            directory.extend_from_slice(&e.name);
            if !big.is_empty() {
                put16(&mut directory, 1);
                put16(&mut directory, big.len() as u16 * 8);
                big.into_iter().for_each(|v| put64(&mut directory, v));
            }
            stamp(&mut directory, e.mtime);
        }
        let size = directory.len() as u64;
        self.write(&directory)?;
        let count = self.entries.len() as u64;
        let mut end = Vec::new();
        if count >= 0xFFFF || size >= limit || start >= limit {
            let at = self.at;
            put32(&mut end, 0x0606_4b50);
            put64(&mut end, 44);
            put16(&mut end, 45);
            put16(&mut end, 45);
            put32(&mut end, 0);
            put32(&mut end, 0);
            put64(&mut end, count);
            put64(&mut end, count);
            put64(&mut end, size);
            put64(&mut end, start);
            put32(&mut end, 0x0706_4b50);
            put32(&mut end, 0);
            put64(&mut end, at);
            put32(&mut end, 1);
        }
        put32(&mut end, 0x0605_4b50);
        put16(&mut end, 0);
        put16(&mut end, 0);
        put16(&mut end, count.min(0xFFFF) as u16);
        put16(&mut end, count.min(0xFFFF) as u16);
        put32(&mut end, if size >= limit { u32::MAX } else { size as u32 });
        put32(&mut end, if start >= limit { u32::MAX } else { start as u32 });
        put16(&mut end, 0);
        self.write(&end)?;
        Ok(self.file)
    }
}

/// Something to put in: where it is, and its name in the archive.
struct Item {
    /// Below the root.
    comps: Vec<Vec<u8>>,
    name: Vec<u8>,
    id: Id,
    folder: bool,
    size: u64,
    mtime: i64,
    /// Which of the sources it came with.
    source: usize,
}

struct Walk<'a> {
    ops: &'a Ops,
    guard: &'a Guard,
    cancel: &'a AtomicBool,
    items: Vec<Item>,
    skipped: Vec<Vec<(Vec<u8>, SkipReason)>>,
}

impl Walk<'_> {
    /// `comps` and what is under it. `dir` is its parent, held open.
    fn add(&mut self, dir: &Dir, comps: Vec<Vec<u8>>, name: Vec<u8>, source: usize) -> Res<()> {
        if self.cancel.load(SeqCst) {
            return Err(CANCELLED);
        }
        let leaf = comps.last().ok_or(libc::EPERM)?;
        let st = sys::stat_at(&dir.fd, leaf)?;
        let id = sys::id_of(&st);
        let kind = sys::kind_of(&st);
        let why = match kind {
            libc::S_IFDIR | libc::S_IFREG => None,
            libc::S_IFLNK => Some(SkipReason::Symlink),
            _ => Some(SkipReason::Special),
        };
        if let Some(why) = why {
            self.skipped[source].push((self.ops.full_path(&comps), why));
            return Ok(());
        }
        if self.guard.protects(id) || self.ops.reserved(&comps) {
            return Err(libc::EPERM);
        }
        let folder = kind == libc::S_IFDIR;
        #[allow(clippy::unnecessary_cast)]
        let size = if folder { 0 } else { st.st_size as u64 };
        let name = if folder { [name, b"/".to_vec()].concat() } else { name };
        let mtime = sys::mtime_of(&st).0;
        self.items.push(Item { comps: comps.clone(), name: name.clone(), id, folder, size, mtime, source });
        if !folder {
            return Ok(());
        }
        if comps.len() > MAX_DEPTH {
            return Err(libc::ENAMETOOLONG);
        }
        let held = self.ops.open(self.guard, &comps)?;
        let mut children = sys::list(&held.fd)?;
        children.sort();
        for child in children {
            // A copy that was cut short, or one under way.
            if child.starts_with(crate::copy::TEMP_PREFIX) {
                continue;
            }
            valid_name(&child)?;
            let inner = comps.iter().cloned().chain([child.clone()]).collect();
            self.add(&held, inner, [name.as_slice(), &child].concat(), source)?;
        }
        Ok(())
    }
}

fn worth_packing(name: &[u8]) -> bool {
    let ext = name.rsplit(|&b| b == b'.').next().unwrap_or_default();
    !PACKED.iter().any(|p| ext.eq_ignore_ascii_case(p.as_bytes()))
}

impl Ops {
    /// Puts `sources` into a new ZIP called `name` in `dest_dir`, keeping both if the name is
    /// taken. One outcome for each source; where one could be made, Done has the ZIP's path.
    pub fn compress<S: AsRef<[u8]>>(
        &self,
        sources: &[S],
        dest_dir: &[u8],
        name: &[u8],
        progress: impl FnMut(Progress),
        cancel: &AtomicBool,
    ) -> Vec<Outcome> {
        let from = vec![self; sources.len()];
        self.compress_from(&from, sources, dest_dir, name, progress, cancel)
    }

    /// [`Ops::compress`] of sources on other volumes too: `from` has the volume of each.
    pub fn compress_from<S: AsRef<[u8]>>(
        &self,
        from: &[&Ops],
        sources: &[S],
        dest_dir: &[u8],
        name: &[u8],
        mut progress: impl FnMut(Progress),
        cancel: &AtomicBool,
    ) -> Vec<Outcome> {
        match self.try_compress(from, sources, dest_dir, name, &mut progress, cancel) {
            Ok(outcomes) => outcomes,
            Err(CANCELLED) => vec![Outcome::Skipped(SkipReason::Cancelled); sources.len()],
            Err(e) => vec![Outcome::Failed(e); sources.len()],
        }
    }

    fn try_compress<S: AsRef<[u8]>>(
        &self,
        from: &[&Ops],
        sources: &[S],
        dest_dir: &[u8],
        name: &[u8],
        progress: &mut dyn FnMut(Progress),
        cancel: &AtomicBool,
    ) -> Res<Vec<Outcome>> {
        valid_name(name)?;
        self.fitting(name)?;
        let comps = self.parse_dir(dest_dir)?;
        let guard = self.guard()?;
        let dest = self.open(&guard, &comps)?;
        let guards = from.iter().map(|ops| ops.guard()).collect::<Res<Vec<_>>>()?;
        let mut walk = Walk {
            ops: self,
            guard: &guard,
            cancel,
            items: Vec::new(),
            skipped: vec![Vec::new(); sources.len()],
        };
        let mut taken = HashSet::new();
        for (i, source) in sources.iter().enumerate() {
            let comps = from[i].parse(source.as_ref())?;
            let (parent, _) = from[i].item(&guards[i], &comps)?;
            (walk.ops, walk.guard) = (from[i], &guards[i]);
            let leaf = comps.last().ok_or(libc::EPERM)?.clone();
            // Search results can hold two items of one name.
            let mut top = leaf.clone();
            let mut n = 1;
            while !taken.insert(top.clone()) {
                top = crate::numbered(&leaf, n, false);
                n += 1;
            }
            walk.add(&parent, comps, top, i)?;
        }
        let Walk { items, skipped, .. } = walk;
        // Nothing but links and the like: an empty archive would only look like success.
        if items.is_empty() {
            let why = |s: Vec<(Vec<u8>, SkipReason)>| s.first().map_or(SkipReason::Special, |s| s.1);
            return Ok(skipped.into_iter().map(|s| Outcome::Skipped(why(s))).collect());
        }
        let total: u64 = items.iter().map(|i| i.size).sum();
        // What is stored as it is makes the ZIP at least this large: say so before writing.
        let stored = items.iter().filter(|i| !i.folder && !worth_packing(&i.name));
        if stored.map(|i| i.size).sum::<u64>() > self.max_file {
            return Err(libc::EFBIG);
        }
        if sys::free_space(&dest.fd)? < RESERVE {
            return Err(libc::ENOSPC);
        }

        let temp = [crate::copy::TEMP_PREFIX, crate::copy::unique().as_bytes()].concat();
        let _active = crate::copy::Active::new(temp.clone());
        let flags = libc::O_WRONLY | libc::O_CREAT | libc::O_EXCL;
        let out = sys::open_at(&dest.fd, &temp, flags, 0o666)?;
        let mut at = Progress {
            bytes_done: 0,
            bytes_total: total,
            files_done: 0,
            files_total: items.iter().filter(|i| !i.folder).count() as u64,
        };
        let written = self.write_zip(from, &guards, &dest.fd, out, &items, &mut at, progress, cancel);
        let discard = || {
            let _ = sys::remove_at(&dest.fd, &temp, false);
        };
        if let Err(e) = written {
            discard();
            return Err(e);
        }
        let placed = self.place(
            &guard, &dest.fd, &comps, &temp, &dest, &comps, name, Conflict::KeepBoth, None,
        );
        let (path, moved) = match placed {
            Ok(Placed::At(name)) => {
                let full: Vec<Vec<u8>> = comps.iter().cloned().chain([name]).collect();
                (self.full_path(&full), false)
            }
            Ok(Placed::Stranded(path)) => (path, true),
            Ok(Placed::Skip(reason)) => {
                discard();
                return Ok(vec![Outcome::Skipped(reason); sources.len()]);
            }
            Err(e) => {
                discard();
                return Err(e);
            }
        };
        let synced = if moved { Err(libc::ESTALE) } else { sys::fsync(&dest.fd) };
        Ok(skipped
            .into_iter()
            .map(|skipped| match synced {
                Err(error) => Outcome::Unconfirmed { path: path.clone(), skipped, error },
                Ok(()) if skipped.is_empty() => Outcome::Done(path.clone()),
                Ok(()) => Outcome::Partial { path: path.clone(), skipped },
            })
            .collect())
    }

    #[allow(clippy::too_many_arguments)]
    fn write_zip(
        &self,
        from: &[&Ops],
        guards: &[Guard],
        dest: &OwnedFd,
        out: OwnedFd,
        items: &[Item],
        at: &mut Progress,
        progress: &mut dyn FnMut(Progress),
        cancel: &AtomicBool,
    ) -> Res<()> {
        let mut zip = Writer::new(File::from(out));
        zip.max = self.max_file;
        let mut since = 0;
        for item in items {
            if cancel.load(SeqCst) {
                return Err(CANCELLED);
            }
            let fd = if item.folder {
                None
            } else {
                let (leaf, parents) = item.comps.split_last().ok_or(libc::EPERM)?;
                let parent = from[item.source].open(&guards[item.source], parents)?;
                let flags = libc::O_RDONLY | libc::O_NONBLOCK;
                let fd = sys::open_at(&parent.fd, leaf, flags, 0)?;
                // Another thing by this name now would not be what was chosen.
                if sys::id_of(&sys::fstat(&fd)?) != item.id {
                    return Err(libc::ESTALE);
                }
                Some(fd)
            };
            let mut read = |buf: &mut [u8]| fd.as_ref().map_or(Ok(0), |fd| sys::read(fd, buf));
            let mut wrote = |n: u64| -> Res<()> {
                at.bytes_done += n;
                since += n;
                progress(*at);
                #[cfg(test)]
                crate::faults::chunk(&item.name);
                if cancel.load(SeqCst) {
                    return Err(CANCELLED);
                }
                if since >= CHECK_EVERY {
                    since = 0;
                    if sys::free_space(dest)? < RESERVE {
                        return Err(libc::ENOSPC);
                    }
                }
                Ok(())
            };
            let pack = worth_packing(&item.name);
            zip.add(item.name.clone(), item.mtime, item.size, pack, &mut read, &mut wrote)?;
            if !item.folder {
                at.files_done += 1;
                progress(*at);
            }
        }
        let file = zip.finish()?;
        let fd = OwnedFd::from(file);
        sys::fsync(&fd)?;
        sys::close(fd)
    }
}
