//! Words looked for inside documents. Every typed word must be there, as the start of a word or,
//! where little is found that way, with small typos; a word may be in the name instead, as long
//! as one is inside. Rarer words rank higher, and newer documents first among equals.

use super::segment::Segment;
use super::{words, Doc, View};
use crate::index::{kinds, typos, Word};
use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, Ordering};

const MOST_WORDS: usize = 8;
/// The fewest letters worth looking for.
const SHORTEST_QUERY: usize = 2;
/// With fewer documents than this for a word as typed, similar words are looked for.
const FEW: usize = 8;
/// What a match is worth: the whole word, the start of one, and each way with typos.
const WHOLE: f32 = 1.0;
const START: f32 = 0.7;
const TYPO: f32 = 0.35;
const IN_NAME: f32 = 0.2;
/// Below this many words to look through, one thread is faster.
const PARALLEL_MIN: usize = 40_000;
/// Scores closer than this count as equal, so that the newer comes first.
const SCORE_STEP: f32 = 4.0;

pub const ORDER_BEST: u8 = 0;
pub const ORDER_NEWEST: u8 = 1;
pub const ORDER_LARGEST: u8 = 2;

pub struct Query<'a> {
    pub text: &'a str,
    pub order: u8,
    /// Times since and until, then sizes at least and under, as the filters give them.
    pub bounds: Option<(i64, i64, u64, u64)>,
    pub limit: usize,
}

#[derive(Debug)]
pub struct Hit<'a> {
    pub doc: &'a Doc,
    /// The page, from 0, of the rarest of the words.
    pub page: u8,
    /// The word found there, folded.
    pub term: Vec<u8>,
    score: f32,
}

/// One word of the query in one segment: the words it matches there, and how well.
type Matches = Vec<(usize, usize, f32)>;

fn matches(segments: &[&Segment], typed: &str, cancel: &AtomicBool) -> Matches {
    let key = typed.as_bytes();
    let mut found = Matches::new();
    let mut documents = 0;
    for (s, segment) in segments.iter().enumerate() {
        let mut i = segment.lower_bound(key);
        while i < segment.len() && segment.word(i).starts_with(key) {
            found.push((s, i, if segment.word(i).len() == key.len() { WHOLE } else { START }));
            if documents < FEW {
                documents += segment.postings(i).take(FEW).count();
            }
            i += 1;
        }
    }
    let letters = typed.chars().count();
    let allowed = typos(letters);
    if documents >= FEW || allowed == 0 {
        return found;
    }
    let Some(word) = Word::new(key) else { return found };
    let similar = |s: usize, from: usize, to: usize| {
        let segment = segments[s];
        let mut near = Matches::new();
        for i in from..to {
            if i % 4096 == 0 && cancel.load(Ordering::Relaxed) {
                break;
            }
            let whole = segment.word(i);
            if whole.starts_with(key) {
                continue;
            }
            // Only the start of a word counts: what is typed is a beginning.
            let start = std::str::from_utf8(whole).map_or(whole, |text| {
                let end = text.char_indices().nth(letters + usize::from(allowed));
                &whole[..end.map_or(whole.len(), |(at, _)| at)]
            });
            let distance = word.distance(start, kinds(start));
            if distance <= allowed {
                near.push((s, i, TYPO / f32::from(distance.max(1))));
            }
        }
        near
    };
    let total: usize = segments.iter().map(|s| s.len()).sum();
    let threads = if total < PARALLEL_MIN {
        1
    } else {
        std::thread::available_parallelism().map_or(1, |n| n.get()).min(4)
    };
    let step = total.div_ceil(threads).max(1);
    let parts: Vec<(usize, usize, usize)> = segments.iter().enumerate()
        .flat_map(|(s, segment)| {
            (0..segment.len()).step_by(step)
                .map(move |from| (s, from, (from + step).min(segment.len())))
        })
        .collect();
    std::thread::scope(|scope| {
        let similar = &similar;
        let mut parts = parts.into_iter();
        let first = parts.next();
        let others: Vec<_> =
            parts.map(|(s, from, to)| scope.spawn(move || similar(s, from, to))).collect();
        if let Some((s, from, to)) = first {
            found.extend(similar(s, from, to));
        }
        for other in others {
            found.extend(other.join().unwrap_or_default());
        }
    });
    found
}

