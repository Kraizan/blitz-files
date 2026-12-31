//! Thin, checked wrappers over the system calls. Every name is raw bytes, relative to a
//! directory descriptor. Errors are positive errno values.

use std::ffi::CString;
use std::os::fd::{AsRawFd, FromRawFd, IntoRawFd, OwnedFd};
use std::sync::Mutex;

const RESERVED: &[u8] = b"reserved";
const FILES: &[u8] = b"files";

pub(crate) type Res<T> = Result<T, i32>;
/// (device, inode).
pub(crate) type Id = (u64, u64);

pub(crate) fn errno() -> i32 {
    std::io::Error::last_os_error().raw_os_error().unwrap_or(libc::EIO)
}

fn cstr(name: &[u8]) -> Res<CString> {
    CString::new(name).map_err(|_| libc::EINVAL)
}

fn check(result: libc::c_int) -> Res<libc::c_int> {
    if result < 0 {
        Err(errno())
    } else {
        Ok(result)
    }
}

#[allow(clippy::unnecessary_cast)] // The field types differ between Android and macOS.
pub(crate) fn id_of(st: &libc::stat) -> Id {
    (st.st_dev as u64, st.st_ino as u64)
}

#[allow(clippy::unnecessary_cast)] // 32-bit Android has a wider st_mode.
pub(crate) fn kind_of(st: &libc::stat) -> libc::mode_t {
    st.st_mode as libc::mode_t & libc::S_IFMT
}

/// (seconds, nanoseconds).
#[allow(clippy::unnecessary_cast)]
pub(crate) fn mtime_of(st: &libc::stat) -> (i64, i64) {
    (st.st_mtime as i64, st.st_mtime_nsec as i64)
}

fn own(fd: libc::c_int) -> OwnedFd {
    // SAFETY: only called with a descriptor that was just returned to us.
    unsafe { OwnedFd::from_raw_fd(fd) }
}

/// Opens a directory by absolute path. Used only for the trusted root.
pub(crate) fn open_root(path: &[u8]) -> Res<OwnedFd> {
    let path = cstr(path)?;
    let flags = libc::O_RDONLY | libc::O_DIRECTORY | libc::O_CLOEXEC;
    // SAFETY: valid C string.
    check(unsafe { libc::open(path.as_ptr(), flags) }).map(own)
}

/// openat that always adds O_NOFOLLOW and O_CLOEXEC.
pub(crate) fn open_at(dir: &OwnedFd, name: &[u8], flags: i32, mode: u32) -> Res<OwnedFd> {
    let name = cstr(name)?;
    let flags = flags | libc::O_NOFOLLOW | libc::O_CLOEXEC;
    loop {
        // SAFETY: valid descriptor and C string.
        let fd = unsafe { libc::openat(dir.as_raw_fd(), name.as_ptr(), flags, mode as libc::c_uint) };
        match check(fd) {
            Err(libc::EINTR) => continue,
            other => return other.map(own),
        }
    }
}

pub(crate) fn open_dir_at(dir: &OwnedFd, name: &[u8]) -> Res<OwnedFd> {
    open_at(dir, name, libc::O_RDONLY | libc::O_DIRECTORY, 0)
}

pub(crate) fn fstat(fd: &OwnedFd) -> Res<libc::stat> {
    // SAFETY: stat is plain data.
    let mut st: libc::stat = unsafe { std::mem::zeroed() };
    // SAFETY: valid descriptor and output pointer.
    check(unsafe { libc::fstat(fd.as_raw_fd(), &mut st) })?;
    Ok(st)
}

/// lstat relative to `dir`.
pub(crate) fn stat_at(dir: &OwnedFd, name: &[u8]) -> Res<libc::stat> {
    let name = cstr(name)?;
    // SAFETY: stat is plain data.
    let mut st: libc::stat = unsafe { std::mem::zeroed() };
    // SAFETY: valid descriptor, string and output pointer.
    check(unsafe {
        libc::fstatat(dir.as_raw_fd(), name.as_ptr(), &mut st, libc::AT_SYMLINK_NOFOLLOW)
    })?;
    Ok(st)
}

pub(crate) fn mkdir_at(dir: &OwnedFd, name: &[u8]) -> Res<()> {
    let name = cstr(name)?;
    // SAFETY: valid descriptor and string.
    check(unsafe { libc::mkdirat(dir.as_raw_fd(), name.as_ptr(), 0o777) }).map(drop)
}

