//! Reads a ZIP from its central directory, ZIP64 included. Nothing in the file is believed: every
//! offset and length is checked against the file's size.

use super::names::{self, Tree, MAX_NODES};
use super::{damaged, E_TOO_MANY};
use std::fs::File;
use std::os::unix::fs::{FileExt, OpenOptionsExt};

const END: u32 = 0x0605_4b50;
const END64: u32 = 0x0606_4b50;
const LOCATOR64: u32 = 0x0706_4b50;
const CENTRAL: u32 = 0x0201_4b50;
pub(super) const LOCAL: u32 = 0x0403_4b50;
/// The end record and the longest comment after it.
const TAIL: u64 = 22 + 0xFFFF;
/// Larger than 500,000 entries with long names need.
const MAX_DIRECTORY: u64 = 128 << 20;

pub(super) const STORED: u16 = 0;
pub(super) const DEFLATED: u16 = 8;
const AES: u16 = 99;

/// How an entry's data is locked.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(super) enum Lock {
    None,
    /// The old ZIP cipher, with the byte that its header must end in.
    Classic(u8),
    /// WinZip AES: strength 1 to 3, and whether the CRC is left out (version 2).
    Aes { strength: u8, no_crc: bool },
    /// Something this can't open.
    Other,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub(super) enum Kind {
    File,
    Folder,
    Link,
    Special,
}

pub(super) struct Entry {
    /// Decoded to UTF-8, as written otherwise.
    pub(super) name: Vec<u8>,
    pub(super) kind: Kind,
    pub(super) method: u16,
    pub(super) lock: Lock,
    pub(super) crc: u32,
    pub(super) stored: u64,
    pub(super) size: u64,
    /// Of the local header, from the start of the file.
    pub(super) offset: u64,
    /// Seconds since 1970, or 0.
    pub(super) mtime: i64,
}

pub(super) struct Archive {
    pub(super) file: File,
    pub(super) entries: Vec<Entry>,
    /// Where the central directory starts: no entry's data may reach past it.
    pub(super) data_end: u64,
    pub(super) tree: Tree,
    /// Entries that are not in the tree, with why.
    pub(super) rejected: Vec<(usize, super::Why)>,
}

fn u16_at(data: &[u8], at: usize) -> Option<u16> {
    Some(u16::from_le_bytes(data.get(at..at + 2)?.try_into().ok()?))
}

fn u32_at(data: &[u8], at: usize) -> Option<u32> {
    Some(u32::from_le_bytes(data.get(at..at + 4)?.try_into().ok()?))
}

fn u64_at(data: &[u8], at: usize) -> Option<u64> {
    Some(u64::from_le_bytes(data.get(at..at + 8)?.try_into().ok()?))
}

fn io(e: std::io::Error) -> i32 {
    match e.kind() {
        std::io::ErrorKind::UnexpectedEof => damaged(),
        _ => e.raw_os_error().unwrap_or(libc::EIO),
    }
}

pub(super) fn read_at(file: &File, at: u64, len: usize) -> Result<Vec<u8>, i32> {
    let mut data = vec![0; len];
    file.read_exact_at(&mut data, at).map_err(io)?;
    Ok(data)
}

/// Opens a plain file for reading, never through a link.
pub(super) fn open_file(path: &[u8]) -> Result<File, i32> {
    use std::os::unix::ffi::OsStrExt;
    let file = std::fs::OpenOptions::new()
        .read(true)
        .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK)
        .open(std::ffi::OsStr::from_bytes(path))
        .map_err(io)?;
    Ok(file)
}

impl Archive {
    pub(super) fn open(path: &[u8]) -> Result<Archive, i32> {
        Archive::read(open_file(path)?)
    }

    pub(super) fn read(file: File) -> Result<Archive, i32> {
        let meta = file.metadata().map_err(io)?;
        if meta.is_dir() {
            return Err(libc::EISDIR);
        }
        if !meta.is_file() {
            return Err(damaged());
        }
        let len = meta.len();
        let tail_at = len.saturating_sub(TAIL);
        let tail = read_at(&file, tail_at, (len - tail_at) as usize)?;
        // The last end record whose comment fits in what follows it.
        let end = (0..=tail.len().checked_sub(22).ok_or_else(damaged)?)
            .rev()
            .find(|&i| {
                u32_at(&tail, i) == Some(END)
                    && u16_at(&tail, i + 20).is_some_and(|c| i + 22 + usize::from(c) <= tail.len())
            })
            .ok_or_else(damaged)?;
        let record = &tail[end..];
        let get16 = |at| u16_at(record, at).ok_or_else(damaged);
        let get32 = |at| u32_at(record, at).ok_or_else(damaged);
        // One part of a split archive is not an archive.
        if get16(4)? != 0 && get16(4)? != 0xFFFF {
            return Err(super::E_UNSUPPORTED);
        }
        let end_at = tail_at + end as u64;
        let mut count = u64::from(get16(10)?);
        let mut size = u64::from(get32(12)?);
        let mut offset = u64::from(get32(16)?);
        // Where the directory ends, which is where the first end record starts.
        let mut directory_end = end_at;
        let locator = end_at.checked_sub(20).map(|at| read_at(&file, at, 20)).transpose()?;
        if let Some(locator) = locator.filter(|l| u32_at(l, 0) == Some(LOCATOR64)) {
            let said = u64_at(&locator, 8).ok_or_else(damaged)?;
            // Where it says, or right before the locator if something precedes the archive.
            let found = [Some(said), end_at.checked_sub(20 + 56)].into_iter().flatten().find(|&at| {
                at.checked_add(56).is_some_and(|to| to <= len)
                    && read_at(&file, at, 4).is_ok_and(|d| u32_at(&d, 0) == Some(END64))
            });
            let at = found.ok_or_else(damaged)?;
            let record = read_at(&file, at, 56)?;
            count = u64_at(&record, 32).ok_or_else(damaged)?;
            size = u64_at(&record, 40).ok_or_else(damaged)?;
            offset = u64_at(&record, 48).ok_or_else(damaged)?;
            directory_end = at;
        }
        if count > MAX_NODES as u64 || size > MAX_DIRECTORY {
            return Err(E_TOO_MANY);
        }
        let start = directory_end.checked_sub(size).ok_or_else(damaged)?;
        // What a self-extracting archive, for one, has in front.
        let base = start.checked_sub(offset).ok_or_else(damaged)?;
        let directory = read_at(&file, start, size as usize)?;

        let mut archive = Archive {
            file,
            entries: Vec::new(),
            data_end: start,
            tree: Tree::new(),
            rejected: Vec::new(),
        };
        let mut at = 0;
        while at < directory.len() {
            let (entry, next) = parse(&directory, at, base).ok_or_else(damaged)?;
            at = next;
            archive.add(entry)?;
        }
        // The old count wraps at 65,536.
        if (archive.entries.len() as u64 & 0xFFFF) != (count & 0xFFFF) {
            return Err(damaged());
        }
        Ok(archive)
    }

