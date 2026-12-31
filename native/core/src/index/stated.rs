//! Searches that need sizes or times, which the index doesn't hold: the entries that pass
//! everything else are stat'ed, side by side, and what is learnt is kept while searching.

use super::{Filter, Index, Rank, ROOT, SEP};
use crate::packed::{self, EntryType};
use std::ffi::OsStr;
use std::os::unix::ffi::OsStrExt;
use std::os::unix::fs::MetadataExt;
use std::sync::atomic::{AtomicBool, AtomicI64, AtomicUsize, Ordering};
use std::sync::OnceLock;

const UNREAD: i64 = i64::MIN;
/// As many as list.rs gives a folder's stats; fewer entries than the second stay on one thread.
const THREADS: usize = 8;
const PARALLEL_MIN: usize = 256;
/// Entries between looks at whether the search has been cancelled.
const CANCEL_EVERY: usize = 64;
/// Matches stat'ed at a time when the best come first, so that it can stop once it has enough.
const BATCH: usize = 1024;

/// The sizes and times read so far, one slot for each entry of one index.
pub struct StatCache {
    /// (size, mtime) pairs, made when the first is asked for: most searches ask for none.
    slots: OnceLock<Vec<AtomicI64>>,
}

impl StatCache {
    pub fn new(_index: &Index) -> StatCache {
        StatCache { slots: OnceLock::new() }
    }

    /// (size, mtime) of entry `i`, or -1 for both if it can't be read.
    fn get(&self, index: &Index, i: usize) -> (i64, i64) {
        let slots = self.slots
            .get_or_init(|| (0..index.len() * 2).map(|_| AtomicI64::new(UNREAD)).collect());
        let size = slots[i * 2].load(Ordering::Acquire);
        if size != UNREAD {
            return (size, slots[i * 2 + 1].load(Ordering::Relaxed));
        }
        let path = index.path(i as u32);
        let (size, time) = std::fs::symlink_metadata(OsStr::from_bytes(&path))
            .map_or((-1, -1), |m| (m.len() as i64, m.mtime()));
        slots[i * 2 + 1].store(time, Ordering::Relaxed);
        slots[i * 2].store(size, Ordering::Release);
        (size, time)
    }

    /// Reads the entries of `ids` that aren't yet, on several threads. False if cancelled.
    fn fill(&self, index: &Index, ids: &[u32], cancel: &AtomicBool) -> bool {
        let read = |part: &[u32]| {
            for (n, &id) in part.iter().enumerate() {
                if n % CANCEL_EVERY == 0 && cancel.load(Ordering::Relaxed) {
                    return;
                }
                self.get(index, id as usize);
            }
        };
        if ids.len() < PARALLEL_MIN {
            read(ids);
        } else {
            std::thread::scope(|scope| {
                let read = &read;
                for part in ids.chunks(ids.len().div_ceil(THREADS)) {
                    scope.spawn(move || read(part));
                }
            });
        }
        !cancel.load(Ordering::Relaxed)
    }
}

/// The times and sizes an entry may have. The least of each is in, the most is out.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub struct Bounds {
    pub since: i64,
    pub until: i64,
    pub least: i64,
    pub most: i64,
}

impl Bounds {
    pub const NONE: Bounds = Bounds { since: i64::MIN, until: i64::MAX, least: 0, most: i64::MAX };

    fn timed(&self) -> bool {
        self.since != i64::MIN || self.until != i64::MAX
    }

    fn sized(&self) -> bool {
        self.least > 0 || self.most != i64::MAX
    }

    /// A folder has no size of its own, so a size leaves it out.
    fn holds(&self, folder: bool, (size, time): (i64, i64)) -> bool {
        size >= 0
            && (!self.timed() || (time >= self.since && time < self.until))
            && (!self.sized() || (!folder && size >= self.least && size < self.most))
    }

    pub(super) fn pass(&self, index: &Index, stats: &StatCache, i: usize) -> bool {
        if !self.timed() && !self.sized() {
            return true;
        }
        let folder = index.kind[i] == EntryType::Directory as u8;
        // Not worth a read.
        if folder && self.sized() {
            return false;
        }
        self.holds(folder, stats.get(index, i))
    }
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Order {
    /// Best match first; without words, newest first.
    Best,
    Newest,
    Largest,
}

/// One index to search: the phone's, or a card's or drive's.
pub struct Part<'a> {
    pub index: &'a Index,
    pub stats: &'a StatCache,
    /// Folders whose contents another part has.
    pub skip: &'a [&'a [u8]],
}

/// What puts hits of several parts in one order: lower first.
type Key = (i64, u8, u32);

struct Hit {
    key: Key,
    path: Vec<u8>,
    kind: u8,
}

pub struct Search<'a> {
    pub query: &'a [u8],
    pub limit: usize,
    pub types: u32,
    pub sources: &'a [&'a [u8]],
    pub bounds: Bounds,
    pub order: Order,
    /// Whether a listing without words has hidden files, and what is in hidden folders.
    pub hidden: bool,
}