/// Permanently removes one file (never following a link) or one empty directory.
pub(crate) fn remove_at(dir: &OwnedFd, name: &[u8], is_dir: bool) -> Res<()> {
    let name = cstr(name)?;
    let flags = if is_dir { libc::AT_REMOVEDIR } else { 0 };
    // SAFETY: valid descriptor and string.
    check(unsafe { libc::unlinkat(dir.as_raw_fd(), name.as_ptr(), flags) }).map(drop)
}

#[cfg(target_os = "macos")]
fn rename_exclusive(from: &OwnedFd, a: &CString, to: &OwnedFd, b: &CString) -> Res<()> {
    // SAFETY: valid descriptors and strings.
    check(unsafe {
        libc::renameatx_np(from.as_raw_fd(), a.as_ptr(), to.as_raw_fd(), b.as_ptr(), libc::RENAME_EXCL)
    })
    .map(drop)
}

#[cfg(any(target_os = "linux", target_os = "android"))]
fn rename_exclusive(from: &OwnedFd, a: &CString, to: &OwnedFd, b: &CString) -> Res<()> {
    const RENAME_NOREPLACE: libc::c_uint = 1;
    // SAFETY: valid descriptors and strings.
    let r = unsafe {
        libc::syscall(
            libc::SYS_renameat2,
            from.as_raw_fd(),
            a.as_ptr(),
            to.as_raw_fd(),
            b.as_ptr(),
            RENAME_NOREPLACE,
        )
    };
    if r < 0 {
        Err(errno())
    } else {
        Ok(())
    }
}

/// A plain rename, which REPLACES an existing target. Only for a change of letter case of one
/// file, and as the fallback below.
pub(crate) fn rename_over(from: &OwnedFd, a: &[u8], to: &OwnedFd, b: &[u8]) -> Res<()> {
    let (a, b) = (cstr(a)?, cstr(b)?);
    // SAFETY: valid descriptors and strings.
    check(unsafe { libc::renameat(from.as_raw_fd(), a.as_ptr(), to.as_raw_fd(), b.as_ptr()) })
        .map(drop)
}

/// Makes the check and the rename of the fallback one step for every `Ops` in this process.
static FALLBACK: Mutex<()> = Mutex::new(());

fn fallback_lock() -> std::sync::MutexGuard<'static, ()> {
    FALLBACK.lock().unwrap_or_else(|e| e.into_inner())
}

/// Where the fallback writes down the names it reserves.
pub(crate) struct Log<'a> {
    pub(crate) root: &'a OwnedFd,
    /// The bin, below the root.
    pub(crate) bin: &'a [Vec<u8>],
    /// The folder renamed into, below the root.
    pub(crate) to: &'a [Vec<u8>],
}

/// Renames without ever replacing: EEXIST if the target name is taken.
///
/// Android 11 to 15 shared storage rejects the exclusive rename with EINVAL, and hard links are
/// not implemented there, so the fallback is used. Within this process it is exclusive (see
/// `FALLBACK`). Against other apps:
///
/// - A file (or link) first takes the name with O_CREAT|O_EXCL, then renames over its own empty
///   placeholder. An app that also creates exclusively is refused. An app that replaces or writes
///   the placeholder is noticed, unless it does so between the check and the rename: then it IS
///   overwritten. Nothing in user space can close that window.
/// - A folder is renamed only if the name is absent right before. An EMPTY folder that another
///   app creates in between is replaced; a file or a folder with contents makes the rename fail.
/// - A process killed in between leaves an empty file at the target; the source is untouched. The
///   reservation is written down first, and `recover` removes the file at the next start. A kill
///   between creating it and writing down which file it is leaves it for good.
pub(crate) fn rename_noreplace(
    from: &OwnedFd,
    a: &[u8],
    to: &OwnedFd,
    b: &[u8],
    log: &Log,
) -> Res<()> {
    let (ca, cb) = (cstr(a)?, cstr(b)?);
    let result = if forced_fallback() {
        Err(libc::EINVAL)
    } else {
        rename_exclusive(from, &ca, to, &cb)
    };
    match result {
        // EINVAL also means "into itself"; the plain rename then reports it again.
        Err(e) if e == libc::EINVAL || e == libc::ENOSYS || e == libc::ENOTSUP => {
            let _lock = fallback_lock();
            rename_checked(from, a, to, b, log)
        }
        other => other,
    }
}

/// The `force-fallback` feature is only for testing.
fn forced_fallback() -> bool {
    #[cfg(test)]
    if crate::faults::take(crate::faults::Fault::NoExclusiveRename) {
        return true;
    }
    cfg!(feature = "force-fallback")
}

