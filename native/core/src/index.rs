//! Whole-storage name index: parallel walk, cache file, and search.

mod similar;
mod stated;

pub use similar::{explains, ranges, ExtraSource, Extras, Similar};
pub(crate) use similar::{kinds, plain, typos, Word};
pub use stated::{count_stated, search_stated, Bounds, Order, Part, Search, StatCache};

use crate::list::{scan_dir, Entries, SCAN_BUFFER};
use crate::packed::{self, EntryType, Reader};
use crate::pool;
use crate::sort::fold_into;
use memchr::memmem::Finder;
use std::collections::{BinaryHeap, HashMap};
use std::ffi::OsStr;
use std::os::unix::ffi::OsStrExt;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Condvar, Mutex, OnceLock};

const MAGIC: &[u8; 8] = b"BLITZIX3";
/// Parent of the entries directly under the root.
const ROOT: u32 = u32::MAX;
/// Ends every folded name. It can't occur in a filename, so a scan over the whole arena can't
/// match across two names.
const SEP: u8 = b'/';
const MAX_WORDS: usize = 16;
/// Below this many entries a single thread is faster than waking more.
const PARALLEL_MIN: usize = 60_000;

/// Flat arrays, one slot per entry. A folder's children are contiguous and follow the folder.
/// Entries under the root come first, then `parent` never decreases.
#[derive(Default)]
pub struct Index {
    root: Vec<u8>,
    names: Vec<u8>,
    name_off: Vec<u32>,
    folded: Vec<u8>,
    folded_off: Vec<u32>,
    parent: Vec<u32>,
    kind: Vec<u8>,
    /// For searches with typos. Not saved.
    loose: OnceLock<similar::Loose>,
}

/// One folder's contents as read by a walker thread.
#[derive(Default)]
struct Scan {
    names: Vec<u8>,
    ends: Vec<u32>,
    kinds: Vec<u8>,
    /// Scan slot of each subfolder, in entry order.
    subdirs: Vec<u32>,
}

struct Queue {
    work: Vec<(u32, Vec<u8>)>,
    /// Folders queued or being read. The walk is finished when this reaches zero.
    pending: usize,
    next_slot: u32,
    /// First unexpected error, if any. Walkers stop once it is set.
    error: i32,
}

impl Index {
    fn new(root: &[u8]) -> Self {
        Index { root: root.to_vec(), name_off: vec![0], folded_off: vec![0], ..Default::default() }
    }

    pub fn len(&self) -> usize {
        self.kind.len()
    }

    pub fn is_empty(&self) -> bool {
        self.kind.is_empty()
    }

    /// Whether `other` holds the same entries, as two walks of unchanged storage do.
    pub fn same(&self, other: &Index) -> bool {
        self.root == other.root && self.kind == other.kind && self.name_off == other.name_off
            && self.names == other.names && self.parent == other.parent
    }

    fn push(&mut self, name: &[u8], kind: u8, parent: u32) {
        self.names.extend_from_slice(name);
        self.name_off.push(self.names.len() as u32);
        fold_into(name, &mut self.folded);
        self.folded.push(SEP);
        self.folded_off.push(self.folded.len() as u32);
        self.kind.push(kind);
        self.parent.push(parent);
    }

    /// Walks `root` without following symlinks. Unreadable folders are indexed as empty.
    pub fn build(root: &[u8], threads: usize) -> Result<Index, i32> {
        let android = [root, b"/Android"].concat();
        let mut buf = vec![0u8; SCAN_BUFFER];
        let mut first = Entries::default();
        // Only the root can hold the bin. Storage ignores letter case.
        let first = read_folder(root, &android, &[crate::BIN_NAME, crate::OLD_BIN_NAME], &mut buf, &mut first)?;
        let queue = Mutex::new(Queue { work: Vec::new(), pending: 0, next_slot: 1, error: 0 });
        let ready = Condvar::new();
        let first = enqueue(&queue, &ready, root, first);

        let mut scans: Vec<(u32, Scan)> = vec![(0, first)];
        std::thread::scope(|scope| {
            let walkers: Vec<_> = (0..threads.clamp(1, 16))
                .map(|_| scope.spawn(|| walk(&queue, &ready, &android)))
                .collect();
            for walker in walkers {
                match walker.join() {
                    Ok(done) => scans.extend(done),
                    Err(_) => fail(&queue, &ready, libc::EIO),
                }
            }
        });
        let err = lock(&queue).error;
        if err != 0 {
            return Err(err);
        }
        scans.sort_unstable_by_key(|(slot, _)| *slot);

        // Breadth-first, so parents get lower ids and siblings stay together.
        let mut index = Index::new(root);
        let mut order = std::collections::VecDeque::from([(0u32, ROOT)]);
        while let Some((slot, parent)) = order.pop_front() {
            let at = scans.binary_search_by_key(&slot, |(s, _)| *s).map_err(|_| libc::EIO)?;
            let scan = std::mem::take(&mut scans[at].1);
            let (mut start, mut subdirs) = (0usize, scan.subdirs.iter());
            for (&end, &kind) in scan.ends.iter().zip(&scan.kinds) {
                if kind == EntryType::Directory as u8 {
                    if let Some(&child) = subdirs.next() {
                        order.push_back((child, index.len() as u32));
                    }
                }
                index.push(&scan.names[start..end as usize], kind, parent);
                start = end as usize;
            }
            if index.folded.len() > i32::MAX as usize || index.names.len() > i32::MAX as usize {
                return Err(libc::EOVERFLOW);
            }
        }
        Ok(index)
    }

