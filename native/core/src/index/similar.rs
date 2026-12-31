//! What the exact search misses, looked for after it: names that match apart from small typos,
//! accents, spaces, dashes and underscores, and words found in where a file came from.

use super::{lock, Filter, Index, Top, MAX_WORDS, PARALLEL_MIN, ROOT, SEP};
use crate::packed::{self, Reader};
use crate::sort::fold_into;
use memchr::memmem::{self, Finder};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Mutex;

/// A word with no match, among distances.
const NONE: u8 = u8::MAX;
/// The longest word the matcher can hold: one bit for each letter.
const LONGEST: usize = 64;
/// How many similar names are offered at most.
const SIMILAR_LIMIT: usize = 50;
/// Entries between looks at whether the search has been cancelled.
const CANCEL_EVERY: usize = 4096;

/// The typos a word of `letters` letters may have.
pub(crate) fn typos(letters: usize) -> u8 {
    match letters {
        0..=3 => 0,
        4..=7 => 1,
        _ => 2,
    }
}

/// `c`, which is lowercase, without its accent. None for an accent written on its own.
pub(crate) fn plain(c: char) -> Option<char> {
    Some(match c {
        '\u{300}'..='\u{36f}' => return None,
        _ if c < '\u{c0}' => c,
        'à'..='å' | 'ā' | 'ă' | 'ą' | 'ǎ' | '\u{1ea0}'..='\u{1eb7}' => 'a',
        'ç' | 'ć' | 'ĉ' | 'ċ' | 'č' => 'c',
        'ð' | 'ď' | 'đ' => 'd',
        'è'..='ë' | 'ē' | 'ĕ' | 'ė' | 'ę' | 'ě' | '\u{1eb8}'..='\u{1ec7}' => 'e',
        'ĝ' | 'ğ' | 'ġ' | 'ģ' => 'g',
        'ĥ' | 'ħ' => 'h',
        'ì'..='ï' | 'ĩ' | 'ī' | 'ĭ' | 'į' | 'ı' | '\u{1ec8}'..='\u{1ecb}' => 'i',
        'ĵ' => 'j',
        'ķ' => 'k',
        'ĺ' | 'ļ' | 'ľ' | 'ŀ' | 'ł' => 'l',
        'ñ' | 'ń' | 'ņ' | 'ň' => 'n',
        'ò'..='ö' | 'ø' | 'ō' | 'ŏ' | 'ő' | 'ơ' | '\u{1ecc}'..='\u{1ee3}' => 'o',
        'ŕ' | 'ŗ' | 'ř' => 'r',
        'ś' | 'ŝ' | 'ş' | 'š' | 'ș' => 's',
        'ţ' | 'ť' | 'ŧ' | 'ț' => 't',
        'ù'..='ü' | 'ũ' | 'ū' | 'ŭ' | 'ů' | 'ű' | 'ų' | 'ư' | '\u{1ee4}'..='\u{1ef1}' => 'u',
        'ŵ' => 'w',
        'ý' | 'ÿ' | 'ŷ' | '\u{1ef2}'..='\u{1ef9}' => 'y',
        'ź' | 'ż' | 'ž' => 'z',
        _ => c,
    })
}

fn is_separator(c: char) -> bool {
    matches!(c, ' ' | '-' | '_')
}

/// Appends `folded`, a lowercased name, as typos are looked for in it: without accents and
/// separators.
fn loosen(folded: &[u8], out: &mut Vec<u8>) {
    if folded.is_ascii() {
        out.extend(folded.iter().filter(|&&b| !is_separator(b as char)));
        return;
    }
    let mut utf8 = [0u8; 4];
    match std::str::from_utf8(folded) {
        Ok(text) => {
            for c in text.chars().filter(|&c| !is_separator(c)).filter_map(plain) {
                out.extend_from_slice(c.encode_utf8(&mut utf8).as_bytes());
            }
        }
        Err(_) => out.extend(folded.iter().filter(|&&b| !is_separator(b as char))),
    }
}