/// How many entries `search` would list with no limit. None if cancelled, or if it narrows by
/// size or time, which only reading every candidate could tell.
pub fn count_stated(parts: &[Part], search: &Search, cancel: &AtomicBool) -> Option<usize> {
    if search.bounds != Bounds::NONE {
        return None;
    }
    let count = AtomicUsize::new(0);
    for part in parts {
        let index = part.index;
        let filter = Filter { types: search.types, sources: search.sources, stated: None };
        let allow = index.allow(&filter);
        let counted = |i: usize| {
            if part.skip.is_empty() || !part.skipped(&index.path(i as u32)) {
                count.fetch_add(1, Ordering::Relaxed);
            }
        };
        if has_words(search.query) {
            // Counted as they are offered, so that all of them are never held or sorted.
            index.ranked(search.query, 1, cancel, |i| {
                let passes = allow(i);
                if passes {
                    counted(i);
                }
                passes
            });
        } else {
            let hidden = (!search.hidden).then(|| index.hidden());
            (0..index.len())
                .filter(|&i| listed(index, search, i))
                .filter(|&i| hidden.as_ref().is_none_or(|h| !h[i]) && allow(i))
                .for_each(counted);
        }
    }
    let count = count.into_inner();
    (!cancel.load(Ordering::Relaxed)).then_some(count)
}

/// Full paths of what `search` asks for, as [`Index::search`] gives them. Empty if cancelled.
pub fn search_stated(parts: &[Part], search: &Search, cancel: &AtomicBool) -> Vec<u8> {
    let mut hits = Vec::new();
    for part in parts {
        hits.extend(part.hits(search, cancel));
        if cancel.load(Ordering::Relaxed) {
            return packed::empty();
        }
    }
    // Stable, so that equal ones keep their part's order.
    hits.sort_by_key(|hit| hit.key);
    hits.truncate(search.limit);
    packed::pack(hits.iter().map(|hit| (hit.path.as_slice(), hit.kind)))
}

/// Without words, filters list files; folders only where they are asked for.
fn listed(index: &Index, search: &Search, i: usize) -> bool {
    search.types != 0 || index.kind[i] != EntryType::Directory as u8
}

fn has_words(query: &[u8]) -> bool {
    query.iter().any(|&b| !b.is_ascii_whitespace() && b != SEP)
}

impl Part<'_> {
    fn skipped(&self, path: &[u8]) -> bool {
        self.skip.iter().any(|root| path.strip_prefix(*root).is_some_and(|r| r.starts_with(b"/")))
    }

    /// Everything that passes what costs no read, the best matches first if there are words.
    fn candidates(&self, search: &Search, cancel: &AtomicBool) -> Vec<Rank> {
        let index = self.index;
        let filter = Filter { types: search.types, sources: search.sources, stated: None };
        let allow = index.allow(&filter);
        if has_words(search.query) {
            return index.ranked(search.query, usize::MAX, cancel, allow);
        }
        let hidden = (!search.hidden).then(|| index.hidden());
        (0..index.len())
            .filter(|&i| listed(index, search, i))
            .filter(|&i| hidden.as_ref().is_none_or(|h| !h[i]) && allow(i))
            .map(|i| (0, 0, 0, i as u32))
            .collect()
    }

    fn hits(&self, search: &Search, cancel: &AtomicBool) -> Vec<Hit> {
        let index = self.index;
        let bounds = &search.bounds;
        let hit = |id: u32, key: Key| {
            let path = index.path(id);
            (!self.skipped(&path)).then(|| Hit { key, path, kind: index.kind[id as usize] })
        };
        let folder = |id: u32| index.kind[id as usize] == EntryType::Directory as u8;
        let words = has_words(search.query);
        let ranked = self.candidates(search, cancel);
        // Folders have no size.
        let ranked: Vec<Rank> =
            ranked.into_iter().filter(|r| !bounds.sized() || !folder(r.3)).collect();
        let ids: Vec<u32> = ranked.iter().map(|r| r.3).collect();
        let order = if !words && search.order == Order::Best { Order::Newest } else { search.order };
        let mut found = Vec::new();
        if order == Order::Best {
            for (batch, ids) in ranked.chunks(BATCH).zip(ids.chunks(BATCH)) {
                if !self.stats.fill(index, ids, cancel) {
                    return Vec::new();
                }
                for &(missing, place, len, id) in batch {
                    if found.len() < search.limit && bounds.pass(index, self.stats, id as usize) {
                        found.extend(hit(id, (i64::from(missing), place, len)));
                    }
                }
                if found.len() >= search.limit {
                    break;
                }
            }
            return found;
        }
        if !self.stats.fill(index, &ids, cancel) {
            return Vec::new();
        }
        let mut keyed: Vec<(i64, usize, u32)> = ids
            .iter()
            .enumerate()
            .filter(|&(_, &id)| bounds.pass(index, self.stats, id as usize))
            .map(|(at, &id)| {
                let (size, time) = self.stats.get(index, id as usize);
                let value = match order {
                    // A folder's own size says nothing: they come last.
                    Order::Largest if folder(id) => -1,
                    Order::Largest => size,
                    _ => time,
                };
                (-value, at, id)
            })
            .collect();
        keyed.sort_unstable();
        for (value, _, id) in keyed {
            if found.len() == search.limit {
                break;
            }
            found.extend(hit(id, (value, 0, 0)));
        }
        found
    }
}

impl Index {
    /// Whether each entry, or a folder above it, is hidden.
    fn hidden(&self) -> Vec<bool> {
        let mut hidden = vec![false; self.len()];
        // Parents come first, so one pass reaches everything below.
        for i in 0..hidden.len() {
            let parent = self.parent[i];
            hidden[i] = self.name(i).first() == Some(&b'.')
                || (parent != ROOT && hidden[parent as usize]);
        }
        hidden
    }
}