    /// Writes to a temporary file next to `file`, then renames it into place.
    pub fn save(&self, file: &[u8]) -> Result<(), i32> {
        use std::io::Write;
        let mut out = Vec::with_capacity(
            64 + self.root.len() + self.names.len() + self.folded.len() + self.len() * 13,
        );
        out.extend_from_slice(MAGIC);
        for n in [self.root.len(), self.len(), self.names.len(), self.folded.len()] {
            out.extend_from_slice(&(n as u32).to_le_bytes());
        }
        out.extend_from_slice(&self.root);
        for array in [&self.name_off, &self.folded_off, &self.parent] {
            out.extend(array.iter().flat_map(|v| v.to_le_bytes()));
        }
        out.extend_from_slice(&self.kind);
        out.extend_from_slice(&self.names);
        out.extend_from_slice(&self.folded);

        // Blitz's two processes may save at once.
        let temp = [file, format!(".tmp{}", std::process::id()).as_bytes()].concat();
        let (temp, file) = (OsStr::from_bytes(&temp), OsStr::from_bytes(file));
        let write = || -> std::io::Result<()> {
            let mut f = std::fs::File::create(temp)?;
            f.write_all(&out)?;
            f.sync_all()?;
            std::fs::rename(temp, file)
        };
        write().map_err(|e| e.raw_os_error().unwrap_or(libc::EIO))
    }

    /// Loads a cache file, rejecting anything inconsistent.
    pub fn load(file: &[u8], root: &[u8]) -> Result<Index, i32> {
        let data = std::fs::read(OsStr::from_bytes(file))
            .map_err(|e| e.raw_os_error().unwrap_or(libc::EIO))?;
        parse(&data).filter(|index| index.root == root).ok_or(libc::EINVAL)
    }

    fn name(&self, i: usize) -> &[u8] {
        &self.names[self.name_off[i] as usize..self.name_off[i + 1] as usize]
    }

    fn folded_name(&self, i: usize) -> &[u8] {
        &self.folded[self.folded_off[i] as usize..self.folded_off[i + 1] as usize - 1]
    }

    fn path(&self, id: u32) -> Vec<u8> {
        let mut chain = Vec::new();
        let mut at = id;
        while at != ROOT {
            chain.push(at as usize);
            at = self.parent[at as usize];
        }
        let mut path = self.root.clone();
        for i in chain.into_iter().rev() {
            path.push(b'/');
            path.extend_from_slice(self.name(i));
        }
        path
    }

    /// Full paths of the best matches. Every word must occur in the entry's name or in a folder
    /// above it, in any order, and at least one in its own name.
    pub fn search(&self, query: &[u8], limit: usize, cancel: &AtomicBool) -> Vec<u8> {
        self.run(query, limit, cancel, |_| true)
    }

    /// [`Index::search`] among the entries `filter` keeps, so that `limit` counts only those.
    /// Nothing without words: [`search_stated`] lists the newest.
    pub fn search_filtered(
        &self, query: &[u8], limit: usize, filter: &Filter, cancel: &AtomicBool,
    ) -> Vec<u8> {
        self.run(query, limit, cancel, self.allow(filter))
    }

    /// Whether entry `i` passes `filter`.
    fn allow<'a>(&'a self, filter: &'a Filter) -> impl Fn(usize) -> bool + Sync + 'a {
        let within = (!filter.sources.is_empty()).then(|| self.within(filter.sources));
        move |i| {
            within.as_ref().is_none_or(|w| w[i])
                && (filter.types == 0 || {
                    let kind = if self.kind[i] == EntryType::Directory as u8 {
                        TYPE_FOLDER
                    } else {
                        type_of(self.folded_name(i))
                    };
                    filter.types & kind != 0
                })
                // Last: it reads storage.
                && filter.stated.is_none_or(|(bounds, stats)| bounds.pass(self, stats, i))
        }
    }

    /// Whether each entry is somewhere inside one of `folders`.
    fn within(&self, folders: &[&[u8]]) -> Vec<bool> {
        // The root itself, or a folder that holds it, holds every entry.
        let all = folders.iter().any(|&path| {
            path == self.root.as_slice()
                || self.root.strip_prefix(path).is_some_and(|rest| rest.starts_with(b"/"))
        });
        if all {
            return vec![true; self.len()];
        }
        let ids: Vec<u32> = folders.iter().filter_map(|path| self.folder(path)).collect();
        let mut inside = vec![false; self.len()];
        // A source may be a single file, as the members of a group are.
        let files: Vec<&[u8]> =
            folders.iter().copied().filter(|path| self.folder(path).is_none()).collect();
        if !files.is_empty() {
            let packed = packed::pack(files.iter().map(|&path| (path, 0)));
            for id in self.locate_each(&packed).into_iter().flatten() {
                inside[id as usize] = true;
            }
        }
        if ids.is_empty() {
            return inside;
        }
        // Parents come first, so one pass reaches everything below.
        for i in 0..inside.len() {
            let parent = self.parent[i];
            inside[i] |= ids.contains(&parent) || (parent != ROOT && inside[parent as usize]);
        }
        inside
    }