/// Calls `run` with the characters of loose text. Bytes that aren't UTF-8 count one each.
fn with_chars<T>(loose: &[u8], run: impl FnOnce(&mut dyn Iterator<Item = u32>) -> T) -> T {
    match std::str::from_utf8(loose) {
        Ok(text) => run(&mut text.chars().map(u32::from)),
        Err(_) => run(&mut loose.iter().map(|&b| u32::from(b))),
    }
}

/// One bit for the kind of each character: a letter, a digit, or a share of the rest.
fn kind_bit(c: u32) -> u64 {
    let slot = match c {
        0x61..=0x7a => c - 0x61,
        0x30..=0x39 => 26 + c - 0x30,
        _ => 36 + c % 28,
    };
    1 << slot
}

pub(crate) fn kinds(loose: &[u8]) -> u64 {
    if loose.is_ascii() {
        return loose.iter().fold(0, |mask, &b| mask | kind_bit(u32::from(b)));
    }
    with_chars(loose, |chars| chars.fold(0, |mask, c| mask | kind_bit(c)))
}

/// A typed word, ready to be looked for with typos: Hyyrö's bit-parallel form of the edit
/// distance in which swapping two neighbours costs one.
pub(crate) struct Word {
    /// As typed and lowercased, for exact matches.
    folded: Vec<u8>,
    loose: Vec<u8>,
    finder: Finder<'static>,
    letters: usize,
    allowed: u8,
    kinds: u64,
    ascii: [u64; 128],
    other: Vec<(u32, u64)>,
}

impl Word {
    pub(crate) fn new(folded: &[u8]) -> Option<Word> {
        let mut loose = Vec::new();
        loosen(folded, &mut loose);
        let chars: Vec<u32> = with_chars(&loose, |chars| chars.collect());
        if chars.is_empty() {
            return None;
        }
        let (mut ascii, mut other) = ([0u64; 128], Vec::<(u32, u64)>::new());
        for (i, &c) in chars.iter().take(LONGEST).enumerate() {
            match ascii.get_mut(c as usize) {
                Some(bits) => *bits |= 1 << i,
                None => match other.iter_mut().find(|(o, _)| *o == c) {
                    Some((_, bits)) => *bits |= 1 << i,
                    None => other.push((c, 1 << i)),
                },
            }
        }
        // A longer word than the matcher holds has to be there as it is.
        let allowed = if chars.len() > LONGEST { 0 } else { typos(chars.len()) };
        Some(Word {
            folded: folded.to_vec(),
            finder: Finder::new(&loose).into_owned(),
            letters: chars.len().min(LONGEST),
            allowed,
            kinds: chars.iter().take(LONGEST).fold(0, |mask, &c| mask | kind_bit(c)),
            loose,
            ascii,
            other,
        })
    }

    /// The fewest typos with which this is somewhere in `text`, or [`NONE`] if more than it
    /// may have. `have` is [`kinds`] of the text.
    pub(crate) fn distance(&self, text: &[u8], have: u64) -> u8 {
        // Every kind of character the text lacks costs a typo, which rules out most names.
        if (self.kinds & !have).count_ones() > u32::from(self.allowed) {
            return NONE;
        }
        if self.finder.find(text).is_some() {
            return 0;
        }
        if self.allowed == 0 || text.len() + usize::from(self.allowed) < self.letters {
            return NONE;
        }
        let found = if text.is_ascii() {
            self.scan(text.iter().map(|&b| u32::from(b)))
        } else {
            with_chars(text, |chars| self.scan(chars))
        };
        if found <= usize::from(self.allowed) { found as u8 } else { NONE }
    }

