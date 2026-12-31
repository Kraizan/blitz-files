//! Groups found among the documents, with no list of words: a word that several names share is
//! only a suggestion, which the files themselves have to bear out. Likeness is the share of two
//! documents' words that they have in common, each word weighed by how rare it is.
//!
//! A change to these rules needs `RULES_VERSION` in `groups/Groups.kt` raised.

use super::{words, Doc, View};
use std::collections::{HashMap, HashSet};

/// The fewest different documents that make a group.
const FEWEST: usize = 3;
/// Without text to check a name against, a series needs more.
const FEWEST_UNREAD: usize = 4;
/// Words past these pages say little about what kind of document it is.
const GROUP_PAGES: u8 = 3;

/// Alike enough on average that the files are of one kind: at least this, and this many times
/// what any two documents have in common.
const STRONG: f32 = 0.22;
const STRONG_OVER_USUAL: f32 = 3.0;
/// Two documents this alike are partners.
const CLOSE: f32 = 0.2;
/// The least two documents have in common to be remembered as neighbours at all.
const NEAR: f32 = 0.12;
/// Most members have a partner, and they are not quite unalike on the whole.
const PARTNERED: f32 = 0.75;
const MODERATE: f32 = 0.09;
/// The word stands inside nearly all members and mostly inside them, though they are unalike, as
/// tickets of different companies are.
const INSIDE: f32 = 0.8;
const MOSTLY_THERE: f32 = 0.7;
const LOOSE: f32 = 0.07;
const LOOSE_OVER_USUAL: f32 = 1.6;
/// A word inside more than this share of all documents says nothing about a few.
const EVERYWHERE: f32 = 0.3;
/// A word in more names than this share is no group.
const MOST_NAMES: f32 = 0.45;
/// Alike enough to join a group whose name a file lacks.
const JOIN: f32 = 0.25;
/// Alike enough to start a group with no word from any name, and on average within it.
const CLUSTER: f32 = 0.3;
/// A content group's word is in this share of its members, and this share of the documents with
/// it are members.
const LABEL_SHARE: f32 = 0.8;
const LABEL_OWN: f32 = 0.6;
const LABEL_LETTERS: usize = 4;
/// Members looked at to measure a group, which keeps large ones cheap.
const SAMPLE: usize = 16;
/// The rarest words of a document that are used to find its likely neighbours.
const PROBES: usize = 24;
const CANDIDATES: usize = 20;
/// Groups with this much in common are one.
const SAME: f32 = 0.75;
/// How much tighter a group inside another has to be to stand by itself.
const TIGHTER: f32 = 0.12;
/// Names with this many digits for each letter were made by an app.
const DIGIT_HEAVY: f32 = 1.75;

#[derive(Debug, Clone)]
pub struct Group {
    /// Stays the same from one run to the next while its word does.
    pub key: String,
    pub name: String,
    pub strength: f32,
    /// Ids of documents, copies included.
    pub members: Vec<u32>,
}

/// A document that counts: copies of it are one.
struct Item<'a> {
    doc: &'a Doc,
    copies: Vec<u32>,
    /// Stems of the words of the name.
    stems: Vec<u32>,
    /// The name with every number as `#`.
    shape: String,
    /// Words inside, ascending, and the sum of their weights.
    terms: Vec<u32>,
    weight: f32,
}

struct Corpus<'a> {
    items: Vec<Item<'a>>,
    /// Content words in order, their weights and the items with each.
    vocabulary: Vec<&'a [u8]>,
    rarity: Vec<f32>,
    having: Vec<Vec<u32>>,
    /// Stems of name words, and how each is best written.
    stems: Vec<String>,
    written: Vec<String>,
    /// Each item's likest others, likest first.
    near: Vec<Vec<(u32, f32)>>,
    texts: usize,
    /// What two documents usually have in common.
    usual: f32,
}