    /// The entries at the full paths in a packed list, with a place for every path, so that what
    /// goes with them stays with them. Each folder's children are read once, however many of them
    /// are asked for.
    fn locate_each(&self, paths: &[u8]) -> Vec<Option<u32>> {
        let Some(paths) = Reader::new(paths) else { return Vec::new() };
        let mut folders: HashMap<&[u8], Option<HashMap<&[u8], u32>>> = HashMap::new();
        (0..paths.count())
            .map(|i| {
                let path = paths.name(i)?;
                let slash = path.iter().rposition(|&b| b == b'/')?;
                let (dir, name) = (&path[..slash], &path[slash + 1..]);
                let children = folders.entry(dir).or_insert_with(|| {
                    let folder = if dir == self.root { ROOT } else { self.folder(dir)? };
                    Some(self.children(folder).map(|c| (self.name(c), c as u32)).collect())
                });
                children.as_ref()?.get(name).copied()
            })
            .collect()
    }

    /// The full paths of the files with one of `endings`, leaving out hidden files and what
    /// hidden folders hold.
    pub fn files_ending(&self, endings: &[&str]) -> Vec<Vec<u8>> {
        let mut hidden = vec![false; self.len()];
        let mut found = Vec::new();
        for i in 0..self.len() {
            let parent = self.parent[i];
            hidden[i] = self.name(i).first() == Some(&b'.')
                || (parent != ROOT && hidden[parent as usize]);
            if hidden[i] || self.kind[i] != EntryType::File as u8 {
                continue;
            }
            let name = self.folded_name(i);
            let ending = name.iter().rposition(|&b| b == b'.').map(|dot| &name[dot + 1..]);
            if ending.is_some_and(|e| endings.iter().any(|known| known.as_bytes() == e)) {
                found.push(self.path(i as u32));
            }
        }
        found
    }

    /// For each path of a packed list: whether it is in the index and passes `filter`.
    pub fn passing(&self, paths: &[u8], filter: &Filter) -> Vec<bool> {
        let allow = self.allow(filter);
        self.locate_each(paths).into_iter().map(|id| id.is_some_and(|id| allow(id as usize))).collect()
    }

    /// The id of the folder at `path`, if it is below the root and indexed.
    fn folder(&self, path: &[u8]) -> Option<u32> {
        let rest = path.strip_prefix(self.root.as_slice())?.strip_prefix(b"/")?;
        let mut folder = ROOT;
        // No entry has an empty name, so doubled and trailing slashes find nothing.
        for part in rest.split(|&b| b == b'/') {
            let found = self
                .children(folder)
                // Folders sort first.
                .take_while(|&i| self.kind[i] == EntryType::Directory as u8)
                .find(|&i| self.name(i) == part)?;
            folder = found as u32;
        }
        Some(folder)
    }

    fn pack_ids(&self, ids: impl Iterator<Item = u32>) -> Vec<u8> {
        let found: Vec<(Vec<u8>, u8)> =
            ids.map(|id| (self.path(id), self.kind[id as usize])).collect();
        packed::pack(found.iter().map(|(path, kind)| (path.as_slice(), *kind)))
    }

    /// Ranks the matches of `query` among the entries `allow` passes.
    fn run(
        &self, query: &[u8], limit: usize, cancel: &AtomicBool,
        allow: impl Fn(usize) -> bool + Sync,
    ) -> Vec<u8> {
        let found = self.ranked(query, limit, cancel, allow);
        self.pack_ids(found.into_iter().map(|(_, _, _, id)| id))
    }

