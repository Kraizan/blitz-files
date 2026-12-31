//! What is known about the user's documents: which there are, what became of reading each, and a
//! mapped index of the words in those that were read. No text is kept.
//!
//! The folder holds `docs.dir`, the list of documents, and the segments it names. Every change
//! writes new files and then renames the list over the old one, so that being killed leaves the
//! old list and, at worst, a file nothing names, which the next opening removes. Anything that
//! doesn't check out empties the folder: it is all made again from the documents. A list without
//! titles, as older versions wrote, is read as it is: its titles are looked for later.
//!
//! Only one [`Store`] at a time may change or clean a folder, in this process or another: the one
//! that holds `docs.lock`. Any other only reads what it found when it was opened.

pub mod alike;
pub mod names;
pub mod search;
mod segment;
pub mod series;
pub mod words;

use segment::{checksum, Segment, Writer};
use std::collections::{BTreeMap, HashMap, HashSet};
use std::ffi::OsStr;
use std::fs::File;
use std::io::Write;
use std::os::fd::AsRawFd;
use std::os::unix::ffi::OsStrExt;
use std::path::{Path, PathBuf};
use std::sync::{Arc, OnceLock};

const MAGIC: &[u8; 8] = b"BLZDDIR2";
/// The list before it had titles.
const UNTITLED_MAGIC: &[u8; 8] = b"BLZDDIR1";
/// The most characters of a title that are kept: the reader's rule gives no more than 60.
const MOST_TITLE: usize = 80;
const LIST: &str = "docs.dir";
const LOCK: &str = "docs.lock";
/// Not yet read.
pub const PENDING: u8 = 0;
/// Its words are in the index.
pub const READ: u8 = 1;
/// No text in it, as in a scan.
pub const EMPTY: u8 = 2;
/// Needs a password.
pub const LOCKED: u8 = 3;
/// The reader crashed, hung or refused it.
pub const FAILED: u8 = 4;
/// A kind of document that is never read: only its name says anything.
pub const NAME_ONLY: u8 = 5;

/// A file whose reader died is tried once more: the system may have ended it for memory.
pub const MOST_ATTEMPTS: u8 = 2;
/// The most different words kept of one document.
pub const MOST_WORDS: usize = 4000;
/// The most segments there are before all are merged.
const MOST_SEGMENTS: usize = 12;
/// With more than this share of the indexed documents gone, per cent, all segments are merged.
const DEAD_SHARE: usize = 30;

#[derive(Clone, Debug, PartialEq)]
pub struct Doc {
    pub id: u32,
    pub status: u8,
    pub attempts: u8,
    /// In the recycle bin: kept, so that it isn't read again if restored, and never shown.
    pub hidden: bool,
    pub size: u64,
    /// Seconds.
    pub mtime: i64,
    pub path: Vec<u8>,
    /// The first page has been looked at for a title.
    pub titled: bool,
    /// Empty where there is none. On one line.
    pub title: String,
}

impl Doc {
    pub fn name(&self) -> &[u8] {
        let from = self.path.iter().rposition(|&b| b == b'/').map_or(0, |at| at + 1);
        &self.path[from..]
    }

    pub fn is_pdf(&self) -> bool {
        is_pdf(&self.path)
    }
}

pub fn is_pdf(path: &[u8]) -> bool {
    path.len() > 4 && path[path.len() - 4..].eq_ignore_ascii_case(b".pdf")
}

/// The endings of documents, which have a list of their own. Only PDFs are read.
pub const DOCUMENT_ENDINGS: &[&str] =
    &["pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp"];

/// A document as storage has it now.
pub struct Found {
    pub path: Vec<u8>,
    pub size: u64,
    pub mtime: i64,
}

/// What became of reading a document. `pages` holds each page's text, and is empty unless the
/// status is [`READ`]. `title` is `None` if it wasn't looked for, and empty if there is none. Of a
/// document that was read without one, a reading gives only its title.
pub struct Reading {
    pub path: Vec<u8>,
    pub size: u64,
    pub mtime: i64,
    pub status: u8,
    pub pages: Vec<String>,
    pub title: Option<String>,
}

#[derive(Default, Clone, Copy, Debug, PartialEq)]
pub struct Stats {
    pub pdfs: usize,
    pub ready: usize,
    pub pending: usize,
    pub documents: usize,
    /// Bytes on storage.
    pub bytes: usize,
}

