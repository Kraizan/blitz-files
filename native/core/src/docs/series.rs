//! What could be a collection, worked out in one pass over the words: series of documents that
//! are all like each other, and documents like several of those in a collection. Far stricter than
//! "More like this": a wrong suggestion is worse than none.

use super::alike::{copy_key, likeness, rarity, telling, title_key, FIRST_PAGES};
use super::names::{original, split};
use super::{each_word, words, Doc, View, READ};
use std::collections::{HashMap, HashSet};

/// Every two of a series are at least this alike.
const SERIES: f32 = 0.5;
/// A document like a collection's is at least this alike to [`ADD_MATCHES`] of them.
const ADD: f32 = 0.35;
const ADD_MATCHES: usize = 2;
/// The fewest documents of a suggestion, copies counted once.
const FEWEST: usize = 3;
/// The most that are named in one.
const MOST: usize = 100;
/// A document with fewer telling words says too little: a stamp on a scan would be all of it.
const LEAST_WORDS: u32 = 30;
/// Words in more documents than this make no pair alike: they cost much and say little.
const MOST_SHARED: usize = 64;
/// Two of one size that are this alike are one document.
const SAME: f32 = 0.99;
/// The fewest letters of a name's word, for a series to be called by it.
const NAME_WORD: usize = 3;

pub struct Proposal<'a> {
    /// The collection, by its position, whose files these are like; none for a series.
    pub into: Option<usize>,
    /// What a series could be called; empty where nothing can be relied on.
    pub name: String,
    /// Newest first.
    pub docs: Vec<&'a Doc>,
}