    /// The best matches, best first. Nothing if cancelled.
    fn ranked(
        &self, query: &[u8], limit: usize, cancel: &AtomicBool,
        allow: impl Fn(usize) -> bool + Sync,
    ) -> Vec<Rank> {
        let mut folded = Vec::new();
        fold_into(query, &mut folded);
        let words: Vec<&[u8]> = folded
            .split(|b| b.is_ascii_whitespace() || *b == SEP)
            .filter(|w| !w.is_empty())
            .take(MAX_WORDS)
            .collect();
        if words.is_empty() || limit == 0 || self.is_empty() {
            return Vec::new();
        }
        let finders: Vec<Finder> = words.iter().map(|w| Finder::new(w)).collect();
        let full = ((1u32 << words.len()) - 1) as u16;

        // Bit w of own[i] is set when word w occurs in entry i's own name.
        let mut own = vec![0u16; self.len()];
        let chunk = self.len().div_ceil(if self.len() < PARALLEL_MIN { 1 } else { pool::PARTS });
        let parts = own.chunks_mut(chunk).enumerate();
        let mut top = in_parallel(limit, parts, |top, (c, part): (usize, &mut [u16])| {
            if cancel.load(Ordering::Relaxed) {
                return;
            }
            self.mark(c * chunk, part, &finders, cancel);
            // With one word, nothing depends on other chunks, so rank here as well.
            if words.len() == 1 && !cancel.load(Ordering::Relaxed) {
                self.rank(top, c * chunk, part, &[], full, &words, &allow);
            }
        });
        if cancel.load(Ordering::Relaxed) {
            return Vec::new();
        }

        if words.len() > 1 {
            // Parents are folders and come first, so one forward pass over the folders carries
            // their words down.
            let mut folders = vec![0u16; self.len()];
            for i in memchr::memchr_iter(EntryType::Directory as u8, &self.kind) {
                let parent = self.parent[i];
                folders[i] = own[i] | if parent == ROOT { 0 } else { folders[parent as usize] };
            }
            if cancel.load(Ordering::Relaxed) {
                return Vec::new();
            }
            let parts = own.chunks(chunk).enumerate();
            top = in_parallel(limit, parts, |top, (c, own): (usize, &[u16])| {
                if !cancel.load(Ordering::Relaxed) {
                    self.rank(top, c * chunk, own, &folders, full, &words, &allow);
                }
            });
            if cancel.load(Ordering::Relaxed) {
                return Vec::new();
            }
        }

        top.heap.into_sorted_vec()
    }

    /// Offers the matches among the entries from `start`. With several words, `folders` has each
    /// folder's words and those of the folders above it.
    #[allow(clippy::too_many_arguments)]
    fn rank(
        &self, top: &mut Top, start: usize, own: &[u16], folders: &[u16], full: u16,
        words: &[&[u8]], allow: &impl Fn(usize) -> bool,
    ) {
        for (chunk, own) in own.chunks(16).enumerate() {
            // Most entries match nothing: sixteen are passed over at once.
            if own.iter().fold(0, |any, &bits| any | bits) == 0 {
                continue;
            }
            for (k, &own) in own.iter().enumerate() {
                if own == 0 {
                    continue;
                }
                let i = start + chunk * 16 + k;
                let all_there = words.len() == 1 || {
                    let parent = self.parent[i];
                    own | if parent == ROOT { 0 } else { folders[parent as usize] } == full
                };
                if all_there && allow(i) {
                    self.offer(top, i, own, words);
                }
            }
        }
    }

    /// Sets the word bits for the entries `start..start + own.len()`.
    fn mark(&self, start: usize, own: &mut [u16], finders: &[Finder], cancel: &AtomicBool) {
        let offsets = &self.folded_off[start..=start + own.len()];
        let end = offsets[own.len()] as usize;
        for (w, finder) in finders.iter().enumerate() {
            let single = (finder.needle().len() == 1).then(|| finder.needle()[0]);
            let (mut at, mut i, mut hits) = (offsets[0] as usize, 0usize, 0u32);
            while at < end {
                let rest = &self.folded[at..end];
                let hit = match single {
                    Some(byte) => memchr::memchr(byte, rest),
                    None => finder.find(rest),
                };
                let Some(hit) = hit else { break };
                let pos = at + hit;
                while offsets[i + 1] as usize <= pos {
                    i += 1;
                }
                own[i] |= 1 << w;
                at = offsets[i + 1] as usize;
                hits += 1;
                if hits % 4096 == 0 && cancel.load(Ordering::Relaxed) {
                    return;
                }
            }
        }
    }

    // Left to itself, the compiler calls this out of line from `rank`, which costs a few percent.
    #[inline(always)]
    fn offer(&self, top: &mut Top, i: usize, own: u16, words: &[&[u8]]) {
        let name = self.folded_name(i);
        let missing = (words.len() as u32 - own.count_ones()) as u8;
        let len = name.len() as u32;
        if !top.accepts((missing, 0, len, i as u32)) {
            return;
        }
        // Find the best placement across all words that match.
        let mut place = u8::MAX;
        for (w, word) in words.iter().enumerate() {
            if own & (1 << w) != 0 {
                place = place.min(placement(name, word));
                if place == 0 {
                    break;
                }
            }
        }
        top.offer((missing, place, len, i as u32));
    }

    fn children(&self, folder: u32) -> std::ops::Range<usize> {
        // Adding one wraps ROOT to zero, which leaves the whole array ascending.
        let key = folder.wrapping_add(1);
        let from = self.parent.partition_point(|p| p.wrapping_add(1) < key);
        let len = self.parent[from..].partition_point(|&p| p == folder);
        from..from + len
    }

    /// How many entries [`Index::list`] would give for the folder, without making them.
    pub fn count_in(&self, path: &[u8], show_hidden: bool) -> Option<usize> {
        let rest = path.strip_prefix(self.root.as_slice())?;
        // As in list.
        if rest == b"/Android" {
            return None;
        }
        let folder = if rest.is_empty() { ROOT } else { self.folder(path)? };
        let children = self.children(folder);
        if show_hidden {
            return Some(children.len());
        }
        Some(children.filter(|&i| self.name(i).first() != Some(&b'.')).count())
    }

