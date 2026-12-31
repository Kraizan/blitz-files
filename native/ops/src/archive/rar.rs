//! RAR 4 and 5, over the `rars` crate. A RAR can be split into volumes, all of which are needed,
//! and in a solid one each file needs those before it.

use super::packed::{Entry, Index, Sink, MAX_DICTIONARY};
use super::read::{self, Kind};
use super::{names, Why, E_DAMAGED, E_MEMORY, E_PASSWORD, E_TOO_MANY, E_UNSUPPORTED, E_VOLUME, E_WRONG_PASSWORD};
use rars::extract_engine::{walk_selected_volumes, walk_volumes, VolumeSet};
use rars::{
    Archive, ArchiveFamily, ArchiveMember, ArchiveReadOptions, ArchiveReader, AttrSource, ErrorKind,
    ExtractionDecision, ExtractionErrorAction, VolumeMembers,
};
use std::cell::Cell;
use std::collections::HashSet;
use std::fs::File;
use std::io::{self, Write};
use std::os::unix::ffi::OsStrExt;
use std::path::{Path, PathBuf};
use std::sync::mpsc::{sync_channel, SyncSender};

/// More volumes than anyone splits into; each stays open.
const MAX_VOLUMES: usize = 1000;
/// Headers, with what a large archive needs and no more.
const MAX_HEADERS: u64 = 1_100_000;
const MAX_HEADER_BYTES: u64 = 128 << 20;
/// Pieces on their way from the decoder to storage.
const IN_FLIGHT: usize = 8;

pub(super) struct Set {
    volumes: Vec<Archive>,
    solid: bool,
}

pub(super) fn starts(start: &[u8]) -> bool {
    start.starts_with(b"Rar!\x1a\x07") || start.starts_with(b"RE~^")
}

// No cap on the decoder's whole workspace: counting it made solid archives three times as slow.
// The dictionary, what takes the memory, has its own.
fn options<'a>(password: Option<&'a [u8]>) -> ArchiveReadOptions<'a> {
    // Without the crate's `parallel` feature it decodes on the calling thread alone.
    ArchiveReadOptions::with_optional_password(password)
        .with_max_header_count(MAX_HEADERS)
        .with_max_header_bytes(MAX_HEADER_BYTES)
        .with_max_rar50_dictionary_bytes(MAX_DICTIONARY)
}

/// `secret`: what was read was encrypted with the password given, so a failure may be its.
fn code(error: &rars::Error, secret: bool) -> i32 {
    use rars::Error as E;
    match error.root_cause() {
        E::MissingVolume | E::VolumeOutOfOrder => E_VOLUME,
        E::Rar50DictionaryLimitExceeded { .. } => E_MEMORY,
        E::HeaderCountLimitExceeded { .. } | E::HeaderBytesLimitExceeded { .. } => E_TOO_MANY,
        E::Rar3VmProgramRefused => E_UNSUPPORTED,
        root => match root.kind() {
            ErrorKind::PasswordRequired => E_PASSWORD,
            ErrorKind::BadPassword => E_WRONG_PASSWORD,
            ErrorKind::UnsupportedFeature | ErrorKind::UnsupportedFormat => E_UNSUPPORTED,
            ErrorKind::ResourceLimit => E_MEMORY,
            _ if secret => E_WRONG_PASSWORD,
            _ => E_DAMAGED,
        },
    }
}

fn path_of(bytes: &[u8]) -> &Path {
    Path::new(std::ffi::OsStr::from_bytes(bytes))
}

/// One volume, opened as a ZIP is: never through a link.
fn volume(file: File, password: Option<&[u8]>) -> Result<Archive, i32> {
    // The reader itself tells a wrong password where the list is locked with it.
    ArchiveReader::read_reader_with_options(file, options(password)).map_err(|e| code(&e, false))
}

fn open(path: &Path, password: Option<&[u8]>) -> Result<Archive, i32> {
    volume(read::open_file(path.as_os_str().as_bytes())?, password)
}

/// The first volume's path for a later "name.partN.rar", whatever width N is written in.
fn first_part(path: &[u8]) -> Option<(PathBuf, Vec<u8>)> {
    let stem = path.len().checked_sub(4).filter(|&at| path[at..].eq_ignore_ascii_case(b".rar"))?;
    let digits = path[..stem].iter().rev().take_while(|b| b.is_ascii_digit()).count();
    let before = stem - digits;
    if digits == 0 || !path[..before].to_ascii_lowercase().ends_with(b".part") {
        return None;
    }
    let first = [&path[..before], format!("{:0digits$}", 1).as_bytes(), &path[stem..]].concat();
    let name = first.rsplit(|&b| b == b'/').next()?.to_vec();
    Some((path_of(&first).to_path_buf(), name))
}