/// `collections` holds the paths of each collection's files.
pub fn proposals<'a>(view: &'a View, collections: &[Vec<Vec<u8>>]) -> Vec<Proposal<'a>> {
    // One item for each set of copies.
    let mut items: Vec<&Doc> = Vec::new();
    let mut seen: HashMap<(String, u64), usize> = HashMap::new();
    let mut item_of = vec![u32::MAX; view.next_id as usize];
    let mut at_path: HashMap<&[u8], usize> = HashMap::new();
    for doc in view.docs.iter().filter(|d| !d.hidden && d.status == READ) {
        let at = *seen.entry(copy_key(doc)).or_insert_with(|| {
            items.push(doc);
            items.len() - 1
        });
        if items[at].id == doc.id {
            item_of[doc.id as usize] = at as u32;
        }
        at_path.insert(doc.path.as_slice(), at);
    }
    let count = items.len();
    if count < FEWEST {
        return Vec::new();
    }

    // Each item's words that others have, and each such word's items.
    let mut weight = vec![0f32; count];
    let mut length = vec![0u32; count];
    let mut of_item: Vec<Vec<u32>> = vec![Vec::new(); count];
    let mut shared: Vec<(f32, Vec<u32>)> = Vec::new();
    let mut with: Vec<usize> = Vec::new();
    each_word(&view.segments, |word, documents| {
        if !telling(word) {
            return true;
        }
        with.clear();
        with.extend(documents.iter()
            .filter(|&&(_, page)| page < FIRST_PAGES)
            .filter_map(|&(id, _)| item_of.get(id as usize).map(|&at| at as usize))
            .filter(|&at| at < count));
        let worth = rarity(count, with.len());
        for &at in &with {
            weight[at] += worth;
            length[at] += 1;
        }
        if with.len() >= 2 && with.len() <= MOST_SHARED {
            for &at in &with {
                of_item[at].push(shared.len() as u32);
            }
            shared.push((worth, with.iter().map(|&at| at as u32).collect()));
        }
        true
    });

    // Pairs that are alike enough for anything.
    let mut near: Vec<HashMap<usize, f32>> = vec![HashMap::new(); count];
    let mut same = vec![false; count];
    let mut sum = vec![0f32; count];
    let mut touched: Vec<usize> = Vec::new();
    for a in 0..count {
        if length[a] < LEAST_WORDS {
            continue;
        }
        for &word in &of_item[a] {
            let (worth, ref others) = shared[word as usize];
            for &b in others {
                let b = b as usize;
                if b <= a || length[b] < LEAST_WORDS {
                    continue;
                }
                if sum[b] == 0.0 {
                    touched.push(b);
                }
                sum[b] += worth;
            }
        }
        for &b in &touched {
            let alike = likeness(sum[b], weight[a], weight[b]);
            sum[b] = 0.0;
            if alike >= SAME && items[a].size == items[b].size {
                same[b] = true;
            } else if alike >= ADD {
                near[a].insert(b, alike);
                near[b].insert(a, alike);
            }
        }
        touched.clear();
    }

    let mut members: Vec<HashSet<usize>> = vec![HashSet::new(); collections.len()];
    let mut kept = vec![false; count];
    for (c, paths) in collections.iter().enumerate() {
        for path in paths {
            if let Some(&at) = at_path.get(path.as_slice()) {
                members[c].insert(at);
                kept[at] = true;
            }
        }
    }

    let newest = |found: &mut Vec<usize>| {
        found.sort_by_key(|&at| (std::cmp::Reverse(items[at].mtime), items[at].id));
        found.truncate(MOST);
    };
    let mut out = Vec::new();
    for (c, own) in members.iter().enumerate() {
        if own.len() < ADD_MATCHES {
            continue;
        }
        let mut found: Vec<usize> = (0..count)
            .filter(|&at| !own.contains(&at) && !same[at])
            .filter(|&at| near[at].keys().filter(|b| own.contains(b)).count() >= ADD_MATCHES)
            .collect();
        if found.len() < FEWEST {
            continue;
        }
        newest(&mut found);
        out.push(Proposal {
            into: Some(c),
            name: String::new(),
            docs: found.iter().map(|&at| items[at]).collect(),
        });
    }

    // A series: a seed and those like it that are all like each other. Files that are in a
    // collection are organised already.
    let strong = |a: usize, b: usize| near[a].get(&b).is_some_and(|&l| l >= SERIES);
    let free = |at: usize| !kept[at] && !same[at];
    let mut seeds: Vec<(usize, usize)> = (0..count)
        .filter(|&at| free(at))
        .map(|at| (near[at].iter().filter(|(&b, &l)| l >= SERIES && free(b)).count(), at))
        .filter(|&(degree, _)| degree + 1 >= FEWEST)
        .collect();
    seeds.sort_by_key(|&(degree, at)| (std::cmp::Reverse(degree), items[at].id));
    let mut used = vec![false; count];
    for (_, seed) in seeds {
        if used[seed] {
            continue;
        }
        let mut others: Vec<(usize, f32)> = near[seed].iter()
            .map(|(&b, &l)| (b, l))
            .filter(|&(b, l)| l >= SERIES && free(b) && !used[b])
            .collect();
        others.sort_by(|a, b| b.1.total_cmp(&a.1).then(a.0.cmp(&b.0)));
        let mut group = vec![seed];
        for (at, _) in others {
            if group.len() < MOST && group.iter().all(|&of| strong(of, at)) {
                group.push(at);
            }
        }
        if group.len() < FEWEST {
            continue;
        }
        for &at in &group {
            used[at] = true;
        }
        newest(&mut group);
        let docs: Vec<&Doc> = group.iter().map(|&at| items[at]).collect();
        out.push(Proposal { into: None, name: name_of(view, &docs), docs });
    }
    out
}

/// The title they all have, or else the words their names all start with. Nothing where a name
/// says nothing: no name is better than a made-up one.
fn name_of(view: &View, docs: &[&Doc]) -> String {
    let title = title_key(&docs[0].title);
    if title.is_some() && docs.iter().all(|d| title_key(&d.title) == title) {
        return docs[0].title.clone();
    }
    let mut common: Option<Vec<String>> = None;
    for doc in docs {
        if view.title(&doc.path).1 {
            return String::new();
        }
        let name = String::from_utf8_lossy(doc.name());
        let stem = split(&name).0;
        // Without the marks of a copy, in the case it is written.
        let bare = original(stem).chars().count();
        let found: Vec<String> = stem.chars().take(bare).collect::<String>()
            .split(|c| !words::in_word(c))
            .filter(|w| !w.is_empty())
            .map(str::to_string)
            .collect();
        common = Some(match common {
            None => found,
            Some(before) => before.into_iter().zip(found)
                .take_while(|(a, b)| a.to_lowercase() == b.to_lowercase())
                .map(|(a, _)| a)
                .collect(),
        });
    }
    let mut common = common.unwrap_or_default();
    // Up to the first number, and nothing short at the end, such as "of".
    let numbered = common.iter()
        .position(|w| w.chars().any(char::is_numeric))
        .unwrap_or(common.len());
    common.truncate(numbered);
    while common.last().is_some_and(|w| w.chars().count() < NAME_WORD) {
        common.pop();
    }
    common.join(" ")
}