    #[inline(always)]
    fn scan(&self, text: impl Iterator<Item = u32>) -> usize {
        let last = 1u64 << (self.letters - 1);
        let (mut up, mut down, mut diagonal, mut before) = (!0u64, 0u64, 0u64, 0u64);
        let (mut score, mut best) = (self.letters, self.letters);
        for c in text {
            let here = match self.ascii.get(c as usize) {
                Some(&bits) => bits,
                None => self.other.iter().find(|(o, _)| *o == c).map_or(0, |(_, bits)| *bits),
            };
            let swapped = ((!diagonal & here) << 1) & before;
            diagonal = ((here & up).wrapping_add(up) ^ up) | here | down | swapped;
            let mut right = down | !(diagonal | up);
            let mut left = diagonal & up;
            score += usize::from(right & last != 0);
            score -= usize::from(left & last != 0);
            best = best.min(score);
            // Nothing is shifted in: a match may start anywhere in the text.
            right <<= 1;
            left <<= 1;
            up = left | !(diagonal | right);
            down = right & diagonal;
            before = here;
        }
        best
    }
}

fn words(query: &[u8]) -> Vec<Word> {
    let mut folded = Vec::new();
    fold_into(query, &mut folded);
    folded
        .split(|b| b.is_ascii_whitespace() || *b == SEP)
        .filter(|w| !w.is_empty())
        .take(MAX_WORDS)
        .filter_map(Word::new)
        .collect()
}

/// Every name of an index in its loose form, made once, when first needed.
pub(super) struct Loose {
    text: Vec<u8>,
    off: Vec<u32>,
    kinds: Vec<u64>,
}

impl Loose {
    fn name(&self, i: usize) -> &[u8] {
        &self.text[self.off[i] as usize..self.off[i + 1] as usize]
    }
}

/// Words that count as part of some entries, such as where a download came from.
#[derive(Default)]
pub struct Extras {
    /// By id.
    entries: Vec<Extra>,
}

struct Extra {
    id: u32,
    folded: Vec<u8>,
    loose: Vec<u8>,
}

impl Extras {
    pub fn is_empty(&self) -> bool {
        self.entries.is_empty()
    }

    fn get(&self, id: usize) -> Option<&Extra> {
        let at = self.entries.binary_search_by_key(&(id as u32), |e| e.id).ok()?;
        self.entries.get(at)
    }
}

/// What [`Index::similar`] found: first the entries whose words are all there as typed once
/// their extra words count, then the names that are only similar.
pub struct Similar {
    pub paths: Vec<u8>,
    /// How many of them come first, ahead of the similar ones.
    pub extra: usize,
}

impl Similar {
    fn nothing() -> Similar {
        Similar { paths: packed::empty(), extra: 0 }
    }
}

impl Index {
    /// The extra words of the entries at `paths`, a packed list of full paths. `words` is a packed
    /// list in the same order. Paths the index lacks are left out.
    pub fn extras(&self, paths: &[u8], words: &[u8]) -> Extras {
        let Some(words) = Reader::new(words) else { return Extras::default() };
        let mut entries: Vec<Extra> = self
            .locate_each(paths)
            .into_iter()
            .enumerate()
            .filter_map(|(i, id)| {
                let mut folded = Vec::new();
                fold_into(words.name(i)?, &mut folded);
                let mut loose = Vec::new();
                loosen(&folded, &mut loose);
                Some(Extra { id: id?, folded, loose })
            })
            .collect();
        entries.sort_unstable_by_key(|e| e.id);
        entries.dedup_by_key(|e| e.id);
        Extras { entries }
    }

    fn loose(&self) -> &Loose {
        self.loose.get_or_init(|| {
            let mut loose = Loose {
                text: Vec::with_capacity(self.folded.len()),
                off: Vec::with_capacity(self.len() + 1),
                kinds: Vec::with_capacity(self.len()),
            };
            loose.off.push(0);
            for i in 0..self.len() {
                let from = loose.text.len();
                loosen(self.folded_name(i), &mut loose.text);
                loose.kinds.push(kinds(&loose.text[from..]));
                loose.off.push(loose.text.len() as u32);
            }
            loose
        })
    }