fn next_exists(volumes: &[Archive]) -> Option<bool> {
    let last = volumes.last()?;
    // RAR 1.5 to 4 may have no end record to say it: a file cut off says it too.
    last.has_next_volume().or_else(|| last.members().last().map(|m| m.meta.is_split_after))
}

/// The set that `path` belongs to, or the name of the part that is missing.
fn volumes(
    file: File, path: &[u8], password: Option<&[u8]>,
) -> Result<Vec<Archive>, (i32, Vec<u8>)> {
    let failed = |e| (e, Vec::new());
    let mut first = volume(file, password).map_err(failed)?;
    let mut path = path_of(path).to_path_buf();
    if first.is_volume() && first.is_first_volume() == Some(false) {
        let Some((start, name)) = first_part(path.as_os_str().as_bytes()) else {
            return Err((E_VOLUME, Vec::new()));
        };
        first = open(&start, password)
            .map_err(|e| if e == libc::ENOENT { (E_VOLUME, name) } else { failed(e) })?;
        path = start;
    }
    let mut set = vec![first];
    while set[0].is_volume() && next_exists(&set) != Some(false) {
        if set.len() >= MAX_VOLUMES {
            return Err(failed(E_TOO_MANY));
        }
        let Some(next) = set[0].volume_path(&path, set.len()) else { break };
        match open(&next, password) {
            Ok(volume) => set.push(volume),
            Err(libc::ENOENT) => {
                let name = next.file_name().map(|n| n.as_bytes().to_vec()).unwrap_or_default();
                return Err((E_VOLUME, name));
            }
            Err(e) => return Err(failed(e)),
        }
    }
    Ok(set)
}

/// The name of the part that a set is missing, if it is.
pub(super) fn missing_part(path: &[u8], password: Option<&[u8]>) -> Option<Vec<u8>> {
    let file = read::open_file(path).ok()?;
    volumes(file, path, password).err().map(|(_, name)| name).filter(|name| !name.is_empty())
}

fn entry(member: &ArchiveMember, headers_locked: bool) -> Entry {
    let meta = &member.meta;
    let mut name = member.decoded_name(None).map_or_else(|_| meta.name.clone(), |n| n.into_owned());
    let attributes = meta.attr_source();
    // RAR 4 and older part a path with a backslash, wherever they were made.
    if meta.family != ArchiveFamily::Rar50Plus {
        name.iter_mut().filter(|b| **b == b'\\').for_each(|b| *b = b'/');
    }
    let mode = if attributes == AttrSource::Unix { meta.file_attr & 0o170_000 } else { 0 };
    let kind = match mode {
        _ if meta.is_redirection => Kind::Link,
        0o120_000 => Kind::Link,
        _ if meta.is_directory => Kind::Folder,
        0 | 0o040_000 | 0o100_000 => Kind::File,
        _ => Kind::Special,
    };
    Entry {
        name: names::decode(&name),
        kind,
        size: meta.unpacked_size,
        mtime: meta.modification_time().map_or(0, |t| t.unix_seconds()),
        locked: meta.is_encrypted || headers_locked,
    }
}

enum Message {
    Begin(usize),
    Data(Vec<u8>),
    End(Result<(), Why>),
}

/// What the decoder writes a file into: it goes on to the [`Sink`], on the calling thread.
struct Pipe {
    to: SyncSender<Message>,
    /// Whether this file is taken, or only decoded for those after it.
    taken: bool,
}

fn send(to: &SyncSender<Message>, message: Message) -> io::Result<()> {
    // Nobody listening: the work was stopped.
    to.send(message).map_err(|_| io::ErrorKind::BrokenPipe.into())
}

impl Write for Pipe {
    fn write(&mut self, data: &[u8]) -> io::Result<usize> {
        if self.taken {
            send(&self.to, Message::Data(data.to_vec()))?;
        }
        Ok(data.len())
    }

    /// Called once, after the file's checksum has been found to hold.
    fn flush(&mut self) -> io::Result<()> {
        if self.taken {
            send(&self.to, Message::End(Ok(())))?;
            self.taken = false;
        }
        Ok(())
    }
}

impl Set {
    pub(super) fn open(
        file: File, path: &[u8], password: Option<&[u8]>, index: &mut Index,
    ) -> Result<Set, i32> {
        let volumes = volumes(file, path, password).map_err(|(e, _)| e)?;
        let locked = volumes[0].has_encrypted_headers();
        let members: Vec<ArchiveMember> = if volumes.len() == 1 {
            volumes[0].members().take(names::MAX_NODES + 1).collect()
        } else {
            let mut all = VolumeMembers::new();
            for volume in &volumes {
                all.push(volume).map_err(|e| code(&e, false))?;
            }
            all.finish().map_err(|e| code(&e, false))?
        };
        let solid = volumes.iter().any(Archive::is_solid);
        for member in &members {
            index.add(entry(member, locked))?;
        }
        Ok(Set { volumes, solid })
    }