/// The index as it was at one moment. It never changes: each change makes another.
#[derive(Default)]
pub struct View {
    /// By id.
    pub docs: Vec<Doc>,
    pub(crate) segments: Vec<Arc<Segment>>,
    next_id: u32,
    next_segment: u32,
    /// Grows with every change to what a group or a search could see.
    pub generation: u64,
    /// Made when titles are first asked for.
    named: OnceLock<names::Named>,
}

impl View {
    pub fn doc(&self, id: u32) -> Option<&Doc> {
        let at = self.docs.binary_search_by_key(&id, |d| d.id).ok()?;
        self.docs.get(at)
    }

    /// The position in [`View::docs`] of each id, or `u32::MAX`.
    pub(crate) fn slots(&self) -> Vec<u32> {
        let mut slots = vec![u32::MAX; self.next_id as usize];
        for (at, doc) in self.docs.iter().enumerate() {
            slots[doc.id as usize] = at as u32;
        }
        slots
    }

    pub fn stats(&self) -> Stats {
        let mut stats = Stats::default();
        for doc in self.docs.iter().filter(|d| !d.hidden) {
            stats.documents += 1;
            if doc.is_pdf() {
                stats.pdfs += 1;
                stats.ready += usize::from(doc.status == READ);
                stats.pending += usize::from(doc.status == PENDING);
            }
        }
        stats.bytes = self.segments.iter().map(|s| s.bytes()).sum::<usize>()
            + self.docs.iter().map(|d| 35 + d.path.len() + d.title.len()).sum::<usize>();
        stats
    }

    /// The documents still to be read: those not yet tried before those that failed, so that a
    /// bad file holds up none, and newest first. After them, those that were read with no look at
    /// their title, which have status [`READ`] and need only that.
    pub fn pending(&self, most: usize) -> Vec<&Doc> {
        let waiting = |status| {
            let mut found: Vec<&Doc> = self.docs.iter()
                .filter(|d| d.status == status && !d.hidden && (status == PENDING || !d.titled))
                .collect();
            found.sort_by_key(|d| (d.attempts, std::cmp::Reverse(d.mtime), d.id));
            found
        };
        let mut pending = waiting(PENDING);
        if pending.len() < most {
            pending.extend(waiting(READ));
        }
        pending.truncate(most);
        pending
    }
}

/// The folder of the index, and the latest [`View`] of it.
pub struct Store {
    dir: PathBuf,
    view: Arc<View>,
    /// Held by the one that may write; let go when it is dropped.
    lock: Option<File>,
}

impl Store {
    /// Opens what is in `dir` to keep it up to date, or starts empty: a damaged index is removed.
    /// Where another already does that, opens it as [`Store::reader`] would.
    pub fn open(dir: &[u8]) -> Store {
        let mut store = Store::reader(dir);
        let _ = std::fs::create_dir_all(&store.dir);
        store.lock = lock(&store.dir);
        if store.lock.is_some() {
            // Again: the writer before may have written until it let go.
            let view = load(&store.dir);
            if view.is_none() {
                clear(&store.dir);
            }
            store.view = Arc::new(view.unwrap_or_default());
            store.sweep();
        }
        store
    }

    /// What is in `dir` now, to search. Writes and removes nothing.
    pub fn reader(dir: &[u8]) -> Store {
        let dir = PathBuf::from(OsStr::from_bytes(dir));
        let view = Arc::new(load(&dir).unwrap_or_default());
        Store { dir, view, lock: None }
    }

    pub fn writes(&self) -> bool {
        self.lock.is_some()
    }

    fn may_write(&self) -> std::io::Result<()> {
        if self.writes() { Ok(()) } else { Err(std::io::Error::from_raw_os_error(libc::EROFS)) }
    }

    pub fn view(&self) -> Arc<View> {
        self.view.clone()
    }

    /// Removes files that the list doesn't name.
    fn sweep(&self) {
        let named: HashSet<String> = self.view.segments.iter()
            .map(|s| segment_name(s.number)).chain([LIST, LOCK].map(str::to_string)).collect();
        for entry in std::fs::read_dir(&self.dir).into_iter().flatten().flatten() {
            if !named.contains(entry.file_name().to_string_lossy().as_ref()) {
                let _ = std::fs::remove_file(entry.path());
            }
        }
    }

