//! Reading, sorting and stat-ing one folder.

use crate::packed::{self, EntryType, Reader};
use crate::sort::key_into;
use std::ffi::CString;
use std::os::fd::{AsRawFd, FromRawFd, OwnedFd};

pub(crate) const SCAN_BUFFER: usize = 256 * 1024;
/// A stat through Android's FUSE storage waits on another process, so a whole folder's are spread
/// over threads. A screenful of rows stays on the calling thread.
const PARALLEL_STATS: usize = 256;
const STAT_THREADS: usize = 8;

fn errno() -> i32 {
    std::io::Error::last_os_error().raw_os_error().unwrap_or(libc::EIO)
}

pub(crate) fn open_dir(path: &[u8]) -> Result<OwnedFd, i32> {
    let path = CString::new(path).map_err(|_| libc::EINVAL)?;
    let flags = libc::O_RDONLY | libc::O_DIRECTORY | libc::O_CLOEXEC;
    loop {
        // SAFETY: `path` is a valid C string for the duration of the call.
        let fd = unsafe { libc::open(path.as_ptr(), flags) };
        if fd < 0 {
            let e = errno();
            if e == libc::EINTR {
                continue;
            }
            return Err(e);
        }
        // SAFETY: `fd` was just opened and nothing else owns it.
        return Ok(unsafe { OwnedFd::from_raw_fd(fd) });
    }
}

pub(crate) fn stat_at(dir: &OwnedFd, name: &[u8]) -> Option<libc::stat> {
    let name = CString::new(name).ok()?;
    // SAFETY: stat is plain data, so all zeroes is a valid value.
    let mut st: libc::stat = unsafe { std::mem::zeroed() };
    // SAFETY: the descriptor, name and output pointer are all valid for the call.
    let result = unsafe {
        libc::fstatat(dir.as_raw_fd(), name.as_ptr(), &mut st, libc::AT_SYMLINK_NOFOLLOW)
    };
    (result == 0).then_some(st)
}

/// Calls `each` for every entry except "." and "..". Android's target_os is "android", not
/// "linux", so both must be named for getdents64 to be used on a phone.
#[cfg(any(target_os = "linux", target_os = "android"))]
pub(crate) fn scan_dir(
    path: &[u8],
    buf: &mut [u8],
    mut each: impl FnMut(&[u8], EntryType),
) -> Result<(), i32> {
    // struct linux_dirent64: u64 ino, i64 off, u16 reclen, u8 type, then the name.
    const RECLEN: usize = 16;
    const TYPE: usize = 18;
    const NAME: usize = 19;
    let dir = open_dir(path)?;
    loop {
        // SAFETY: the kernel writes at most `buf.len()` bytes into `buf`.
        let n = unsafe {
            libc::syscall(libc::SYS_getdents64, dir.as_raw_fd(), buf.as_mut_ptr(), buf.len())
        };
        if n < 0 {
            match errno() {
                libc::EINTR => continue,
                e => return Err(e),
            }
        }
        if n == 0 {
            return Ok(());
        }
        let mut rest = &buf[..n as usize];
        while !rest.is_empty() {
            if rest.len() <= NAME {
                return Err(libc::EIO);
            }
            let len = u16::from_ne_bytes([rest[RECLEN], rest[RECLEN + 1]]) as usize;
            if len <= NAME || len > rest.len() {
                return Err(libc::EIO);
            }
            let (record, tail) = rest.split_at(len);
            rest = tail;
            let name = &record[NAME..];
            let name = &name[..memchr::memchr(0, name).unwrap_or(name.len())];
            if name == b"." || name == b".." || name.is_empty() {
                continue;
            }
            let kind = match record[TYPE] {
                libc::DT_REG => EntryType::File,
                libc::DT_DIR => EntryType::Directory,
                libc::DT_LNK => EntryType::Symlink,
                libc::DT_UNKNOWN => match stat_at(&dir, name).map(|s| s.st_mode as libc::mode_t & libc::S_IFMT) {
                    Some(libc::S_IFREG) => EntryType::File,
                    Some(libc::S_IFDIR) => EntryType::Directory,
                    Some(libc::S_IFLNK) => EntryType::Symlink,
                    _ => EntryType::Other,
                },
                _ => EntryType::Other,
            };
            each(name, kind);
        }
    }
}