    /// The same bytes list_dir would give for the folder, or None if the index can't say.
    pub fn list(&self, path: &[u8], show_hidden: bool) -> Option<Vec<u8>> {
        let rest = path.strip_prefix(self.root.as_slice())?;
        // The walk leaves data and obb out of Android, so this listing would never match storage.
        if rest == b"/Android" {
            return None;
        }
        let folder = if rest.is_empty() { ROOT } else { self.folder(path)? };
        let entries = self
            .children(folder)
            .map(|i| (self.name(i), self.kind[i]))
            .filter(move |(name, _)| show_hidden || name.first() != Some(&b'.'));
        Some(packed::pack(entries))
    }
}

/// Lower is better: words found only in folders, placement in the name, name length, id.
type Rank = (u8, u8, u32, u32);

/// Bits of [`Filter::types`]. The extensions are the ones the app draws each icon for.
pub const TYPE_IMAGE: u32 = 1;
pub const TYPE_VIDEO: u32 = 2;
pub const TYPE_AUDIO: u32 = 4;
pub const TYPE_DOCUMENT: u32 = 8;
pub const TYPE_APP: u32 = 16;
pub const TYPE_FOLDER: u32 = 32;
/// PDFs and spreadsheets are documents too, so asking for both lists each once.
pub const TYPE_PDF: u32 = 64;
pub const TYPE_SHEET: u32 = 128;
pub const TYPE_ARCHIVE: u32 = 256;

/// What a filtered search keeps. An entry has to pass each part that is set, and within a part any
/// one choice is enough.
#[derive(Default)]
pub struct Filter<'a> {
    /// TYPE_ bits, or 0 for every type.
    pub types: u32,
    /// Folders to search inside, or empty for everywhere. A folder the index lacks holds nothing.
    pub sources: &'a [&'a [u8]],
    /// Only the entries whose size and time are within these, as storage has them.
    pub stated: Option<(&'a Bounds, &'a StatCache)>,
}

fn type_of(name: &[u8]) -> u32 {
    let Some(dot) = name.iter().rposition(|&b| b == b'.') else { return 0 };
    match &name[dot + 1..] {
        b"jpg" | b"jpeg" | b"png" | b"gif" | b"webp" | b"heic" | b"bmp" => TYPE_IMAGE,
        b"mp4" | b"mkv" | b"webm" | b"avi" | b"mov" | b"3gp" => TYPE_VIDEO,
        b"mp3" | b"wav" | b"aac" | b"flac" | b"m4a" | b"ogg" | b"opus" => TYPE_AUDIO,
        b"pdf" => TYPE_DOCUMENT | TYPE_PDF,
        b"xls" | b"xlsx" | b"csv" | b"ods" => TYPE_DOCUMENT | TYPE_SHEET,
        b"doc" | b"docx" | b"txt" | b"ppt" | b"pptx" | b"odt" | b"md" => TYPE_DOCUMENT,
        b"apk" => TYPE_APP,
        b"zip" | b"rar" | b"7z" | b"tar" | b"gz" => TYPE_ARCHIVE,
        _ => 0,
    }
}

struct Top {
    heap: BinaryHeap<Rank>,
    limit: usize,
}

impl Top {
    fn new(limit: usize) -> Self {
        Top { heap: BinaryHeap::new(), limit }
    }

    fn accepts(&self, rank: Rank) -> bool {
        self.heap.len() < self.limit || self.heap.peek().is_some_and(|worst| rank < *worst)
    }

    fn offer(&mut self, rank: Rank) {
        if self.accepts(rank) {
            if self.heap.len() == self.limit {
                self.heap.pop();
            }
            self.heap.push(rank);
        }
    }

    fn merge(&mut self, other: Top) {
        for rank in other.heap {
            self.offer(rank);
        }
    }
}

/// Runs `run` on every part, spread over the search threads, and merges what they found.
fn in_parallel<P: Send>(
    limit: usize, parts: impl Iterator<Item = P>, run: impl Fn(&mut Top, P) + Sync,
) -> Top {
    let mut all = pool::fold(parts, || Top::new(limit), run).into_iter();
    let mut top = all.next().unwrap_or_else(|| Top::new(limit));
    for other in all {
        top.merge(other);
    }
    top
}

/// 0 the whole name (with or without extension), 1 its start, 2 the start of a word, 3 inside one.
fn placement(name: &[u8], word: &[u8]) -> u8 {
    if name.starts_with(word) {
        let rest = &name[word.len()..];
        let whole = rest.is_empty() || (rest[0] == b'.' && !rest[1..].contains(&b'.'));
        return if whole { 0 } else { 1 };
    }
    // Matches are taken from the left without overlaps. A plain loop: a searcher made for each
    // name would cost more than the search of one.
    let Some(&first) = word.first() else { return 3 };
    let mut next = 0;
    for at in 0..(name.len() + 1).saturating_sub(word.len()) {
        if name[at] == first && at >= next && name[at..at + word.len()] == *word {
            if at > 0 && name[at - 1].is_ascii() && !name[at - 1].is_ascii_alphanumeric() {
                return 2;
            }
            next = at + word.len();
        }
    }
    3
}

fn is_expected_error(err: i32) -> bool {
    matches!(err, libc::ENOENT | libc::ENOTDIR | libc::EACCES | libc::EPERM | libc::ENAMETOOLONG)
}