    /// Brings the list in line with `found`, the documents there are now. A file that only moved
    /// or was renamed keeps what was read of it. `binned` holds the sizes and times of what is in
    /// the recycle bin. `read` says whether PDFs are to be read at all. Returns whether anything
    /// changed.
    pub fn sync(
        &mut self, found: Vec<Found>, binned: &HashSet<(u64, i64)>, read: bool,
    ) -> std::io::Result<bool> {
        self.may_write()?;
        let old = self.view.clone();
        let mut by_path: HashMap<&[u8], &Doc> =
            old.docs.iter().map(|d| (d.path.as_slice(), d)).collect();
        let mut docs = Vec::with_capacity(found.len());
        let mut fresh = Vec::new();
        let kind = |path: &[u8]| if read && is_pdf(path) { PENDING } else { NAME_ONLY };
        for file in found {
            match by_path.remove(file.path.as_slice()) {
                Some(doc) if doc.size == file.size && doc.mtime == file.mtime => {
                    let mut doc = doc.clone();
                    doc.hidden = false;
                    if doc.status == NAME_ONLY && kind(&doc.path) == PENDING {
                        doc.status = PENDING;
                    }
                    docs.push(doc);
                }
                _ => fresh.push(file),
            }
        }
        // What is left has gone from its path: moved, renamed, binned or deleted.
        let mut gone: HashMap<(u64, i64), Vec<&Doc>> = HashMap::new();
        for doc in old.docs.iter().filter(|d| by_path.contains_key(d.path.as_slice())) {
            gone.entry((doc.size, doc.mtime)).or_default().push(doc);
        }
        let mut next_id = old.next_id;
        for file in fresh {
            let moved = gone.get_mut(&(file.size, file.mtime)).and_then(|same| {
                let name = |path: &[u8]| path.rsplit(|&b| b == b'/').next().map(<[u8]>::to_vec);
                let at = same.iter().position(|d| name(&d.path) == name(&file.path)).unwrap_or(0);
                // A changed file at its own old path was taken out above by its size or time.
                (!same.is_empty() && is_pdf(&same[at].path) == is_pdf(&file.path))
                    .then(|| same.remove(at))
            });
            let doc = match moved {
                Some(doc) => Doc { path: file.path, hidden: false, ..doc.clone() },
                None => {
                    let id = next_id;
                    next_id += 1;
                    Doc {
                        id, status: kind(&file.path), attempts: 0, hidden: false,
                        size: file.size, mtime: file.mtime, path: file.path,
                        titled: false, title: String::new(),
                    }
                }
            };
            docs.push(doc);
        }
        for doc in gone.into_values().flatten() {
            if binned.contains(&(doc.size, doc.mtime)) {
                docs.push(Doc { hidden: true, ..doc.clone() });
            }
        }
        docs.sort_unstable_by_key(|d| d.id);
        if docs == old.docs {
            return Ok(false);
        }
        self.publish(docs, old.segments.clone(), next_id, old.next_segment)?;
        Ok(true)
    }

    /// Takes in what reading gave. A document that changed since it was read is left pending.
    pub fn add(&mut self, readings: Vec<Reading>) -> std::io::Result<()> {
        self.may_write()?;
        let old = self.view.clone();
        let mut docs = old.docs.clone();
        let places: HashMap<&[u8], usize> =
            old.docs.iter().enumerate().map(|(i, d)| (d.path.as_slice(), i)).collect();
        let mut words: BTreeMap<String, Vec<(u32, u8)>> = BTreeMap::new();
        for reading in readings {
            let Some(&at) = places.get(reading.path.as_slice()) else { continue };
            let doc = &mut docs[at];
            if doc.size != reading.size || doc.mtime != reading.mtime {
                continue;
            }
            if doc.status == READ && !doc.titled {
                if let Some(title) = reading.title {
                    (doc.titled, doc.title) = (true, one_line(&title));
                }
                continue;
            }
            if doc.status != PENDING {
                continue;
            }
            if reading.status == FAILED {
                doc.attempts += 1;
                if doc.attempts >= MOST_ATTEMPTS {
                    doc.status = FAILED;
                }
                continue;
            }
            doc.status = reading.status;
            if doc.status != READ {
                continue;
            }
            let mut first: HashMap<String, u8> = HashMap::new();
            for (page, text) in reading.pages.iter().enumerate() {
                words::of_text(text, |word| {
                    if first.len() < MOST_WORDS && !first.contains_key(word) {
                        first.insert(word.to_string(), page.min(u8::MAX as usize) as u8);
                    }
                });
            }
            if first.is_empty() {
                doc.status = EMPTY;
                continue;
            }
            if let Some(title) = reading.title {
                (doc.titled, doc.title) = (true, one_line(&title));
            }
            for (word, page) in first {
                words.entry(word).or_default().push((doc.id, page));
            }
        }
        let mut segments = old.segments.clone();
        let mut next_segment = old.next_segment;
        if !words.is_empty() {
            let mut writer = Writer::default();
            for (word, mut documents) in words {
                documents.sort_unstable();
                writer.push(word.as_bytes(), documents.into_iter());
            }
            segments.push(Arc::new(self.write(writer, next_segment)?));
            next_segment += 1;
        }
        self.publish(docs, segments, old.next_id, next_segment)
    }

