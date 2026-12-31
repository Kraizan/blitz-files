//! How alike two documents are: the share of their words that they have in common, each word
//! weighed by how rare it is, from the first pages and with numbers left out. And, from that, the
//! documents most like one, found when asked for and kept nowhere.

use super::names::{original, split};
use super::{each_word, words, Doc, View, READ};
use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, Ordering};

/// Words past these pages say little about what kind of document it is.
pub(super) const FIRST_PAGES: u8 = 3;
/// Documents this alike are shown. On 110 real ones, this gave 58 a match and all looked right.
const ALIKE: f32 = 0.2;
/// Two with one title are alike with no more than this in common.
const SAME_TITLE: f32 = 0.05;
/// A title of fewer words, such as "Invoice", is on too much to count.
const TITLE_WORDS: usize = 2;
/// Words between looks at whether the answer is still wanted.
const CANCEL_EVERY: usize = 4096;

/// Whether a word says anything about the kind: numbers, and words with them, are what differs
/// between files of one kind.
pub(super) fn telling(word: &[u8]) -> bool {
    !word.iter().any(u8::is_ascii_digit)
}

/// The weight of a word that `with` of `texts` documents have.
pub(super) fn rarity(texts: usize, with: usize) -> f32 {
    (texts as f32 / with.max(1) as f32).ln()
}

/// From the weight of the words two documents share and of all the words of each.
pub(super) fn likeness(shared: f32, a: f32, b: f32) -> f32 {
    let all = a + b - shared;
    if all > 0.0 { shared / all } else { 0.0 }
}

#[derive(Debug)]
pub struct Alike<'a> {
    pub doc: &'a Doc,
    pub likeness: f32,
    /// The same file: its size, and its name but for the marks of a copy.
    pub copy: bool,
}

pub(super) fn copy_key(doc: &Doc) -> (String, u64) {
    let name = String::from_utf8_lossy(doc.name());
    let (stem, ending) = split(&name);
    (format!("{}.{}", original(stem), ending.to_lowercase()), doc.size)
}

/// A title as two are compared, or `None` for one that says too little.
pub(super) fn title_key(title: &str) -> Option<String> {
    let mut found = Vec::new();
    words::each(title, 1, |w| found.push(w.to_string()));
    (found.len() >= TITLE_WORDS).then(|| found.join(" "))
}

/// The documents most like the one at `path`: its copies first, then the likest. Copies of
/// another are one. Nothing for a document with no text, or if cancelled.
pub fn similar<'a>(view: &'a View, path: &[u8], limit: usize, cancel: &AtomicBool) -> Vec<Alike<'a>> {
    let Some(asked) = view.docs.iter().find(|d| !d.hidden && d.path == path) else {
        return Vec::new();
    };
    // One document for each set of copies, one that has been read if any has.
    let mut items: Vec<&Doc> = Vec::new();
    let mut seen: HashMap<(String, u64), usize> = HashMap::with_capacity(view.docs.len());
    for doc in view.docs.iter().filter(|d| !d.hidden) {
        let at = *seen.entry(copy_key(doc)).or_insert_with(|| {
            items.push(doc);
            items.len() - 1
        });
        if items[at].status != READ && doc.status == READ {
            items[at] = doc;
        }
    }
    let key = copy_key(asked);
    let this = seen[&key];
    if asked.status == READ {
        items[this] = asked;
    }
    if items[this].status != READ {
        return Vec::new();
    }
    let mut item_of = vec![u32::MAX; view.next_id as usize];
    let mut texts = 0;
    for (at, doc) in items.iter().enumerate().filter(|(_, d)| d.status == READ) {
        item_of[doc.id as usize] = at as u32;
        texts += 1;
    }

    // Each document's weight, and the weight of what it shares with this one.
    let mut weight = vec![0f32; items.len()];
    let mut shared = vec![0f32; items.len()];
    let mut with: Vec<usize> = Vec::new();
    let (mut seen_words, mut has_text) = (0usize, false);
    each_word(&view.segments, |word, documents| {
        seen_words += 1;
        if seen_words % CANCEL_EVERY == 0 && cancel.load(Ordering::Relaxed) {
            return false;
        }
        if !telling(word) {
            return true;
        }
        with.clear();
        with.extend(documents.iter()
            .filter(|&&(_, page)| page < FIRST_PAGES)
            .filter_map(|&(id, _)| item_of.get(id as usize).map(|&at| at as usize))
            .filter(|&at| at < items.len()));
        let ours = with.contains(&this);
        has_text |= ours;
        let worth = rarity(texts, with.len());
        for &at in &with {
            weight[at] += worth;
            if ours {
                shared[at] += worth;
            }
        }
        true
    });
    if !has_text || cancel.load(Ordering::Relaxed) {
        return Vec::new();
    }

    let mut found: Vec<Alike> = view.docs.iter()
        .filter(|d| !d.hidden && d.id != asked.id && d.size == asked.size && copy_key(d) == key)
        .map(|doc| Alike { doc, likeness: 1.0, copy: true })
        .collect();
    found.sort_by_key(|a| (std::cmp::Reverse(a.doc.mtime), a.doc.id));
    let copies = found.len();
    let title = title_key(&items[this].title);
    for (at, &doc) in items.iter().enumerate() {
        if at == this || doc.status != READ {
            continue;
        }
        let likeness = likeness(shared[at], weight[this], weight[at]);
        if likeness >= ALIKE
            || likeness >= SAME_TITLE && title.is_some() && title_key(&doc.title) == title {
            found.push(Alike { doc, likeness, copy: false });
        }
    }
    found[copies..].sort_by(|a, b| {
        b.likeness.total_cmp(&a.likeness)
            .then(b.doc.mtime.cmp(&a.doc.mtime)).then(a.doc.id.cmp(&b.doc.id))
    });
    found.truncate(limit);
    found
}