#[cfg(not(any(target_os = "linux", target_os = "android")))]
pub(crate) fn scan_dir(
    path: &[u8],
    _buf: &mut [u8],
    mut each: impl FnMut(&[u8], EntryType),
) -> Result<(), i32> {
    use std::os::unix::ffi::OsStrExt;
    let code = |e: std::io::Error| e.raw_os_error().unwrap_or(libc::EIO);
    for entry in std::fs::read_dir(std::ffi::OsStr::from_bytes(path)).map_err(code)? {
        let entry = entry.map_err(code)?;
        let kind = match entry.file_type() {
            Ok(t) if t.is_dir() => EntryType::Directory,
            Ok(t) if t.is_symlink() => EntryType::Symlink,
            Ok(t) if t.is_file() => EntryType::File,
            _ => EntryType::Other,
        };
        each(entry.file_name().as_bytes(), kind);
    }
    Ok(())
}

struct Row {
    prefix: u64,
    key: (u32, u32),
    name: (u32, u32),
    kind: EntryType,
}

/// One folder's entries and their sort keys. Listing and the index share it, so their order can't
/// drift apart.
#[derive(Default)]
pub(crate) struct Entries {
    names: Vec<u8>,
    keys: Vec<u8>,
    folded: Vec<u8>,
    rows: Vec<Row>,
}

impl Entries {
    /// Empties it but keeps the allocations for the next folder.
    pub(crate) fn clear(&mut self) {
        self.names.clear();
        self.keys.clear();
        self.rows.clear();
    }

    pub(crate) fn push(&mut self, name: &[u8], kind: EntryType) {
        let (n0, k0) = (self.names.len(), self.keys.len());
        self.names.extend_from_slice(name);
        let group = (kind != EntryType::Directory) as u8;
        key_into(group, name, &mut self.folded, &mut self.keys);
        let mut prefix = [0u8; 8];
        let take = (self.keys.len() - k0).min(8);
        prefix[..take].copy_from_slice(&self.keys[k0..k0 + take]);
        self.rows.push(Row {
            prefix: u64::from_be_bytes(prefix),
            key: (k0 as u32, self.keys.len() as u32),
            name: (n0 as u32, self.names.len() as u32),
            kind,
        });
    }

    /// Folders first, then natural order ignoring case.
    pub(crate) fn sort(&mut self) {
        let (names, keys) = (&self.names, &self.keys);
        let slice = |(a, b): (u32, u32)| a as usize..b as usize;
        self.rows.sort_unstable_by(|a, b| {
            a.prefix
                .cmp(&b.prefix)
                .then_with(|| keys[slice(a.key)].cmp(&keys[slice(b.key)]))
                .then_with(|| names[slice(a.name)].cmp(&names[slice(b.name)]))
        });
    }

    pub(crate) fn iter(&self) -> impl Iterator<Item = (&[u8], u8)> + Clone {
        self.rows.iter().map(|r| (&self.names[r.name.0 as usize..r.name.1 as usize], r.kind as u8))
    }
}

/// Packed listing: folders first, then natural order ignoring case.
pub fn list_dir(path: &[u8], show_hidden: bool) -> Vec<u8> {
    let mut buf = vec![0u8; SCAN_BUFFER];
    let mut entries = Entries::default();
    let scanned = scan_dir(path, &mut buf, |name, kind| {
        if show_hidden || name[0] != b'.' {
            entries.push(name, kind);
        }
    });
    if let Err(e) = scanned {
        return packed::error(e);
    }
    entries.sort();
    packed::pack(entries.iter())
}

/// Writes (size, mtime seconds) pairs for `count` entries starting at `from`, or -1, -1 for an
/// entry that can't be read. Returns the number of entries written, or -errno.
pub fn stat_entries(dir: &[u8], listing: &[u8], from: usize, count: usize, out: &mut [i64]) -> i32 {
    let Some(reader) = Reader::new(listing) else {
        return -libc::EINVAL;
    };
    let dir = match open_dir(dir) {
        Ok(d) => d,
        Err(e) => return -e,
    };
    let end = from.saturating_add(count).min(reader.count());
    let written = end.saturating_sub(from).min(out.len() / 2);
    let fill = |first: usize, pairs: &mut [i64]| {
        for (i, pair) in (first..).zip(pairs.chunks_exact_mut(2)) {
            let st = reader.name(i).and_then(|name| stat_at(&dir, name));
            pair[0] = st.map_or(-1, |s| s.st_size as i64);
            pair[1] = st.map_or(-1, |s| s.st_mtime as i64);
        }
    };
    let out = &mut out[..written * 2];
    if written < PARALLEL_STATS {
        fill(from, out);
    } else {
        let chunk = written.div_ceil(STAT_THREADS);
        std::thread::scope(|scope| {
            for (n, pairs) in out.chunks_mut(chunk * 2).enumerate() {
                let fill = &fill;
                scope.spawn(move || fill(from + n * chunk, pairs));
            }
        });
    }
    written as i32
}