/// The name without the marks of a copy, in lowercase.
fn original(stem: &str) -> String {
    let mut name = stem.to_lowercase();
    loop {
        let before = name.len();
        name.truncate(name.trim_end().len());
        if name.ends_with(')') {
            if let Some(open) = name.rfind('(') {
                if name[open + 1..name.len() - 1].bytes().all(|b| b.is_ascii_digit()) {
                    name.truncate(open);
                }
            }
        }
        for mark in [" - copy", " copy", "_copy", "-copy"] {
            if name.ends_with(mark) {
                name.truncate(name.len() - mark.len());
            }
        }
        if name.len() == before {
            return name;
        }
    }
}

/// The words of a name: split also where letters meet digits and where a capital follows a
/// small letter. Only words of letters are kept.
fn name_words(stem: &str, mut found: impl FnMut(&str, &str)) {
    let mut folded = String::new();
    for run in stem.split(|c| !words::in_word(c)) {
        let mut from = 0;
        let mut last: Option<char> = None;
        let mut cut = Vec::new();
        for (at, c) in run.char_indices() {
            if let Some(l) = last {
                if l.is_numeric() != c.is_numeric() || (l.is_lowercase() && c.is_uppercase()) {
                    cut.push((from, at));
                    from = at;
                }
            }
            last = Some(c);
        }
        cut.push((from, run.len()));
        for (from, to) in cut {
            let word = &run[from..to];
            if word.chars().any(char::is_numeric) {
                continue;
            }
            words::fold(word, &mut folded);
            let least = if folded.is_ascii() { 3 } else { 2 };
            if folded.chars().count() >= least {
                found(&folded, word);
            }
        }
    }
}

fn shape(name: &str) -> String {
    let mut out = String::with_capacity(name.len());
    for c in name.chars() {
        if !c.is_numeric() {
            out.push(c);
        } else if !out.ends_with('#') {
            out.push('#');
        }
    }
    out
}

fn app_made(name: &str) -> bool {
    let digits = name.chars().filter(|c| c.is_numeric()).count();
    let letters = name.chars().filter(|c| c.is_alphabetic()).count();
    digits as f32 >= letters as f32 * DIGIT_HEAVY
}