/// The documents that have the words of `query`, best first. Nothing if cancelled, or for less
/// than two letters.
pub fn search<'a>(view: &'a View, query: &Query, cancel: &AtomicBool) -> Vec<Hit<'a>> {
    let mut typed: Vec<String> = Vec::new();
    words::each(query.text, 1, |w| {
        if typed.len() < MOST_WORDS && !typed.iter().any(|t| t == w) {
            typed.push(w.to_string());
        }
    });
    if !typed.iter().any(|w| w.chars().count() >= SHORTEST_QUERY) || view.segments.is_empty() {
        return Vec::new();
    }
    let segments: Vec<&Segment> = view.segments.iter().map(|s| s.as_ref()).collect();
    let slots = view.slots();
    let count = view.docs.len();
    let indexed = view.docs.iter().filter(|d| d.status == super::READ).count().max(1) as f32;

    // For each document: which words it has inside, its score, and the rarest one's place.
    let mut has = vec![0u8; count];
    let mut score = vec![0f32; count];
    let mut rarest = vec![(0f32, 0u8, 0u32, 0u32); count];
    let mut best = vec![0f32; count];
    let mut place = vec![(0f32, 0u8, 0u32, 0u32); count];
    for (w, word) in typed.iter().enumerate() {
        let found = matches(&segments, word, cancel);
        if cancel.load(Ordering::Relaxed) {
            return Vec::new();
        }
        // How many documents each matched word is in, over all segments.
        let mut frequency: HashMap<&[u8], u32> = HashMap::new();
        if segments.len() > 1 {
            for &(s, i, _) in &found {
                *frequency.entry(segments[s].word(i)).or_default() +=
                    segments[s].postings(i).count() as u32;
            }
        }
        best.iter_mut().for_each(|b| *b = 0.0);
        for (n, &(s, i, quality)) in found.iter().enumerate() {
            if n % 1024 == 0 && cancel.load(Ordering::Relaxed) {
                return Vec::new();
            }
            let in_all = match frequency.get(segments[s].word(i)) {
                Some(&n) => n,
                None => segments[s].postings(i).count() as u32,
            };
            let rarity = (1.0 + indexed / in_all.max(1) as f32).ln();
            let worth = quality * rarity;
            for (id, page) in segments[s].postings(i) {
                let Some(&at) = slots.get(id as usize) else { continue };
                let Some(value) = best.get_mut(at as usize) else { continue };
                if worth > *value {
                    *value = worth;
                    place[at as usize] = (rarity, page, s as u32, i as u32);
                }
            }
        }
        for at in 0..count {
            if best[at] > 0.0 {
                has[at] |= 1 << w;
                score[at] += best[at];
                if place[at].0 > rarest[at].0 {
                    rarest[at] = place[at];
                }
            }
        }
    }

    let full = ((1u16 << typed.len()) - 1) as u8;
    let mut hits = Vec::new();
    let mut name = String::new();
    for (at, doc) in view.docs.iter().enumerate() {
        if has[at] == 0 || doc.hidden || doc.status != super::READ {
            continue;
        }
        let mut have = has[at];
        let mut total = score[at];
        if have != full {
            words::fold(&String::from_utf8_lossy(doc.name()), &mut name);
            for (w, word) in typed.iter().enumerate() {
                if have & (1 << w) == 0 && name.contains(word.as_str()) {
                    have |= 1 << w;
                    total += IN_NAME;
                }
            }
        }
        if have != full {
            continue;
        }
        if let Some((since, until, least, most)) = query.bounds {
            if doc.mtime < since || doc.mtime >= until || doc.size < least || doc.size >= most {
                continue;
            }
        }
        let (_, page, s, i) = rarest[at];
        hits.push(Hit { doc, page, term: segments[s as usize].word(i as usize).to_vec(),
            score: total });
    }
    match query.order {
        ORDER_NEWEST => hits.sort_by_key(|h| (std::cmp::Reverse(h.doc.mtime), h.doc.id)),
        ORDER_LARGEST => hits.sort_by_key(|h| (std::cmp::Reverse(h.doc.size), h.doc.id)),
        _ => hits.sort_by_key(|h| {
            (std::cmp::Reverse((h.score * SCORE_STEP) as i64),
                std::cmp::Reverse(h.doc.mtime), h.doc.id)
        }),
    }
    hits.truncate(query.limit);
    hits
}