    /// What to add to the `exact` matches that [`Index::search_filtered`] found for the same
    /// query and filter. Similar names are looked for only if there are fewer than `screenful`
    /// matches without them.
    #[allow(clippy::too_many_arguments)]
    pub fn similar(
        &self, query: &[u8], limit: usize, filter: &Filter, extras: &Extras,
        exact: usize, screenful: usize, cancel: &AtomicBool,
    ) -> Similar {
        let words = words(query);
        if words.is_empty() || limit == 0 || self.is_empty() {
            return Similar::nothing();
        }
        let allow = self.allow(filter);
        let (first, taken) = self.by_extras(&words, limit.saturating_sub(exact), extras, &allow, cancel);
        let extra = first.len();
        let mut ids = first;
        if exact + extra < screenful {
            let room = limit.saturating_sub(exact + extra).min(SIMILAR_LIMIT);
            ids.extend(self.by_typos(&words, room, extras, &taken, &allow, cancel));
        }
        if cancel.load(Ordering::Relaxed) || ids.is_empty() {
            return Similar::nothing();
        }
        Similar { paths: self.pack_ids(ids.into_iter()), extra }
    }

    /// Which of `words` are in entry `i`'s name, and which in it or a folder above, as typed.
    fn found(&self, words: &[Word], i: usize) -> (u32, u32) {
        let (mut own, mut all) = (0u32, 0u32);
        let mut at = i;
        loop {
            let name = self.folded_name(at);
            for (w, word) in words.iter().enumerate() {
                if memmem::find(name, &word.folded).is_some() {
                    all |= 1 << w;
                    if at == i {
                        own |= 1 << w;
                    }
                }
            }
            if self.parent[at] == ROOT {
                return (own, all);
            }
            at = self.parent[at] as usize;
        }
    }

    /// The entries that match as typed once their extra words count, best first, and the ids
    /// of all of them, in order, for the similar names to leave out.
    fn by_extras(
        &self, words: &[Word], limit: usize, extras: &Extras, allow: &impl Fn(usize) -> bool,
        cancel: &AtomicBool,
    ) -> (Vec<u32>, Vec<u32>) {
        let full = (1u32 << words.len()) - 1;
        let mut top = Top::new(limit);
        let mut taken = Vec::new();
        for (n, extra) in extras.entries.iter().enumerate() {
            if n % CANCEL_EVERY == 0 && cancel.load(Ordering::Relaxed) {
                break;
            }
            let i = extra.id as usize;
            if i >= self.len() {
                continue;
            }
            let mut told = 0u32;
            for (w, word) in words.iter().enumerate() {
                if memmem::find(&extra.folded, &word.folded).is_some() {
                    told |= 1 << w;
                }
            }
            if told == 0 {
                continue;
            }
            let (own, all) = self.found(words, i);
            // All in the names: the exact search has it.
            if (own != 0 && all == full) || all | told != full || !allow(i) {
                continue;
            }
            taken.push(extra.id);
            let missing = (words.len() as u32 - own.count_ones()) as u8;
            top.offer((missing, 0, self.folded_name(i).len() as u32, extra.id));
        }
        (top.heap.into_sorted_vec().into_iter().map(|r| r.3).collect(), taken)
    }