fn absent(dir: &OwnedFd, name: &[u8]) -> Res<()> {
    match stat_at(dir, name) {
        Ok(_) => Err(libc::EEXIST),
        Err(libc::ENOENT) => Ok(()),
        Err(e) => Err(e),
    }
}

/// The caller holds `FALLBACK`.
fn rename_checked(from: &OwnedFd, a: &[u8], to: &OwnedFd, b: &[u8], log: &Log) -> Res<()> {
    if kind_of(&stat_at(from, a)?) == libc::S_IFDIR {
        absent(to, b)?;
        #[cfg(test)]
        crate::faults::chunk(&[b"dir:", b].concat());
        // Looked at again, with nothing between this and the rename.
        absent(to, b)?;
        return rename_over(from, a, to, b).map_err(|e| match e {
            libc::ENOTEMPTY | libc::ENOTDIR => libc::EEXIST,
            e => e,
        });
    }
    absent(to, b)?;
    let journal = own_folder(log.root, log.bin, RESERVED)?;
    let entry = crate::copy::unique().into_bytes();
    let flags = libc::O_WRONLY | libc::O_CREAT | libc::O_EXCL;
    let note = open_at(&journal, &entry, flags, 0o600)?;
    let result = reserve_and_rename(from, a, to, b, &note, log.to);
    let _ = remove_at(&journal, &entry, false);
    result
}

fn reserve_and_rename(
    from: &OwnedFd,
    a: &[u8],
    to: &OwnedFd,
    b: &[u8],
    note: &OwnedFd,
    to_path: &[Vec<u8>],
) -> Res<()> {
    let mut text = Vec::new();
    for part in to_path {
        text.extend_from_slice(part);
        text.push(b'/');
    }
    text.extend_from_slice(b);
    text.push(0);
    write_all(note, &text)?;
    let flags = libc::O_WRONLY | libc::O_CREAT | libc::O_EXCL;
    let placeholder = open_at(to, b, flags, 0o600)?;
    let st = fstat(&placeholder)?;
    let mine = id_of(&st);
    let untouched = || stat_at(to, b).is_ok_and(|s| id_of(&s) == mine && s.st_size == 0);
    let give_back = |_: &i32| {
        if untouched() {
            // Our own empty file, not user data.
            let _ = remove_at(to, b, false);
        }
    };
    let (seconds, nanos) = mtime_of(&st);
    let start = text.len();
    for value in [mine.0, mine.1, seconds as u64, nanos as u64] {
        text.extend_from_slice(&value.to_le_bytes());
    }
    let sum = crate::trash::checksum(&text);
    text.extend_from_slice(&sum.to_le_bytes());
    write_all(note, &text[start..]).inspect_err(give_back)?;
    #[cfg(test)]
    crate::faults::chunk(&[b"ph:", b].concat());
    if !untouched() {
        return Err(libc::EEXIST);
    }
    rename_over(from, a, to, b).inspect_err(give_back)
}

/// A folder of the bin, made if missing.
fn own_folder(root: &OwnedFd, bin: &[Vec<u8>], name: &[u8]) -> Res<OwnedFd> {
    let mut dir = open_dir_at(root, b".")?;
    for part in bin.iter().map(Vec::as_slice).chain([name]) {
        match mkdir_at(&dir, part) {
            Ok(()) | Err(libc::EEXIST) => {}
            Err(e) => return Err(e),
        }
        dir = open_dir_at(&dir, part)?;
    }
    Ok(dir)
}

/// What a reservation says.
struct Reservation {
    /// Below the root.
    path: Vec<Vec<u8>>,
    /// The placeholder's identity and mtime.
    id: Id,
    mtime: (i64, i64),
}

fn read_reservation(journal: &OwnedFd, entry: &[u8]) -> Option<Reservation> {
    let fd = open_at(journal, entry, libc::O_RDONLY | libc::O_NONBLOCK, 0).ok()?;
    let mut data = vec![0u8; 16 * 1024];
    let mut len = 0;
    loop {
        match read(&fd, &mut data[len..]).ok()? {
            0 => break,
            n => len += n,
        }
    }
    let (body, sum) = data[..len].split_at_checked(len.checked_sub(8)?)?;
    if crate::trash::checksum(body) != u64::from_le_bytes(sum.try_into().ok()?) {
        return None;
    }
    let (path, numbers) = body.split_at_checked(body.len().checked_sub(32)?)?;
    let path = path.strip_suffix(&[0])?;
    let number = |i: usize| numbers[i * 8..i * 8 + 8].try_into().map(u64::from_le_bytes).ok();
    let parts: Vec<Vec<u8>> = path.split(|&c| c == b'/').map(<[u8]>::to_vec).collect();
    let found = Reservation {
        id: (number(0)?, number(1)?),
        mtime: (number(2)? as i64, number(3)? as i64),
        path: parts,
    };
    found.path.iter().all(|p| crate::valid_name(p).is_ok()).then_some(found)
}