fn lock<T>(mutex: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|e| e.into_inner())
}

fn read_folder(
    path: &[u8], android: &[u8], leave_out: &[&str], buf: &mut [u8], entries: &mut Entries,
) -> Result<Scan, i32> {
    entries.clear();
    let in_android = path == android;
    scan_dir(path, buf, |name, kind| {
        // Android doesn't let apps read these two, even with All files access.
        if in_android && (name == b"data" || name == b"obb") {
            return;
        }
        if leave_out.iter().any(|out| name.eq_ignore_ascii_case(out.as_bytes())) {
            return;
        }
        entries.push(name, kind);
    })?;
    // Sorted here, on the walker threads, so that listing from the index never sorts.
    entries.sort();
    let mut scan = Scan::default();
    for (name, kind) in entries.iter() {
        scan.names.extend_from_slice(name);
        scan.ends.push(scan.names.len() as u32);
        scan.kinds.push(kind);
    }
    Ok(scan)
}

/// Queues the subfolders of `scan` and records which slot each one will fill.
fn enqueue(queue: &Mutex<Queue>, ready: &Condvar, path: &[u8], mut scan: Scan) -> Scan {
    let mut found = Vec::new();
    let mut start = 0usize;
    for (&end, &kind) in scan.ends.iter().zip(&scan.kinds) {
        if kind == EntryType::Directory as u8 {
            found.push([path, b"/", &scan.names[start..end as usize]].concat());
        }
        start = end as usize;
    }
    if !found.is_empty() {
        let mut q = lock(queue);
        q.pending += found.len();
        for child in found {
            let slot = q.next_slot;
            q.next_slot += 1;
            scan.subdirs.push(slot);
            q.work.push((slot, child));
        }
        drop(q);
        ready.notify_all();
    }
    scan
}

/// Records `err` and wakes every waiting walker so that it can stop.
fn fail(queue: &Mutex<Queue>, ready: &Condvar, err: i32) {
    let mut q = lock(queue);
    if q.error == 0 {
        q.error = err;
    }
    drop(q);
    ready.notify_all();
}

/// A panicking walker never finishes its folder, which would leave the others waiting forever.
struct FailOnPanic<'a>(&'a Mutex<Queue>, &'a Condvar);

impl Drop for FailOnPanic<'_> {
    fn drop(&mut self) {
        if std::thread::panicking() {
            fail(self.0, self.1, libc::EIO);
        }
    }
}

fn walk(queue: &Mutex<Queue>, ready: &Condvar, android: &[u8]) -> Vec<(u32, Scan)> {
    let _guard = FailOnPanic(queue, ready);
    let mut buf = vec![0u8; SCAN_BUFFER];
    let mut entries = Entries::default();
    let mut done = Vec::new();
    loop {
        let (slot, path) = {
            let mut q = lock(queue);
            loop {
                if q.error != 0 || q.pending == 0 {
                    return done;
                }
                if let Some(work) = q.work.pop() {
                    break work;
                }
                q = ready.wait(q).unwrap_or_else(|e| e.into_inner());
            }
        };
        let scan = match read_folder(&path, android, &[], &mut buf, &mut entries) {
            Ok(scan) => scan,
            Err(e) if is_expected_error(e) => Scan::default(),
            Err(e) => {
                fail(queue, ready, e);
                return done;
            }
        };
        done.push((slot, enqueue(queue, ready, &path, scan)));
        let mut q = lock(queue);
        q.pending -= 1;
        if q.pending == 0 {
            ready.notify_all();
        }
    }
}

fn parse(data: &[u8]) -> Option<Index> {
    fn take<'a>(data: &mut &'a [u8], len: usize) -> Option<&'a [u8]> {
        let (head, tail) = (data.get(..len)?, data.get(len..)?);
        *data = tail;
        Some(head)
    }
    fn u32s(data: &mut &[u8], count: usize) -> Option<Vec<u32>> {
        let bytes = take(data, count.checked_mul(4)?)?;
        Some(bytes.chunks_exact(4).map(|b| u32::from_le_bytes([b[0], b[1], b[2], b[3]])).collect())
    }
    let mut data = data;
    if take(&mut data, 8)? != MAGIC {
        return None;
    }
    let head = u32s(&mut data, 4)?;
    let [root_len, count, names_len, folded_len] = [head[0], head[1], head[2], head[3]];
    let count = count as usize;
    let index = Index {
        root: take(&mut data, root_len as usize)?.to_vec(),
        name_off: u32s(&mut data, count.checked_add(1)?)?,
        folded_off: u32s(&mut data, count + 1)?,
        parent: u32s(&mut data, count)?,
        kind: take(&mut data, count)?.to_vec(),
        names: take(&mut data, names_len as usize)?.to_vec(),
        folded: take(&mut data, folded_len as usize)?.to_vec(),
        loose: OnceLock::new(),
    };
    let ascending = |o: &[u32], last: u32, gap: u32| {
        o[0] == 0 && o[count] == last && o.windows(2).all(|w| w[1] >= w[0] && w[1] - w[0] >= gap)
    };
    let valid = data.is_empty()
        && ascending(&index.name_off, names_len, 0)
        && ascending(&index.folded_off, folded_len, 1)
        && index.kind.iter().all(|k| *k <= EntryType::Other as u8)
        && index.parent.iter().enumerate().all(|(i, &p)| p == ROOT || (p as usize) < i)
        // `list` searches by parent.
        && index.parent.windows(2).all(|w| w[0].wrapping_add(1) <= w[1].wrapping_add(1));
    valid.then_some(index)
}