    fn add(&mut self, entry: Entry) -> Result<(), i32> {
        let i = self.entries.len();
        if i >= MAX_NODES {
            return Err(E_TOO_MANY);
        }
        match (names::components(&entry.name), entry.kind) {
            (None, _) => self.rejected.push((i, super::Why::Unsafe)),
            (_, Kind::Link) => self.rejected.push((i, super::Why::Link)),
            (_, Kind::Special) => self.rejected.push((i, super::Why::Special)),
            (Some(parts), kind) => {
                if !self.tree.insert(&parts, kind == Kind::Folder, i) {
                    return Err(E_TOO_MANY);
                }
            }
        }
        self.entries.push(entry);
        Ok(())
    }
}

/// The entry at `at` in the central directory, and where the next starts.
fn parse(directory: &[u8], at: usize, base: u64) -> Option<(Entry, usize)> {
    let d = directory.get(at..)?;
    if u32_at(d, 0)? != CENTRAL {
        return None;
    }
    let made_by = u16_at(d, 4)?;
    let flags = u16_at(d, 8)?;
    let mut method = u16_at(d, 10)?;
    let (time, date) = (u16_at(d, 12)?, u16_at(d, 14)?);
    let crc = u32_at(d, 16)?;
    let mut stored = u64::from(u32_at(d, 20)?);
    let mut size = u64::from(u32_at(d, 24)?);
    let name_len = usize::from(u16_at(d, 28)?);
    let extra_len = usize::from(u16_at(d, 30)?);
    let comment_len = usize::from(u16_at(d, 32)?);
    let attributes = u32_at(d, 38)?;
    let mut offset = u64::from(u32_at(d, 42)?);
    let raw = d.get(46..46 + name_len)?;
    let mut extra = d.get(46 + name_len..46 + name_len + extra_len)?;
    let next = at.checked_add(46 + name_len + extra_len + comment_len)?;
    if next > directory.len() {
        return None;
    }

    let mut mtime = None;
    let mut aes = None;
    while extra.len() >= 4 {
        let id = u16_at(extra, 0)?;
        let len = usize::from(u16_at(extra, 2)?);
        let body = extra.get(4..4 + len)?;
        match id {
            // ZIP64: only the values that didn't fit, in this order.
            1 => {
                let mut from = 0;
                for value in [&mut size, &mut stored, &mut offset] {
                    if *value == 0xFFFF_FFFF {
                        *value = u64_at(body, from)?;
                        from += 8;
                    }
                }
            }
            // Extended timestamp: seconds in UTC.
            0x5455 if body.first().is_some_and(|f| f & 1 != 0) => {
                mtime = u32_at(body, 1).map(|t| i64::from(t as i32));
            }
            0x9901 => aes = Some((u16_at(body, 0)?, *body.get(4)?, u16_at(body, 5)?)),
            _ => {}
        }
        extra = &extra[4 + len..];
    }

    let lock = if flags & 1 == 0 {
        Lock::None
    } else if method == AES {
        match aes {
            Some((version, strength @ 1..=3, real)) => {
                method = real;
                Lock::Aes { strength, no_crc: version == 2 }
            }
            _ => Lock::Other,
        }
    } else if flags & 0x40 != 0 {
        Lock::Other
    } else {
        Lock::Classic(if flags & 8 != 0 { (time >> 8) as u8 } else { (crc >> 24) as u8 })
    };

    let name = names::decode(raw);
    // Unix keeps the file's kind in the top of the attributes.
    let unix_kind = if made_by >> 8 == 3 { (attributes >> 16) & 0o170_000 } else { 0 };
    let kind = match unix_kind {
        0o120_000 => Kind::Link,
        0o040_000 => Kind::Folder,
        0 | 0o100_000 => {
            if name.ends_with(b"/") { Kind::Folder } else { Kind::File }
        }
        _ => Kind::Special,
    };
    let entry = Entry {
        name,
        kind,
        method,
        lock,
        crc,
        stored,
        size,
        offset: offset.checked_add(base)?,
        mtime: mtime.unwrap_or_else(|| crate::sys::from_dos(date, time)),
    };
    Some((entry, next))
}