/// Removes the placeholders that a killed process left. Only a file that is provably one: the
/// inode written down, still empty and not modified since. Anything else stays. It is first
/// moved into the bin and looked at again there, so that a file that takes the name meanwhile is
/// never the one removed. Every reservation read is then forgotten.
pub(crate) fn recover(root: &OwnedFd, bin: &[Vec<u8>]) {
    // Holding the lock: no reservation of this process is under way.
    let _lock = fallback_lock();
    let open = || -> Res<OwnedFd> {
        let mut dir = open_dir_at(root, b".")?;
        for part in bin.iter().map(Vec::as_slice).chain([RESERVED]) {
            dir = open_dir_at(&dir, part)?;
        }
        Ok(dir)
    };
    let Ok(journal) = open() else { return };
    for entry in list(&journal).unwrap_or_default() {
        if let Some(Reservation { path, id, mtime }) = read_reservation(&journal, &entry) {
            // An error that may pass keeps the reservation for the next start.
            match remove_placeholder(root, bin, &path, id, mtime) {
                Ok(()) | Err(libc::ENOENT | libc::ENOTDIR | libc::ELOOP) => {}
                Err(_) => continue,
            }
        }
        let _ = remove_at(&journal, &entry, false);
    }
}

fn remove_placeholder(
    root: &OwnedFd,
    bin: &[Vec<u8>],
    path: &[Vec<u8>],
    id: Id,
    mtime: (i64, i64),
) -> Res<()> {
    let Some((name, parents)) = path.split_last() else { return Ok(()) };
    let mut dir = open_dir_at(root, b".")?;
    for part in parents {
        dir = open_dir_at(&dir, part)?;
    }
    let ours = |st: libc::stat| {
        id_of(&st) == id
            && kind_of(&st) == libc::S_IFREG
            && st.st_size == 0
            && mtime_of(&st) == mtime
    };
    if !ours(stat_at(&dir, name)?) {
        return Ok(());
    }
    let files = own_folder(root, bin, FILES)?;
    let aside = format!("placeholder-{}", crate::copy::unique()).into_bytes();
    rename_over(&dir, name, &files, &aside)?;
    if ours(stat_at(&files, &aside)?) {
        return remove_at(&files, &aside, false);
    }
    // Another file took the name in between: put it back. If that fails it is listed in the bin.
    rename_checked(&files, &aside, &dir, name, &Log { root, bin, to: parents })
}

fn clear_errno() {
    // SAFETY: the errno location is always valid for this thread.
    unsafe {
        #[cfg(target_os = "macos")]
        {
            *libc::__error() = 0;
        }
        #[cfg(target_os = "android")]
        {
            *libc::__errno() = 0;
        }
        #[cfg(target_os = "linux")]
        {
            *libc::__errno_location() = 0;
        }
    }
}

/// The names in a directory, without "." and "..".
pub(crate) fn list(dir: &OwnedFd) -> Res<Vec<Vec<u8>>> {
    let fresh = open_dir_at(dir, b".")?.into_raw_fd();
    // SAFETY: `fresh` is an open directory that nothing else owns.
    let stream = unsafe { libc::fdopendir(fresh) };
    if stream.is_null() {
        let e = errno();
        drop(own(fresh));
        return Err(e);
    }
    let mut names = Vec::new();
    let result = loop {
        clear_errno();
        // SAFETY: `stream` is open until closedir below.
        let entry = unsafe { libc::readdir(stream) };
        if entry.is_null() {
            let e = errno();
            break if e == 0 { Ok(()) } else { Err(e) };
        }
        // SAFETY: d_name is NUL-terminated within the entry.
        let name = unsafe { std::ffi::CStr::from_ptr((*entry).d_name.as_ptr()) }.to_bytes();
        if name != b"." && name != b".." {
            names.push(name.to_vec());
        }
    };
    // SAFETY: closes the stream and its descriptor exactly once.
    unsafe { libc::closedir(stream) };
    result.map(|()| names)
}

pub(crate) fn read(fd: &OwnedFd, buf: &mut [u8]) -> Res<usize> {
    loop {
        // SAFETY: writes at most buf.len() bytes into buf.
        let n = unsafe { libc::read(fd.as_raw_fd(), buf.as_mut_ptr().cast(), buf.len()) };
        if n >= 0 {
            return Ok(n as usize);
        }
        match errno() {
            libc::EINTR => continue,
            e => return Err(e),
        }
    }
}