impl<'a> Corpus<'a> {
    fn read(view: &'a View, use_text: bool) -> Corpus<'a> {
        let mut items: Vec<Item> = Vec::new();
        let mut item_of = vec![u32::MAX; view.next_id as usize];
        let mut seen: HashMap<(String, u64), usize> = HashMap::new();
        let mut tokens: Vec<Vec<String>> = Vec::new();
        // How each word was written, and how often.
        let mut forms: HashMap<String, HashMap<String, u32>> = HashMap::new();
        for doc in view.docs.iter().filter(|d| !d.hidden) {
            let name = String::from_utf8_lossy(doc.name());
            let (stem, ending) = name.rsplit_once('.').unwrap_or((&name, ""));
            let plain = original(stem);
            let key = (format!("{plain}.{}", ending.to_lowercase()), doc.size);
            if let Some(&at) = seen.get(&key) {
                items[at].copies.push(doc.id);
                // The index has each copy's words: the first stands for all.
                continue;
            }
            seen.insert(key, items.len());
            item_of[doc.id as usize] = items.len() as u32;
            let mut found = Vec::new();
            if !app_made(&plain) {
                // The written form, from the name as it is.
                name_words(stem, |word, written| {
                    if !found.iter().any(|f| f == word) {
                        found.push(word.to_string());
                        *forms.entry(word.to_string()).or_default()
                            .entry(written.to_string()).or_default() += 1;
                    }
                });
            }
            tokens.push(found);
            items.push(Item {
                doc, copies: Vec::new(), stems: Vec::new(), shape: shape(&plain),
                terms: Vec::new(), weight: 0.0,
            });
        }

        // One stem for a word and what only adds a letter or two to it, such as a plural.
        let mut all: Vec<&String> = forms.keys().collect();
        all.sort_by_key(|w| (w.len(), w.as_str()));
        let mut stem_of: HashMap<&str, u32> = HashMap::new();
        let mut stems: Vec<String> = Vec::new();
        for word in all {
            let ends: Vec<usize> = word.char_indices().map(|(at, _)| at).collect();
            let shorter = (1..=2).find_map(|less| {
                let letters = ends.len().checked_sub(less)?;
                (letters >= 4).then(|| stem_of.get(&word[..ends[letters]]).copied())?
            });
            let stem = shorter.unwrap_or_else(|| {
                stems.push(word.clone());
                stems.len() as u32 - 1
            });
            stem_of.insert(word, stem);
        }
        let mut written: Vec<(u32, &str)> = vec![(0, ""); stems.len()];
        for (word, ways) in &forms {
            let stem = stem_of[word.as_str()] as usize;
            // The stem's own spelling first, then the commonest.
            for (way, &count) in ways {
                let rank = count + if *word == stems[stem] { 1 << 20 } else { 0 };
                if rank > written[stem].0 || (rank == written[stem].0 && way.as_str() < written[stem].1) {
                    written[stem] = (rank, way.as_str());
                }
            }
        }
        let written: Vec<String> = written.into_iter().map(|(_, way)| way.to_string()).collect();
        for (item, found) in items.iter_mut().zip(&tokens) {
            item.stems = found.iter().map(|w| stem_of[w.as_str()]).collect();
            item.stems.sort_unstable();
            item.stems.dedup();
        }

        // The words inside, from every segment.
        let mut ids: HashMap<&[u8], u32> = HashMap::new();
        let mut unsorted: Vec<&[u8]> = Vec::new();
        for segment in view.segments.iter().filter(|_| use_text) {
            for i in 0..segment.len() {
                let word = segment.word(i);
                // Numbers, and words with them, are what differs between files of one kind.
                if word.iter().any(u8::is_ascii_digit) {
                    continue;
                }
                let mut term = None;
                for (doc, page) in segment.postings(i) {
                    let item = item_of.get(doc as usize).copied().unwrap_or(u32::MAX);
                    if page >= GROUP_PAGES || item == u32::MAX {
                        continue;
                    }
                    let id = *term.get_or_insert_with(|| {
                        *ids.entry(word).or_insert_with(|| {
                            unsorted.push(word);
                            unsorted.len() as u32 - 1
                        })
                    });
                    items[item as usize].terms.push(id);
                }
            }
        }
        // Renumbered in order, so that words that start alike are together.
        let mut order: Vec<u32> = (0..unsorted.len() as u32).collect();
        order.sort_unstable_by_key(|&id| unsorted[id as usize]);
        let mut new = vec![0; unsorted.len()];
        for (to, &from) in order.iter().enumerate() {
            new[from as usize] = to as u32;
        }
        let vocabulary: Vec<&[u8]> = order.iter().map(|&id| unsorted[id as usize]).collect();
        let mut having: Vec<Vec<u32>> = vec![Vec::new(); vocabulary.len()];
        let mut texts = 0;
        for (at, item) in items.iter_mut().enumerate() {
            item.terms.iter_mut().for_each(|t| *t = new[*t as usize]);
            item.terms.sort_unstable();
            item.terms.dedup();
            texts += usize::from(!item.terms.is_empty());
            for &term in &item.terms {
                having[term as usize].push(at as u32);
            }
        }
        let rarity: Vec<f32> =
            having.iter().map(|h| (texts as f32 / h.len().max(1) as f32).ln()).collect();
        for item in &mut items {
            item.weight = item.terms.iter().map(|&t| rarity[t as usize]).sum();
        }
        let mut corpus = Corpus {
            items, vocabulary, rarity, having, stems, written, near: Vec::new(), texts,
            usual: 0.0,
        };
        corpus.usual = corpus.usual();
        corpus.near = corpus.neighbours();
        corpus
    }

    fn likeness(&self, a: usize, b: usize) -> f32 {
        let (a, b) = (&self.items[a], &self.items[b]);
        let (mut i, mut j, mut shared) = (0, 0, 0.0);
        while i < a.terms.len() && j < b.terms.len() {
            let (x, y) = (a.terms[i], b.terms[j]);
            if x == y {
                shared += self.rarity[x as usize];
            }
            i += usize::from(x <= y);
            j += usize::from(y <= x);
        }
        let all = a.weight + b.weight - shared;
        if all > 0.0 { shared / all } else { 0.0 }
    }

    /// The mean likeness of pairs picked evenly from all.
    fn usual(&self) -> f32 {
        let read: Vec<usize> =
            (0..self.items.len()).filter(|&i| !self.items[i].terms.is_empty()).collect();
        let n = read.len();
        if n < 2 {
            return 0.0;
        }
        let (mut sum, mut pairs) = (0.0, 0);
        for k in 0..1000 {
            let (a, b) = (k * 7 % n, (k * 7919 + 1 + k / n) % n);
            if a != b {
                sum += self.likeness(read[a], read[b]);
                pairs += 1;
            }
        }
        sum / pairs.max(1) as f32
    }

    /// Each item's likest others, found through their rare words rather than by comparing all.
    fn neighbours(&self) -> Vec<Vec<(u32, f32)>> {
        let count = self.items.len();
        // A word in more documents than this doesn't point to any of them.
        let common = (self.texts / 20).max(60);
        let part = |from: usize, to: usize| {
            let mut shared = vec![0u16; count];
            let mut touched: Vec<u32> = Vec::new();
            let mut probes: Vec<u32> = Vec::new();
            (from..to).map(|a| {
                probes.clear();
                probes.extend(self.items[a].terms.iter().copied().filter(|&t| {
                    let with = self.having[t as usize].len();
                    with >= 2 && with <= common
                }));
                probes.sort_by(|&x, &y| {
                    self.rarity[y as usize].total_cmp(&self.rarity[x as usize]).then(x.cmp(&y))
                });
                // Spread over the words from rare to common: the rarest are often one file's
                // own, such as a place or a number.
                let step = (probes.len() / PROBES).max(1);
                for &term in probes.iter().step_by(step).take(PROBES) {
                    for &b in &self.having[term as usize] {
                        if b as usize != a {
                            if shared[b as usize] == 0 {
                                touched.push(b);
                            }
                            shared[b as usize] += 1;
                        }
                    }
                }
                touched.sort_unstable_by_key(|&b| (std::cmp::Reverse(shared[b as usize]), b));
                let mut near: Vec<(u32, f32)> = touched.iter().take(CANDIDATES)
                    .map(|&b| (b, self.likeness(a, b as usize)))
                    .filter(|&(_, l)| l >= NEAR)
                    .collect();
                near.sort_by(|x, y| y.1.total_cmp(&x.1).then(x.0.cmp(&y.0)));
                touched.drain(..).for_each(|b| shared[b as usize] = 0);
                near
            }).collect::<Vec<_>>()
        };
        let threads = if count < 500 {
            1
        } else {
            std::thread::available_parallelism().map_or(1, |n| n.get()).min(4)
        };
        let step = count.div_ceil(threads).max(1);
        std::thread::scope(|scope| {
            let part = &part;
            let running: Vec<_> = (0..count).step_by(step)
                .map(|from| scope.spawn(move || part(from, (from + step).min(count))))
                .collect();
            running.into_iter().flat_map(|t| t.join().unwrap_or_default()).collect()
        })
    }

    /// The mean likeness within `read`, of a sample if it is large.
    fn cohesion(&self, read: &[u32]) -> f32 {
        let step = (read.len() / SAMPLE).max(1);
        let some: Vec<u32> = read.iter().copied().step_by(step).take(SAMPLE).collect();
        let (mut sum, mut pairs) = (0.0, 0);
        for (i, &a) in some.iter().enumerate() {
            for &b in &some[i + 1..] {
                sum += self.likeness(a as usize, b as usize);
                pairs += 1;
            }
        }
        if pairs == 0 { 0.0 } else { sum / pairs as f32 }
    }

    /// The content words that are `stem` or add a letter or two to it.
    fn inside(&self, stem: &str) -> HashSet<u32> {
        let from = self.vocabulary.partition_point(|w| *w < stem.as_bytes());
        let mut with = HashSet::new();
        for (term, word) in self.vocabulary.iter().enumerate().skip(from) {
            if !word.starts_with(stem.as_bytes()) {
                break;
            }
            if word.len() <= stem.len() + 2 * stem.chars().next_back().map_or(1, char::len_utf8) {
                with.extend(&self.having[term]);
            }
        }
        with
    }
}

/// A group being considered.
struct Candidate {
    /// The stem of its word, or `None` for one found by what is inside.
    stem: Option<u32>,
    key: String,
    name: String,
    /// Ascending items.
    members: Vec<u32>,
    cohesion: f32,
    tier: u8,
}

const TIER_STRONG: u8 = 3;
const TIER_INSIDE: u8 = 2;
const TIER_PARTNERS: u8 = 1;
const TIER_SERIES: u8 = 0;

fn capitalised(word: &str) -> String {
    let mut chars = word.chars();
    match chars.next() {
        Some(first) if word.chars().skip(1).all(|c| !c.is_uppercase()) => {
            first.to_uppercase().chain(chars).collect()
        }
        _ => word.to_string(),
    }
}

fn shared(a: &[u32], b: &[u32]) -> usize {
    let (mut i, mut j, mut n) = (0, 0, 0);
    while i < a.len() && j < b.len() {
        let (x, y) = (a[i], b[j]);
        n += usize::from(x == y);
        i += usize::from(x <= y);
        j += usize::from(y <= x);
    }
    n
}

/// What the name words suggest, each checked against the files.
fn suggested(corpus: &Corpus) -> Vec<Candidate> {
    let mut members: Vec<Vec<u32>> = vec![Vec::new(); corpus.stems.len()];
    for (at, item) in corpus.items.iter().enumerate() {
        for &stem in &item.stems {
            members[stem as usize].push(at as u32);
        }
    }
    let most = (corpus.items.len() as f32 * MOST_NAMES).max(8.0) as usize;
    let mut out = Vec::new();
    let mut member = vec![false; corpus.items.len()];
    for (stem, members) in members.into_iter().enumerate() {
        if members.len() < FEWEST || members.len() > most {
            continue;
        }
        let read: Vec<u32> = members.iter().copied()
            .filter(|&m| !corpus.items[m as usize].terms.is_empty()).collect();
        let mut candidate = Candidate {
            stem: Some(stem as u32),
            key: format!("w:{}", corpus.stems[stem]),
            name: capitalised(&corpus.written[stem]),
            members,
            cohesion: 0.0,
            tier: TIER_SERIES,
        };
        if read.len() < 2 {
            if let Some(series) = series(corpus, &candidate.members) {
                candidate.members = series;
                out.push(candidate);
            }
            continue;
        }
        read.iter().for_each(|&m| member[m as usize] = true);
        let partners = read.iter()
            .filter(|&&m| {
                corpus.near[m as usize].iter().any(|&(b, l)| l >= CLOSE && member[b as usize])
            })
            .count() as f32 / read.len() as f32;
        read.iter().for_each(|&m| member[m as usize] = false);
        let with = corpus.inside(&corpus.stems[stem]);
        let holding = read.iter().filter(|m| with.contains(m)).count();
        let inside = holding as f32 / read.len() as f32;
        let own = holding as f32 / with.len().max(1) as f32;
        let spread = with.len() as f32 / corpus.texts.max(1) as f32;
        let telling = read.len() >= FEWEST && inside >= INSIDE && own >= MOSTLY_THERE
            && spread <= EVERYWHERE;
        if partners < 0.5 && !telling {
            continue;
        }
        candidate.cohesion = corpus.cohesion(&read);
        let cohesion = candidate.cohesion;
        candidate.tier = if cohesion >= STRONG.max(corpus.usual * STRONG_OVER_USUAL) {
            TIER_STRONG
        } else if telling && cohesion >= LOOSE.max(corpus.usual * LOOSE_OVER_USUAL) {
            TIER_INSIDE
        } else if read.len() > FEWEST && partners >= PARTNERED && cohesion >= MODERATE {
            TIER_PARTNERS
        } else {
            continue;
        };
        out.push(candidate);
    }
    out
}

/// With no text to check, only names of one shape that differ in their numbers are a group: a
/// series, as scanners and banks make. The members of the largest, if it is large enough.
fn series(corpus: &Corpus, members: &[u32]) -> Option<Vec<u32>> {
    let mut shapes: HashMap<&str, Vec<u32>> = HashMap::new();
    for &m in members {
        let item = &corpus.items[m as usize];
        if item.shape.contains('#') {
            shapes.entry(&item.shape).or_default().push(m);
        }
    }
    shapes.into_values()
        .filter(|s| s.len() >= FEWEST_UNREAD)
        .max_by_key(|s| (s.len(), std::cmp::Reverse(s[0])))
}

/// The best first, leaving out what says nothing new.
fn chosen(mut candidates: Vec<Candidate>, items: usize) -> Vec<Candidate> {
    candidates.sort_by(|a, b| {
        b.tier.cmp(&a.tier).then(b.cohesion.total_cmp(&a.cohesion))
            .then(b.members.len().cmp(&a.members.len())).then(a.key.cmp(&b.key))
    });
    let mut covered = vec![false; items];
    let mut out: Vec<Candidate> = Vec::new();
    for c in candidates {
        let n = c.members.len();
        let again = out.iter().any(|g| {
            shared(&c.members, &g.members) as f32 >= SAME * n.max(g.members.len()) as f32
        });
        if again {
            continue;
        }
        // Inside another and no tighter, as the files of one month are.
        let part = out.iter().any(|g| {
            shared(&c.members, &g.members) * 10 >= n * 9 && c.cohesion < g.cohesion + TIGHTER
        });
        let old = c.members.iter().filter(|&&m| covered[m as usize]).count();
        if part || (old * 2 >= n && c.tier < TIER_INSIDE) {
            continue;
        }
        c.members.iter().for_each(|&m| covered[m as usize] = true);
        out.push(c);
    }
    out
}

/// Takes out of each name group the files that have the word in their name and nothing else in
/// common with the rest.
fn prune(corpus: &Corpus, groups: &mut [Candidate]) {
    for group in groups.iter_mut().filter(|g| g.tier != TIER_SERIES) {
        let Some(stem) = group.stem else { continue };
        let with = corpus.inside(&corpus.stems[stem as usize]);
        let members = group.members.clone();
        group.members.retain(|&m| {
            let item = &corpus.items[m as usize];
            item.terms.is_empty() || with.contains(&m)
                || corpus.near[m as usize].iter().any(|(b, _)| members.binary_search(b).is_ok())
        });
    }
}

/// Files in no group join the one they are most like inside. A name stands for a group only while
/// most of its files have it: where as many without it are just as alike, it isn't what holds them
/// together, and the group goes, leaving the files to [`clusters`].
fn join(corpus: &Corpus, groups: &mut Vec<Candidate>) {
    let mut of: Vec<Vec<u16>> = vec![Vec::new(); corpus.items.len()];
    for (g, group) in groups.iter().enumerate() {
        group.members.iter().for_each(|&m| of[m as usize].push(g as u16));
    }
    let mut joining = Vec::new();
    for (at, near) in corpus.near.iter().enumerate() {
        if !of[at].is_empty() {
            continue;
        }
        // Each group's three likest members to this file.
        let mut likest: HashMap<u16, (f32, u32)> = HashMap::new();
        for &(b, likeness) in near {
            for &g in &of[b as usize] {
                let found = likest.entry(g).or_default();
                if found.1 < 3 {
                    found.0 += likeness;
                    found.1 += 1;
                }
            }
        }
        let best = likest.into_iter()
            .map(|(g, (sum, _))| (sum / groups[g as usize].members.len().min(3) as f32, g))
            .max_by(|a, b| a.0.total_cmp(&b.0).then(b.1.cmp(&a.1)));
        if let Some((_, g)) = best.filter(|&(l, _)| l >= JOIN) {
            joining.push((g, at as u32));
        }
    }
    let mut lacking = vec![0; groups.len()];
    joining.iter().for_each(|&(g, _)| lacking[g as usize] += 1);
    let named: Vec<usize> = groups.iter().map(|g| g.members.len()).collect();
    for (g, at) in joining {
        let members = &mut groups[g as usize].members;
        if let Err(place) = members.binary_search(&at) {
            members.insert(place, at);
        }
    }
    let mut most = lacking.iter().zip(&named).map(|(&lacking, &named)| lacking < named);
    groups.retain(|_| most.next().unwrap_or(true));
}

/// Groups among the files that no name brought together, named by a word they share.
fn clusters(corpus: &Corpus, groups: &mut Vec<Candidate>) {
    let mut taken = vec![false; corpus.items.len()];
    for group in groups.iter() {
        group.members.iter().for_each(|&m| taken[m as usize] = true);
    }
    let strong = |a: usize, taken: &[bool]| {
        corpus.near[a].iter()
            .filter(|&&(b, l)| l >= CLUSTER && !taken[b as usize])
            .map(|&(b, _)| b)
            .collect::<Vec<u32>>()
    };
    let mut seeds: Vec<(usize, usize)> = (0..corpus.items.len())
        .filter(|&a| !taken[a])
        .map(|a| (strong(a, &taken).len(), a))
        .filter(|&(n, _)| n + 1 >= FEWEST)
        .collect();
    seeds.sort_by_key(|&(n, a)| (std::cmp::Reverse(n), a));
    for (_, seed) in seeds {
        if taken[seed] {
            continue;
        }
        let mut members = strong(seed, &taken);
        members.push(seed as u32);
        // Their neighbours' neighbours too: a list of neighbours holds only so many.
        for at in 0..members.len() {
            for b in strong(members[at] as usize, &taken) {
                if !members.contains(&b)
                    && corpus.likeness(seed, b as usize) >= CLUSTER
                {
                    members.push(b);
                }
            }
        }
        members.sort_unstable();
        if members.len() < FEWEST {
            continue;
        }
        let cohesion = corpus.cohesion(&members);
        if cohesion < CLUSTER {
            continue;
        }
        let Some(word) = label(corpus, &members, groups) else { continue };
        members.iter().for_each(|&m| taken[m as usize] = true);
        groups.push(Candidate {
            stem: None, key: format!("t:{word}"), name: capitalised(&word), members, cohesion,
            tier: TIER_STRONG,
        });
    }
}

/// A word that nearly all of `members` have inside and few others do.
fn label(corpus: &Corpus, members: &[u32], groups: &[Candidate]) -> Option<String> {
    let mut count: HashMap<u32, u32> = HashMap::new();
    for &m in members {
        for &term in &corpus.items[m as usize].terms {
            *count.entry(term).or_default() += 1;
        }
    }
    count.into_iter()
        .filter_map(|(term, n)| {
            let share = n as f32 / members.len() as f32;
            let own = n as f32 / corpus.having[term as usize].len() as f32;
            let word = std::str::from_utf8(corpus.vocabulary[term as usize]).ok()?;
            let fits = share >= LABEL_SHARE && own >= LABEL_OWN
                && word.chars().count() >= LABEL_LETTERS
                && !groups.iter().any(|g| g.key.get(2..) == Some(word));
            // Longer words tell more than short ones of the same spread.
            fits.then(|| (share * own, word.chars().count().min(12), word))
        })
        .max_by(|a, b| a.0.total_cmp(&b.0).then(a.1.cmp(&b.1)).then(b.2.cmp(a.2)))
        .map(|(_, _, word)| word.to_string())
}

/// The groups among the documents of `view`, the surest first. Without `use_text`, as on a phone
/// that can't read PDFs, only the names count, and by stricter rules.
pub fn find(view: &View, use_text: bool) -> Vec<Group> {
    let corpus = Corpus::read(view, use_text);
    let mut groups = chosen(suggested(&corpus), corpus.items.len());
    prune(&corpus, &mut groups);
    join(&corpus, &mut groups);
    clusters(&corpus, &mut groups);
    groups.into_iter()
        .filter(|g| g.members.len() >= FEWEST)
        .map(|g| {
            let mut members = Vec::with_capacity(g.members.len());
            for &m in &g.members {
                let item = &corpus.items[m as usize];
                members.push(item.doc.id);
                members.extend(&item.copies);
            }
            Group { key: g.key, name: g.name, strength: g.cohesion, members }
        })
        .collect()
}