    fn write(&self, writer: Writer, number: u32) -> std::io::Result<Segment> {
        let path = self.dir.join(segment_name(number));
        writer.save(&path)?;
        Segment::open(&path, number).ok_or_else(|| std::io::ErrorKind::InvalidData.into())
    }

    /// Merges segments where there are enough to matter, writes the list, and puts the new view
    /// in place of the old.
    fn publish(
        &mut self, docs: Vec<Doc>, mut segments: Vec<Arc<Segment>>, next_id: u32,
        mut next_segment: u32,
    ) -> std::io::Result<()> {
        let live: HashSet<u32> =
            docs.iter().filter(|d| d.status == READ).map(|d| d.id).collect();
        // Small neighbours merge as they come, so that there are few segments and each word is
        // rewritten only a few times.
        let mut from = segments.len().saturating_sub(1);
        let mut size = segments.last().map_or(0, |s| s.bytes());
        while from > 0 && segments[from - 1].bytes() <= size * 2 {
            from -= 1;
            size += segments[from].bytes();
        }
        if segments.len() > MOST_SEGMENTS || self.mostly_dead(&segments, &live) {
            from = 0;
        }
        let all_dead = from == 0 && !segments.is_empty() && live.is_empty();
        if segments.len() - from > 1 || all_dead || (from == 0 && self.mostly_dead(&segments, &live)) {
            let writer = merge(&segments[from..], &live);
            let merged = self.write(writer, next_segment)?;
            next_segment += 1;
            segments.truncate(from);
            if !merged.is_empty() {
                segments.push(Arc::new(merged));
            }
        }
        let view = View {
            docs, segments, next_id, next_segment, generation: self.view.generation + 1,
            named: OnceLock::new(),
        };
        save(&self.dir, &view)?;
        self.view = Arc::new(view);
        self.sweep();
        Ok(())
    }

    fn mostly_dead(&self, segments: &[Arc<Segment>], live: &HashSet<u32>) -> bool {
        // Ids that any segment still holds.
        let mut held = HashSet::new();
        // A sample of words is enough to tell: each document is in many.
        for segment in segments {
            for i in (0..segment.len()).step_by(7) {
                held.extend(segment.postings(i).map(|(doc, _)| doc));
            }
        }
        let dead = held.iter().filter(|id| !live.contains(id)).count();
        dead * 100 > held.len() * DEAD_SHARE
    }
}

/// Calls `found` with each word that any of `segments` has, in order, and every (document, page)
/// of it, until it returns false. A document is in one segment only.
fn each_word(segments: &[Arc<Segment>], mut found: impl FnMut(&[u8], &[(u32, u8)]) -> bool) {
    let mut at = vec![0; segments.len()];
    let mut documents: Vec<(u32, u8)> = Vec::new();
    loop {
        let word = segments.iter().zip(&at)
            .filter(|(s, &i)| i < s.len())
            .map(|(s, &i)| s.word(i))
            .min();
        let Some(word) = word else { return };
        documents.clear();
        for (s, i) in segments.iter().zip(at.iter_mut()) {
            if *i < s.len() && s.word(*i) == word {
                documents.extend(s.postings(*i));
                *i += 1;
            }
        }
        if !found(word, &documents) {
            return;
        }
    }
}

/// One segment of all the words of `segments` for the documents in `live`.
fn merge(segments: &[Arc<Segment>], live: &HashSet<u32>) -> Writer {
    let mut writer = Writer::default();
    let mut kept: Vec<(u32, u8)> = Vec::new();
    each_word(segments, |word, documents| {
        kept.clear();
        kept.extend(documents.iter().filter(|(doc, _)| live.contains(doc)));
        // A later segment's documents are newer, so these are near to order already.
        kept.sort_unstable();
        writer.push(word, kept.iter().copied());
        true
    });
    writer
}

/// A title as it is kept: on one line, as the list of titles is handed over, and not long.
fn one_line(title: &str) -> String {
    let words: Vec<&str> =
        title.split(|c: char| c.is_whitespace() || c.is_control()).filter(|w| !w.is_empty()).collect();
    words.join(" ").chars().take(MOST_TITLE).collect()
}