/// Writes everything, continuing after short writes.
pub(crate) fn write_all(fd: &OwnedFd, mut data: &[u8]) -> Res<()> {
    while !data.is_empty() {
        // SAFETY: reads at most data.len() bytes from data.
        let n = unsafe { libc::write(fd.as_raw_fd(), data.as_ptr().cast(), data.len()) };
        if n > 0 {
            data = &data[n as usize..];
        } else if n == 0 {
            return Err(libc::EIO);
        } else {
            match errno() {
                libc::EINTR => continue,
                e => return Err(e),
            }
        }
    }
    Ok(())
}

pub(crate) fn fsync(fd: &OwnedFd) -> Res<()> {
    #[cfg(test)]
    {
        use crate::faults::{take, Fault};
        let is_dir = kind_of(&fstat(fd)?) == libc::S_IFDIR;
        if take(if is_dir { Fault::DirFsync } else { Fault::FileFsync }) {
            return Err(libc::EIO);
        }
    }
    // SAFETY: valid descriptor.
    check(unsafe { libc::fsync(fd.as_raw_fd()) }).map(drop)
}

/// Closes and reports the error, which dropping an OwnedFd would swallow.
pub(crate) fn close(fd: OwnedFd) -> Res<()> {
    // SAFETY: ownership is given up, so it is closed once. EINTR is not retried: the descriptor
    // is already released on Linux.
    check(unsafe { libc::close(fd.into_raw_fd()) }).map(drop)
}

#[allow(clippy::unnecessary_cast)]
pub(crate) fn free_space(fd: &OwnedFd) -> Res<u64> {
    #[cfg(test)]
    if crate::faults::take(crate::faults::Fault::NoSpace) {
        return Ok(0);
    }
    // SAFETY: statvfs is plain data.
    let mut st: libc::statvfs = unsafe { std::mem::zeroed() };
    // SAFETY: valid descriptor and output pointer.
    check(unsafe { libc::fstatvfs(fd.as_raw_fd(), &mut st) })?;
    Ok((st.f_bavail as u64).saturating_mul(st.f_frsize as u64))
}

pub(crate) fn set_mtime(fd: &OwnedFd, (seconds, nanos): (i64, i64)) -> Res<()> {
    // SAFETY: timespec is plain data.
    let mut times: [libc::timespec; 2] = unsafe { std::mem::zeroed() };
    times[0].tv_nsec = libc::UTIME_OMIT as _;
    times[1].tv_sec = seconds as _;
    times[1].tv_nsec = nanos as _;
    // SAFETY: valid descriptor and a two-element array.
    check(unsafe { libc::futimens(fd.as_raw_fd(), times.as_ptr()) }).map(drop)
}

/// A ZIP's date and time, which are in local time, as seconds since 1970; 0 if unset.
pub(crate) fn from_dos(date: u16, time: u16) -> i64 {
    if date == 0 {
        return 0;
    }
    // SAFETY: tm is plain data.
    let mut tm: libc::tm = unsafe { std::mem::zeroed() };
    tm.tm_year = i32::from(date >> 9) + 80;
    tm.tm_mon = i32::from((date >> 5) & 15) - 1;
    tm.tm_mday = i32::from(date & 31);
    tm.tm_hour = i32::from(time >> 11);
    tm.tm_min = i32::from((time >> 5) & 63);
    tm.tm_sec = i32::from(time & 31) * 2;
    tm.tm_isdst = -1;
    // SAFETY: a filled tm.
    #[allow(clippy::unnecessary_cast)]
    let at = unsafe { libc::mktime(&mut tm) } as i64;
    at.max(0)
}

/// (date, time) as a ZIP writes them. It starts at 1980.
pub(crate) fn to_dos(seconds: i64) -> (u16, u16) {
    let at = seconds as libc::time_t;
    // SAFETY: tm is plain data.
    let mut tm: libc::tm = unsafe { std::mem::zeroed() };
    // SAFETY: valid pointers.
    if unsafe { libc::localtime_r(&at, &mut tm) }.is_null() || tm.tm_year < 80 {
        return (33, 0);
    }
    let date = ((tm.tm_year - 80).min(127) << 9) | ((tm.tm_mon + 1) << 5) | tm.tm_mday;
    let time = (tm.tm_hour << 11) | (tm.tm_min << 5) | (tm.tm_sec.min(59) / 2);
    (date as u16, time as u16)
}