    /// The entries that match apart from typos, accents and separators, fewest typos first.
    fn by_typos(
        &self, words: &[Word], limit: usize, extras: &Extras, taken: &[u32],
        allow: &(impl Fn(usize) -> bool + Sync), cancel: &AtomicBool,
    ) -> Vec<u32> {
        if limit == 0 {
            return Vec::new();
        }
        let loose = self.loose();
        let count = words.len();
        // The distance of every word from every name, on a few threads.
        let mut own = vec![NONE; self.len() * count];
        let threads = if self.len() < PARALLEL_MIN {
            1
        } else {
            std::thread::available_parallelism().map_or(1, |n| n.get()).min(4)
        };
        let chunk = self.len().div_ceil(threads);
        let measure = |start: usize, part: &mut [u8]| {
            for (k, slots) in part.chunks_mut(count).enumerate() {
                if k % CANCEL_EVERY == 0 && cancel.load(Ordering::Relaxed) {
                    return;
                }
                let i = start + k;
                for (word, slot) in words.iter().zip(slots) {
                    *slot = word.distance(loose.name(i), loose.kinds[i]);
                }
            }
        };
        std::thread::scope(|scope| {
            let measure = &measure;
            let mut parts = own.chunks_mut(chunk * count).enumerate();
            let first = parts.next();
            for (c, part) in parts {
                scope.spawn(move || measure(c * chunk, part));
            }
            if let Some((_, part)) = first {
                measure(0, part);
            }
        });
        if cancel.load(Ordering::Relaxed) {
            return Vec::new();
        }

        // Folders come before what is in them, so one pass carries their distances down.
        let mut above = own.clone();
        for i in 0..self.len() {
            let parent = self.parent[i];
            if parent == ROOT {
                continue;
            }
            for w in 0..count {
                above[i * count + w] = above[i * count + w].min(above[parent as usize * count + w]);
            }
        }

        let mut top = Top::new(limit);
        for i in 0..self.len() {
            if i % CANCEL_EVERY == 0 && cancel.load(Ordering::Relaxed) {
                return Vec::new();
            }
            let extra = extras.get(i);
            let (mut sum, mut mine) = (0u32, 0u32);
            let matched = words.iter().enumerate().all(|(w, word)| {
                let name = own[i * count + w];
                let told = extra.map_or(NONE, |e| word.distance(&e.loose, !0));
                mine += u32::from(name.min(told) != NONE);
                let best = above[i * count + w].min(told);
                sum += u32::from(best);
                best != NONE
            });
            if !matched || mine == 0 || taken.binary_search(&(i as u32)).is_ok() || !allow(i) {
                continue;
            }
            let missing = (count as u32 - mine) as u8;
            let rank = (sum.min(255) as u8, missing, loose.name(i).len() as u32, i as u32);
            if top.accepts(rank) {
                // What the exact search finds is left to it.
                let (found, all) = self.found(words, i);
                if found == 0 || all != (1u32 << count) - 1 {
                    top.offer(rank);
                }
            }
        }
        top.heap.into_sorted_vec().into_iter().map(|r| r.3).collect()
    }
}

/// The loose form of `name`, with the UTF-16 span of the name behind each character, so that
/// Java can mark it.
fn spans(name: &str) -> (Vec<u32>, Vec<(u32, u32)>) {
    let (mut chars, mut spans) = (Vec::new(), Vec::<(u32, u32)>::new());
    let mut at = 0u32;
    for c in name.chars() {
        let end = at + c.len_utf16() as u32;
        for lower in c.to_lowercase() {
            match plain(lower) {
                // An accent written on its own belongs to the letter before it.
                None => {
                    if let Some(last) = spans.last_mut().filter(|s| s.1 == at) {
                        last.1 = end;
                    }
                }
                Some(c) if !is_separator(c) => {
                    chars.push(u32::from(c));
                    spans.push((at, end));
                }
                Some(_) => {}
            }
        }
        at = end;
    }
    (chars, spans)
}

/// Where `word` is in `text`, as (from, to), with the fewest typos it may have. Among equals,
/// the one at the start of a word of `name`, then the one ending in the word's last letter, then
/// the one nearest the word's own length.
fn place(word: &Word, text: &[u32], starts_word: impl Fn(usize) -> bool) -> Option<(usize, usize)> {
    let pattern: Vec<u32> = with_chars(&word.loose, |chars| chars.take(LONGEST).collect());
    let m = pattern.len();
    // Edit distance, column by column, each cell with where its match began.
    let column = |start: usize| -> Vec<(usize, usize)> { (0..=m).map(|j| (j, start)).collect() };
    let (mut two, mut one) = (column(0), column(0));
    let mut best: Option<(usize, bool, bool, usize, usize, usize)> = None;
    for i in 1..=text.len() {
        let mut next = column(i);
        next[0] = (0, i);
        for j in 1..=m {
            let same = usize::from(pattern[j - 1] != text[i - 1]);
            let mut cell = (one[j - 1].0 + same, one[j - 1].1);
            for other in [(one[j].0 + 1, one[j].1), (next[j - 1].0 + 1, next[j - 1].1)] {
                if other.0 < cell.0 {
                    cell = other;
                }
            }
            if i > 1 && j > 1 && pattern[j - 1] == text[i - 2] && pattern[j - 2] == text[i - 1]
                && two[j - 2].0 + 1 < cell.0
            {
                cell = (two[j - 2].0 + 1, two[j - 2].1);
            }
            next[j] = cell;
        }
        let (cost, from) = next[m];
        if cost <= usize::from(word.allowed) && from < i {
            let ends_apart = text[i - 1] != pattern[m - 1];
            let found = (cost, !starts_word(from), ends_apart, (i - from).abs_diff(m), from, i);
            best = Some(best.map_or(found, |b| b.min(found)));
        }
        two = std::mem::replace(&mut one, next);
    }
    best.map(|b| (b.4, b.5))
}