/// An index of `count` made-up but realistic names, for search benchmarks. Its folders' children
/// are not contiguous, so it can't be listed or saved.
pub fn synthetic(count: usize) -> Index {
    const WORDS: [&str; 24] = [
        "invoice", "Statement", "holiday", "report", "ticket", "Notes", "scan", "receipt",
        "project", "photo", "HDFC", "Bank", "insurance", "policy", "resume", "Salary", "Aadhaar",
        "boarding", "pass", "final", "copy", "budget", "meeting", "Certificate",
    ];
    let mut state = 0x9E37_79B9_7F4A_7C15u64;
    let mut next = |n: usize| {
        state ^= state << 13;
        state ^= state >> 7;
        state ^= state << 17;
        (state >> 33) as usize % n
    };
    let mut index = Index::new(b"/storage/emulated/0");
    let mut folder = ROOT;
    while index.len() < count {
        if index.len() % 50 == 0 {
            let parent = if folder == ROOT || next(3) == 0 { ROOT } else { folder };
            let name = format!("{} {}", WORDS[next(24)], index.len() / 50);
            folder = index.len() as u32;
            index.push(name.as_bytes(), EntryType::Directory as u8, parent);
            continue;
        }
        let id = index.len();
        let name = match next(10) {
            0..=3 => format!("IMG_2026{:02}{:02}_{:06}.jpg", next(12) + 1, next(28) + 1, id),
            4..=6 => format!("IMG-2026{:02}{:02}-WA{:04}.jpg", next(12) + 1, next(28) + 1, id % 9999),
            7 => format!("VID_2026{:02}{:02}_{:06}.mp4", next(12) + 1, next(28) + 1, id),
            _ => format!("{}_{}_{}.pdf", WORDS[next(24)], WORDS[next(24)], id),
        };
        index.push(name.as_bytes(), EntryType::File as u8, folder);
    }
    index
}