/// Empties the folder of all but the lock.
fn clear(dir: &Path) {
    for entry in std::fs::read_dir(dir).into_iter().flatten().flatten() {
        if entry.file_name() != LOCK {
            let _ = std::fs::remove_file(entry.path());
        }
    }
}

/// The folder's lock, if nobody holds it.
fn lock(dir: &Path) -> Option<File> {
    let file = File::options().create(true).truncate(false).write(true).open(dir.join(LOCK)).ok()?;
    // SAFETY: the descriptor is the open file's own.
    let held = unsafe { libc::flock(file.as_raw_fd(), libc::LOCK_EX | libc::LOCK_NB) } == 0;
    held.then_some(file)
}

fn segment_name(number: u32) -> String {
    format!("words.{number}")
}

fn save(dir: &Path, view: &View) -> std::io::Result<()> {
    let mut body = Vec::new();
    let number = |body: &mut Vec<u8>, n: u32| body.extend_from_slice(&n.to_le_bytes());
    number(&mut body, view.next_id);
    number(&mut body, view.next_segment);
    number(&mut body, view.segments.len() as u32);
    for segment in &view.segments {
        number(&mut body, segment.number);
    }
    number(&mut body, view.docs.len() as u32);
    for doc in &view.docs {
        number(&mut body, doc.id);
        body.extend_from_slice(&[doc.status, doc.attempts, u8::from(doc.hidden)]);
        body.extend_from_slice(&doc.size.to_le_bytes());
        body.extend_from_slice(&doc.mtime.to_le_bytes());
        number(&mut body, doc.path.len() as u32);
        body.extend_from_slice(&doc.path);
        body.push(u8::from(doc.titled));
        number(&mut body, doc.title.len() as u32);
        body.extend_from_slice(doc.title.as_bytes());
    }
    let temporary = dir.join(format!("{LIST}.tmp"));
    let mut file = std::fs::File::create(&temporary)?;
    file.write_all(MAGIC)?;
    file.write_all(&checksum(&body).to_le_bytes())?;
    file.write_all(&body)?;
    file.sync_all()?;
    std::fs::rename(&temporary, dir.join(LIST))
}

/// Bytes taken from the front.
struct Take<'a>(&'a [u8]);

impl<'a> Take<'a> {
    fn bytes(&mut self, n: usize) -> Option<&'a [u8]> {
        let head = self.0.get(..n)?;
        self.0 = &self.0[n..];
        Some(head)
    }

    fn array<const N: usize>(&mut self) -> Option<[u8; N]> {
        self.bytes(N)?.try_into().ok()
    }

    fn number(&mut self) -> Option<u32> {
        self.array().map(u32::from_le_bytes)
    }
}

fn load(dir: &Path) -> Option<View> {
    let data = std::fs::read(dir.join(LIST)).ok()?;
    let mut data = Take(&data);
    let magic = data.bytes(8)?;
    let titles = magic == MAGIC;
    if !(titles || magic == UNTITLED_MAGIC) ||
        u64::from_le_bytes(data.array()?) != checksum(data.0) {
        return None;
    }
    let next_id = data.number()?;
    let next_segment = data.number()?;
    let mut segments = Vec::new();
    for _ in 0..data.number()? {
        let number = data.number()?;
        segments.push(Arc::new(Segment::open(&dir.join(segment_name(number)), number)?));
    }
    let count = data.number()?;
    let mut docs: Vec<Doc> = Vec::new();
    for _ in 0..count {
        let id = data.number()?;
        let [status, attempts, hidden] = data.array()?;
        let size = u64::from_le_bytes(data.array()?);
        let mtime = i64::from_le_bytes(data.array()?);
        let length = data.number()? as usize;
        let path = data.bytes(length)?.to_vec();
        if id >= next_id || docs.last().is_some_and(|d| d.id >= id) {
            return None;
        }
        let (mut titled, mut title) = (false, String::new());
        if titles {
            let [looked] = data.array()?;
            let length = data.number()? as usize;
            titled = looked != 0;
            title = String::from_utf8(data.bytes(length)?.to_vec()).ok()?;
        }
        docs.push(Doc {
            id, status, attempts, hidden: hidden != 0, size, mtime, path, titled, title,
        });
    }
    let view =
        View { docs, segments, next_id, next_segment, generation: 1, named: OnceLock::new() };
    data.0.is_empty().then_some(view)
}

#[cfg(test)]
mod tests;