/// The letters of `name` that the words of `query` matched, typos and all, as sorted
/// (from, to) pairs of UTF-16 positions that don't overlap.
pub fn ranges(name: &str, query: &[u8]) -> Vec<u32> {
    let (text, spans) = spans(name);
    let units: Vec<u16> = name.encode_utf16().collect();
    let starts_word = |i: usize| {
        let at = spans[i].0 as usize;
        at == 0 || units[at - 1] < 128 && !(units[at - 1] as u8).is_ascii_alphanumeric()
    };
    let mut found: Vec<(u32, u32)> = words(query)
        .iter()
        .filter_map(|word| place(word, &text, starts_word))
        .map(|(from, to)| (spans[from].0, spans[to - 1].1))
        .collect();
    found.sort_unstable();
    let mut out: Vec<u32> = Vec::with_capacity(found.len() * 2);
    for (from, to) in found {
        match out.last_mut() {
            Some(last) if from <= *last => *last = (*last).max(to),
            _ => out.extend([from, to]),
        }
    }
    out
}

/// Which line of `told`, extra words one kind to a line, explains a match that `name` alone
/// doesn't: the first with a word of `query` that the name lacks, as typed before as similar.
pub fn explains(name: &str, told: &str, query: &[u8]) -> Option<usize> {
    let loose = |text: &str| {
        let (mut folded, mut out) = (Vec::new(), Vec::new());
        fold_into(text.as_bytes(), &mut folded);
        loosen(&folded, &mut out);
        out
    };
    let name = loose(name);
    let lines: Vec<Vec<u8>> = told.split('\n').map(loose).collect();
    let have = kinds(&name);
    let missing: Vec<Word> =
        words(query).into_iter().filter(|w| w.distance(&name, have) == NONE).collect();
    let exact = missing
        .iter()
        .find_map(|word| lines.iter().position(|line| word.finder.find(line).is_some()));
    exact.or_else(|| {
        missing
            .iter()
            .find_map(|word| lines.iter().position(|line| word.distance(line, !0) != NONE))
    })
}

/// The extras of the index last asked about, so that each is only worked out once.
#[derive(Default)]
pub struct ExtraSource {
    paths: Vec<u8>,
    words: Vec<u8>,
    made: Mutex<Option<(std::sync::Weak<Index>, std::sync::Arc<Extras>)>>,
}

impl ExtraSource {
    pub fn new(paths: Vec<u8>, words: Vec<u8>) -> ExtraSource {
        ExtraSource { paths, words, made: Mutex::new(None) }
    }

    pub fn of(&self, index: &std::sync::Arc<Index>) -> std::sync::Arc<Extras> {
        let weak = std::sync::Arc::downgrade(index);
        if let Some((for_index, extras)) = &*lock(&self.made) {
            if for_index.ptr_eq(&weak) {
                return extras.clone();
            }
        }
        let extras = std::sync::Arc::new(index.extras(&self.paths, &self.words));
        *lock(&self.made) = Some((weak, extras.clone()));
        extras
    }
}

#[cfg(test)]
mod tests;