/// `count` entries laid out as a walk would, one folder holding `size` files. Returns that
/// folder's path too. For browse benchmarks.
pub fn synthetic_browse(count: usize, size: usize) -> (Index, Vec<u8>) {
    const TOP: usize = 20;
    let mut index = Index::new(b"/storage/emulated/0");
    for i in 0..TOP {
        let name = if i == 0 { "DCIM".to_string() } else { format!("Folder {i}") };
        index.push(name.as_bytes(), EntryType::Directory as u8, ROOT);
    }
    let subfolders = (count.saturating_sub(TOP + size) / 51).max(1);
    for i in 0..subfolders {
        let name = if i == 0 { "Camera".to_string() } else { format!("Album {i}") };
        index.push(name.as_bytes(), EntryType::Directory as u8, (i * TOP / subfolders) as u32);
    }
    // Camera is the first subfolder, so its files come before every other folder's.
    let camera = TOP as u32;
    let files = count.max(TOP + subfolders + size) - index.len();
    for i in 0..files {
        let folder = match i.checked_sub(size) {
            None => camera,
            Some(n) => camera + (1 + n / 50).min(subfolders - 1) as u32,
        };
        index.push(format!("IMG_20261230_{i:06}.jpg").as_bytes(), EntryType::File as u8, folder);
    }
    let path = b"/storage/emulated/0/DCIM/Camera".to_vec();
    (index, path)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// One thread, no pruning, no heap: every match ranked and sorted.
    fn reference(index: &Index, words: &[&str], limit: usize) -> Vec<u8> {
        let mut all = vec![0u32; index.len()];
        let mut matches = Vec::new();
        for i in 0..index.len() {
            let name = index.folded_name(i);
            let found = |w: &&str| name.windows(w.len()).any(|part| part == w.as_bytes());
            let own: Vec<&&str> = words.iter().filter(|w| found(w)).collect();
            let bits = words.iter().enumerate().filter(|(_, w)| found(w));
            all[i] = bits.fold(0, |mask, (w, _)| mask | 1 << w);
            if index.parent[i] != ROOT {
                all[i] |= all[index.parent[i] as usize];
            }
            if all[i] == (1 << words.len()) - 1 {
                let place = own.iter().map(|w| placement(name, w.as_bytes())).min();
                let missing = words.len() - own.len();
                matches.push((own.is_empty(), missing, place.unwrap_or(3), name.len(), i));
            }
        }
        if matches.iter().any(|m| !m.0) {
            matches.retain(|m| !m.0);
        }
        matches.sort_unstable();
        let found: Vec<(Vec<u8>, u8)> = matches
            .iter()
            .take(limit)
            .map(|m| (index.path(m.4 as u32), index.kind[m.4]))
            .collect();
        packed::pack(found.iter().map(|(path, kind)| (path.as_slice(), *kind)))
    }

    #[test]
    fn counts_what_it_would_list() {
        let mut index = synthetic(0);
        let folder = index.len() as u32;
        index.push(b"counted", EntryType::Directory as u8, ROOT);
        index.push(b".hidden", EntryType::File as u8, folder);
        index.push(b"seen", EntryType::File as u8, folder);
        let path = index.path(folder);
        for hidden in [false, true] {
            let listed = index.list(&path, hidden).unwrap();
            assert_eq!(index.count_in(&path, hidden), Some(Reader::new(&listed).unwrap().count()));
        }
        assert_eq!(index.count_in(&path, false), Some(1));
        assert_eq!(index.count_in(b"/elsewhere", false), None);
    }

    #[test]
    fn parallel_multi_word_matches_reference() {
        let index = synthetic(PARALLEL_MIN * 2 + 7);
        let live = AtomicBool::new(false);
        let queries: [&[&str]; 6] = [
            &["img", "jpg"],
            &["holiday", "img"],
            &["report", "pdf"],
            &["bank", "2026", "wa"],
            &["1", "jpg"],
            &["zzz", "jpg"],
        ];
        for words in queries {
            for limit in [1, 200, usize::MAX] {
                let found = index.search(words.join(" ").as_bytes(), limit, &live);
                assert!(found == reference(&index, words, limit), "{words:?} limit={limit}");
            }
        }
    }

    #[test]
    fn placement_matches_the_searcher_it_replaced() {
        fn searched(name: &[u8], word: &[u8]) -> u8 {
            if name.starts_with(word) {
                return placement(name, word);
            }
            let starts_word = memchr::memmem::find_iter(name, word).any(|at| {
                at > 0 && name[at - 1].is_ascii() && !name[at - 1].is_ascii_alphanumeric()
            });
            if starts_word { 2 } else { 3 }
        }
        // Every name of up to eight of these, so that overlapping matches are all met.
        let letters = [b'a', b'-', b'.', 0xC3];
        let all = |most: u32| (1..=most).flat_map(move |len| {
            (0..4usize.pow(len)).map(move |n| {
                (0..len).map(|i| letters[n / 4usize.pow(i) % 4]).collect::<Vec<u8>>()
            })
        });
        let words: Vec<Vec<u8>> = all(4).collect();
        for name in all(8) {
            for word in &words {
                assert_eq!(placement(&name, word), searched(&name, word), "{name:?} {word:?}");
            }
        }
    }

    #[test]
    fn one_word_filtered_and_unreadable_names_match_reference() {
        let mut index = synthetic(PARALLEL_MIN + 500);
        let folder = index.len() as u32;
        index.push(b"odd \xff folder", EntryType::Directory as u8, ROOT);
        for name in [&b"IMG\xff\xfe.jpg"[..], b"report-\xc3.pdf", "Caf\u{e9} IMG.pdf".as_bytes()] {
            index.push(name, EntryType::File as u8, folder);
        }
        let live = AtomicBool::new(false);
        let queries: [&[&str]; 7] = [
            &["img"], &["a"], &["caf\u{e9}"], &["report"], &["odd", "jpg"], &["odd", "pdf"],
            &["folder", "img", "odd"],
        ];
        for words in queries {
            let query = words.join(" ");
            for limit in [1, 200, usize::MAX] {
                let found = index.search(query.as_bytes(), limit, &live);
                assert!(found == reference(&index, words, limit), "{words:?} limit={limit}");
            }
            let pdfs = Filter { types: TYPE_PDF, ..Filter::default() };
            let all = reference(&index, words, usize::MAX);
            let all = Reader::new(&all).unwrap();
            let kept = (0..all.count())
                .filter_map(|i| Some((all.name(i)?, all.kind(i)?)))
                .filter(|(path, _)| path.ends_with(b".pdf"))
                .take(200)
                .collect::<Vec<_>>();
            let found = index.search_filtered(query.as_bytes(), 200, &pdfs, &live);
            assert!(found == packed::pack(kept.iter().copied()), "{words:?} filtered");
        }
        // A name that isn't UTF-8 is found by the bytes that are.
        let found = index.search(b"odd img", 10, &live);
        assert_eq!(Reader::new(&found).unwrap().count(), 2);
    }

    #[test]
    fn a_cancelled_search_finds_nothing_and_the_next_one_everything() {
        let index = synthetic(PARALLEL_MIN * 2);
        let (cancelled, live) = (AtomicBool::new(true), AtomicBool::new(false));
        for query in [&b"img"[..], b"img jpg"] {
            let whole = index.search(query, 200, &live);
            assert_eq!(index.search(query, 200, &cancelled), packed::empty());
            let stop = AtomicBool::new(false);
            std::thread::scope(|scope| {
                let running = scope.spawn(|| index.search(query, 200, &stop));
                stop.store(true, Ordering::Relaxed);
                let found = running.join().unwrap();
                // Cancelled in time or not, never a part of the results.
                assert!(found == whole || found == packed::empty());
            });
            assert_eq!(index.search(query, 200, &live), whole);
        }
    }
}