    pub(super) fn decoded(&self, index: &Index, want: &[bool]) -> Vec<bool> {
        let mut all = want.to_vec();
        if let Some(last) = want.iter().rposition(|&w| w).filter(|_| self.solid) {
            for (i, entry) in index.entries[..last].iter().enumerate() {
                all[i] |= entry.kind == Kind::File;
            }
        }
        all
    }

    pub(super) fn unpack(
        &mut self, index: &Index, want: &[bool], password: Option<&[u8]>, sink: &mut dyn Sink,
    ) -> Result<(), i32> {
        if !want.contains(&true) {
            return Ok(());
        }
        let decode = self.decoded(index, want);
        let (volumes, solid) = (&self.volumes, self.solid);
        // The entry now being decoded, for what a failure means.
        let locked = |i: usize| index.entries.get(i).is_some_and(|e| e.locked);
        std::thread::scope(|scope| {
            let (to, from) = sync_channel(IN_FLIGHT);
            let decoder = std::thread::Builder::new()
                .name("blitz-rar".into())
                .spawn_scoped(scope, move || decode_all(volumes, solid, &decode, password, to))
                .map_err(|_| libc::EAGAIN)?;
            let mut open = None;
            let mut stopped = None;
            for message in &from {
                let taken = match message {
                    Message::Begin(i) => {
                        // A file that never ended had failed.
                        let before = open.replace(i).map_or(Ok(()), |_| sink.end(Err(Why::Damaged)));
                        before.and_then(|()| sink.begin(i))
                    }
                    Message::Data(data) => sink.data(&data),
                    Message::End(result) => open.take().map_or(Ok(()), |_| sink.end(result)),
                };
                if let Err(e) = taken {
                    stopped = Some(e);
                    break;
                }
            }
            // The decoder stops at its next write.
            drop(from);
            let ran = decoder.join().unwrap_or(Err((rars::Error::InvalidHeader("panic"), 0)));
            if let Some(e) = stopped {
                return Err(e);
            }
            if open.is_some() {
                sink.end(Err(Why::Damaged))?;
            }
            ran.map_err(|(error, at)| code(&error, locked(at)))
        })
    }
}

/// On its own thread. The error, and the entry it was met at.
fn decode_all(
    volumes: &[Archive], solid: bool, decode: &[bool], password: Option<&[u8]>,
    to: SyncSender<Message>,
) -> Result<(), (rars::Error, usize)> {
    let last = decode.iter().rposition(|&w| w).unwrap_or(0);
    let at = Cell::new(0);
    let done = Cell::new(false);
    let pipe = |i: usize| -> rars::Result<Box<dyn Write>> {
        at.set(i);
        let taken = decode.get(i) == Some(&true);
        if taken {
            send(&to, Message::Begin(i))?;
        }
        Ok(Box::new(Pipe { to: to.clone(), taken }))
    };
    let read = options(password);
    let ran = if let [archive] = volumes {
        let mut next = 0;
        let mut broken = None;
        let ran = archive.extract_with_control_and_errors(
            read,
            |member| {
                let i = next;
                next += 1;
                if i > last {
                    done.set(true);
                    return Ok(ExtractionDecision::Stop);
                }
                let meta = &member.meta;
                if meta.is_directory || meta.is_redirection || !(solid || decode.get(i) == Some(&true)) {
                    return Ok(ExtractionDecision::Skip);
                }
                pipe(i).map(ExtractionDecision::Extract)
            },
            // Without solid data a damaged file leaves the others whole.
            |_, error| {
                let error = code(error, false);
                if !matches!(error, E_DAMAGED | E_UNSUPPORTED) {
                    return Ok(ExtractionErrorAction::Abort);
                }
                broken = Some(error);
                send(&to, Message::End(Err(Why::Damaged)))?;
                Ok(ExtractionErrorAction::Continue)
            },
        );
        ran.map(drop)
    } else {
        let mut open = |i: usize, _: &rars::ExtractedEntryMeta| {
            if i > last {
                done.set(true);
                return Err(rars::Error::Cancelled);
            }
            pipe(i)
        };
        let mut link = |_: &rars::ExtractedEntryMeta, _: rars::ExtractedLink<'_>| Ok(());
        if solid {
            walk_volumes(VolumeSet::Opened(volumes), read, &mut open, &mut link)
        } else {
            let chosen: HashSet<usize> = (0..decode.len()).filter(|&i| decode[i]).collect();
            walk_selected_volumes(VolumeSet::Opened(volumes), read, &chosen, &mut open, &mut link)
        }
    };
    match ran {
        Err(_) if done.get() => Ok(()),
        other => other.map_err(|e| (e, at.get())),
    }
}
