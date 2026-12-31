//! 7z, over the `sevenz-rust2` crate. The archive is a row of blocks, each one compressed stream
//! that holds one file or, in a solid archive, many.

use super::packed::{Entry, Index, Sink, MAX_DICTIONARY};
use super::read::Kind;
use super::{names, Why, E_DAMAGED, E_MEMORY, E_PASSWORD, E_TOO_MANY, E_UNSUPPORTED, E_WRONG_PASSWORD};
use sevenz_rust2::{Archive, ArchiveEntry, BlockDecoder, Error, Password};
use std::fs::File;
use std::io::Read;
use std::time::{SystemTime, UNIX_EPOCH};

/// The reader's own limit, in KiB: the dictionary and what a decoder needs beside it.
const MEMORY_KB: usize = ((MAX_DICTIONARY + (16 << 20)) >> 10) as usize;
const BUFFER: usize = 256 * 1024;
/// Windows attributes with this bit carry a Unix mode in their upper half.
const UNIX_MODE: u32 = 0x8000;

pub(super) struct Set {
    file: File,
    archive: Archive,
    /// For each block, the entries in it that have data.
    blocks: Vec<Vec<usize>>,
}

pub(super) fn starts(start: &[u8]) -> bool {
    start.starts_with(b"7z\xbc\xaf\x27\x1c")
}

fn password_of(password: Option<&[u8]>) -> Password {
    password.map_or_else(Password::empty, |p| Password::from(String::from_utf8_lossy(p).as_ref()))
}

/// `secret`: the data read was encrypted with the password given, so a failure may be its.
fn code(error: &Error, secret: bool) -> i32 {
    match error {
        Error::PasswordRequired => E_PASSWORD,
        Error::MaybeBadPassword(_) => E_WRONG_PASSWORD,
        Error::MaxMemLimited { .. } => E_MEMORY,
        Error::UnsupportedCompressionMethod(_)
        | Error::Unsupported(_)
        | Error::UnsupportedVersion { .. }
        | Error::ExternalUnsupported => E_UNSUPPORTED,
        Error::EntryLimitExceeded { .. } => E_TOO_MANY,
        Error::Io(e, _) if e.raw_os_error().is_some() => e.raw_os_error().unwrap_or(libc::EIO),
        _ if secret => E_WRONG_PASSWORD,
        _ => E_DAMAGED,
    }
}

fn entry(file: &ArchiveEntry, locked: bool) -> Entry {
    let mode = if file.has_windows_attributes && file.windows_attributes & UNIX_MODE != 0 {
        (file.windows_attributes >> 16) & 0o170_000
    } else {
        0
    };
    let kind = match mode {
        _ if file.is_anti_item => Kind::Special,
        0o120_000 => Kind::Link,
        _ if file.is_directory => Kind::Folder,
        0 | 0o040_000 | 0o100_000 => Kind::File,
        _ => Kind::Special,
    };
    let mtime = if file.has_last_modified_date {
        SystemTime::from(file.last_modified_date).duration_since(UNIX_EPOCH).map_or(0, |d| d.as_secs() as i64)
    } else {
        0
    };
    Entry { name: names::decode(file.name.as_bytes()), kind, size: file.size, mtime, locked }
}

impl Set {
    pub(super) fn open(
        mut file: File, password: Option<&[u8]>, index: &mut Index,
    ) -> Result<Set, i32> {
        let key = password_of(password);
        // Tried without the password first: a damaged archive whose list isn't locked must not
        // be taken for a wrong password.
        let archive = match Archive::read_with_memory_limit(&mut file, &Password::empty(), MEMORY_KB) {
            Err(Error::PasswordRequired) if password.is_some() => {
                Archive::read_with_memory_limit(&mut file, &key, MEMORY_KB).map_err(|e| code(&e, true))
            }
            read => read.map_err(|e| code(&e, false)),
        }?;
        for (i, listed) in archive.files.iter().enumerate() {
            index.add(entry(listed, archive.is_file_encrypted(i)))?;
        }
        let first = archive.files.as_ptr() as usize;
        let blocks = (0..archive.blocks.len())
            .map(|block| {
                BlockDecoder::new(1, block, &archive, &key, &mut file)
                    .entries()
                    .iter()
                    .filter(|e| e.has_stream)
                    .map(|e| (std::ptr::from_ref(e) as usize - first) / size_of::<ArchiveEntry>())
                    .collect()
            })
            .collect();
        Ok(Set { file, archive, blocks })
    }

    pub(super) fn decoded(&self, index: &Index, want: &[bool]) -> Vec<bool> {
        let mut all = want.to_vec();
        for block in &self.blocks {
            if let Some(last) = block.iter().rposition(|&i| want[i]) {
                for &i in &block[..last] {
                    all[i] = index.entries[i].kind == Kind::File;
                }
            }
        }
        all
    }

    pub(super) fn unpack(
        &mut self, index: &Index, want: &[bool], password: Option<&[u8]>, sink: &mut dyn Sink,
    ) -> Result<(), i32> {
        let decode = self.decoded(index, want);
        // Files without data.
        for (i, file) in self.archive.files.iter().enumerate() {
            if want[i] && !file.has_stream {
                sink.begin(i)?;
                sink.end(Ok(()))?;
            }
        }
        let key = password_of(password);
        let first = self.archive.files.as_ptr() as usize;
        let mut buffer = vec![0; BUFFER];
        // A block that can't be decoded doesn't stop the others.
        let mut failed = None;
        for (block, members) in self.blocks.iter().enumerate() {
            let Some(last) = members.iter().copied().rfind(|&i| want[i]) else { continue };
            let secret = self.archive.is_file_encrypted(last);
            let mut stopped = None;
            let mut open = false;
            let decoder = BlockDecoder::new_with_memory_limit(
                1, MEMORY_KB, block, &self.archive, &key, &mut self.file,
            );
            let ran = decoder.for_each_entries(&mut |listed: &ArchiveEntry, reader: &mut dyn Read| {
                if !listed.has_stream {
                    return Ok(true);
                }
                let i = (std::ptr::from_ref(listed) as usize - first) / size_of::<ArchiveEntry>();
                if decode[i] {
                    if let Err(e) = sink.begin(i) {
                        stopped = Some(e);
                        return Ok(false);
                    }
                    open = true;
                }
                loop {
                    // The checksum is checked as the end is reached.
                    let n = reader.read(&mut buffer)?;
                    if n == 0 {
                        break;
                    }
                    let taken = if decode[i] { sink.data(&buffer[..n]) } else { Ok(()) };
                    if let Err(e) = taken {
                        stopped = Some(e);
                        return Ok(false);
                    }
                }
                if decode[i] {
                    open = false;
                    if let Err(e) = sink.end(Ok(())) {
                        stopped = Some(e);
                        return Ok(false);
                    }
                }
                Ok(i != last)
            });
            if let Some(e) = stopped {
                return Err(e);
            }
            if let Err(error) = ran {
                if open {
                    sink.end(Err(Why::Damaged))?;
                }
                let error = code(&error, secret);
                if !matches!(error, E_DAMAGED | E_UNSUPPORTED) {
                    return Err(error);
                }
                failed = Some(error);
            }
        }
        failed.map_or(Ok(()), Err)
    }
}
