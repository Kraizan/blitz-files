//! RAR and 7z. Their data can't be read an entry at a time as a ZIP's can: it comes as one stream
//! per archive or block, in the archive's order. So the reader drives, and hands each file's bytes
//! to a [`Sink`]. Names go through the same tree and rules as a ZIP's.

use super::names::{self, Tree, MAX_NODES};
use super::read::Kind;
use super::{rar, sevenz, Why, E_PASSWORD, E_TOO_MANY};
use std::fs::File;

/// The most a RAR or 7z dictionary may be: decoding needs this much memory at once, and the
/// header can ask for gigabytes.
pub(super) const MAX_DICTIONARY: u64 = 256 << 20;

pub(super) struct Entry {
    /// UTF-8 where the archive's own name is, as ZIP's.
    pub(super) name: Vec<u8>,
    pub(super) kind: Kind,
    pub(super) size: u64,
    /// Seconds since 1970, or 0.
    pub(super) mtime: i64,
    /// A password is needed to read it.
    pub(super) locked: bool,
}

/// The entries, by their place in the archive, and the tree of those that may come out.
pub(super) struct Index {
    pub(super) entries: Vec<Entry>,
    pub(super) tree: Tree,
    pub(super) rejected: Vec<(usize, Why)>,
}

impl Index {
    pub(super) fn new() -> Index {
        Index { entries: Vec::new(), tree: Tree::new(), rejected: Vec::new() }
    }

    /// The rules of `read::Archive::add`: every entry is kept, only the safe ones are in the tree.
    pub(super) fn add(&mut self, entry: Entry) -> Result<(), i32> {
        let i = self.entries.len();
        if i >= MAX_NODES {
            return Err(E_TOO_MANY);
        }
        match (names::components(&entry.name), entry.kind) {
            (None, _) => self.rejected.push((i, Why::Unsafe)),
            (_, Kind::Link) => self.rejected.push((i, Why::Link)),
            (_, Kind::Special) => self.rejected.push((i, Why::Special)),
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

/// Where a reader puts what it decodes. For each file that it decodes: `begin`, `data` as often
/// as it comes, and `end`. An error from any of them stops the reader, which returns it.
pub(super) trait Sink {
    fn begin(&mut self, entry: usize) -> Result<(), i32>;
    fn data(&mut self, data: &[u8]) -> Result<(), i32>;
    /// `Ok` only after the whole file has arrived and its checksum holds.
    fn end(&mut self, result: Result<(), Why>) -> Result<(), i32>;
}

enum Reader {
    Rar(rar::Set),
    SevenZ(Box<sevenz::Set>),
}

pub(super) struct Archive {
    pub(super) index: Index,
    reader: Reader,
}

/// Which of the two, going by how the file starts, or by its name for a RAR that extracts itself.
pub(super) fn is_packed(file: &File, path: &[u8]) -> bool {
    use std::os::unix::fs::FileExt;
    let mut start = [0; 6];
    file.read_exact_at(&mut start, 0).is_ok() && (sevenz::starts(&start) || rar::starts(&start))
        || ends_with(path, b".rar")
}

pub(super) fn ends_with(path: &[u8], end: &[u8]) -> bool {
    path.len() > end.len() && path[path.len() - end.len()..].eq_ignore_ascii_case(end)
}

impl Archive {
    pub(super) fn open(file: File, path: &[u8], password: Option<&[u8]>) -> Result<Archive, i32> {
        use std::os::unix::fs::FileExt;
        let mut start = [0; 6];
        let seven = file.read_exact_at(&mut start, 0).is_ok() && sevenz::starts(&start);
        let mut index = Index::new();
        let reader = if seven {
            Reader::SevenZ(Box::new(sevenz::Set::open(file, password, &mut index)?))
        } else {
            Reader::Rar(rar::Set::open(file, path, password, &mut index)?)
        };
        Ok(Archive { index, reader })
    }

    /// The files that have to be decoded to get those `want`ed: in a solid archive or block,
    /// also the ones before them.
    pub(super) fn decoded(&self, want: &[bool]) -> Vec<bool> {
        match &self.reader {
            Reader::Rar(set) => set.decoded(&self.index, want),
            Reader::SevenZ(set) => set.decoded(&self.index, want),
        }
    }

    /// Decodes what [`Archive::decoded`] names, in the archive's order.
    pub(super) fn unpack(
        &mut self, want: &[bool], password: Option<&[u8]>, sink: &mut dyn Sink,
    ) -> Result<(), i32> {
        let needs = self.index.entries.iter().zip(want).any(|(e, &w)| w && e.locked);
        if needs && password.is_none() {
            return Err(E_PASSWORD);
        }
        match &mut self.reader {
            Reader::Rar(set) => set.unpack(&self.index, want, password, sink),
            Reader::SevenZ(set) => set.unpack(&self.index, want, password, sink),
        }
    }
}
