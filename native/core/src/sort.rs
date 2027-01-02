//! Case folding, natural sort keys that compare with a plain byte comparison, and the orders a
//! listing can be put in.

use crate::packed::{self, EntryType, Reader};
use std::cmp::Ordering;

pub const BY_NAME: i32 = 0;
pub const BY_DATE: i32 = 1;
pub const BY_SIZE: i32 = 2;
pub const BY_TYPE: i32 = 3;

/// Folders before files; without it they mix, by the same rule.
pub const FOLDERS_FIRST: i32 = 1;
/// A folder's size in `stats` is what it holds, and sorting by size goes by it.
pub const FOLDER_SIZES: i32 = 2;
/// The entries aren't in name order, as a category's aren't.
pub const UNSORTED: i32 = 4;

/// Puts a packed listing, of names or of full paths, into another order. Entries that compare
/// equal keep name order, in both directions. Without [`FOLDER_SIZES`], folders have no size, and
/// sorting by it keeps them first; they never have a type. Both leave folders in name order.
///
/// `stats` holds (size, mtime) pairs in the listing's order, and comes back in the new order. Date
/// and size need one pair for each entry; the others also take an empty slice.
pub fn sort_listing(listing: &[u8], by: i32, descending: bool, flags: i32, stats: &mut [i64]) -> Vec<u8> {
    let Some(reader) = Reader::new(listing) else {
        return packed::error(libc::EINVAL);
    };
    let count = reader.count();
    let needs_stats = by == BY_DATE || by == BY_SIZE;
    if stats.len() != count * 2 && (needs_stats || !stats.is_empty()) {
        return packed::error(libc::EINVAL);
    }
    // Without their sizes, folders can't mix with files by size.
    let first = flags & FOLDERS_FIRST != 0 || (by == BY_SIZE && flags & FOLDER_SIZES == 0);
    let folder = |i: usize| reader.kind(i) == Some(EntryType::Directory as u8);
    let base = |i: usize| {
        let name = reader.name(i).unwrap_or_default();
        name.rsplit(|&b| b == b'/').next().unwrap_or(name)
    };
    let mut extensions = Vec::new();
    if by == BY_TYPE {
        extensions.extend((0..count).map(|i| {
            let mut folded = Vec::new();
            if !folder(i) {
                let name = base(i);
                if let Some(dot) = name.iter().rposition(|&b| b == b'.') {
                    fold_into(&name[dot + 1..], &mut folded);
                }
            }
            folded
        }));
    }
    // A listing in name order is folders, then files: mixed, or unsorted, they need their keys.
    let unsorted = flags & UNSORTED != 0;
    // One buffer for all the keys, and where each ends: an allocation for each would cost more
    // than making it.
    let keyed = !first || unsorted;
    let (mut keys, mut ends) = (Vec::new(), Vec::new());
    if keyed {
        let mut folded = Vec::new();
        ends.reserve(count + 1);
        ends.push(0);
        for i in 0..count {
            key_into(0, base(i), &mut folded, &mut keys);
            ends.push(keys.len());
        }
    }
    let key = |i: usize| &keys[ends[i]..ends[i + 1]];
    let name = |a: usize, b: usize| {
        let by_key = if keyed { key(a).cmp(key(b)) } else { Ordering::Equal };
        by_key.then(a.cmp(&b))
    };
    let mut order: Vec<usize> = (0..count).collect();
    order.sort_unstable_by(|&a, &b| {
        let grouped = if first { folder(b).cmp(&folder(a)) } else { Ordering::Equal };
        grouped.then_with(|| {
            let found = match by {
                BY_DATE => stats[a * 2 + 1].cmp(&stats[b * 2 + 1]),
                // Without their sizes, folders stay in name order.
                BY_SIZE if flags & FOLDER_SIZES != 0 || !folder(a) => stats[a * 2].cmp(&stats[b * 2]),
                BY_TYPE => extensions[a].cmp(&extensions[b]),
                BY_NAME => name(a, b),
                _ => Ordering::Equal,
            };
            let found = if descending { found.reverse() } else { found };
            found.then_with(|| name(a, b))
        })
    });
    if !stats.is_empty() {
        let old = stats.to_vec();
        for (to, &from) in order.iter().enumerate() {
            stats[to * 2..to * 2 + 2].copy_from_slice(&old[from * 2..from * 2 + 2]);
        }
    }
    packed::pack(order.iter().map(|&i| {
        (reader.name(i).unwrap_or_default(), reader.kind(i).unwrap_or(EntryType::Other as u8))
    }))
}

/// Appends the lowercase form of `name`. Invalid UTF-8 keeps its non-ASCII bytes unchanged.
pub fn fold_into(name: &[u8], out: &mut Vec<u8>) {
    if !name.is_ascii() {
        if let Ok(text) = std::str::from_utf8(name) {
            let mut utf8 = [0u8; 4];
            for c in text.chars().flat_map(char::to_lowercase) {
                out.extend_from_slice(c.encode_utf8(&mut utf8).as_bytes());
            }
            return;
        }
    }
    let start = out.len();
    out.extend_from_slice(name);
    out[start..].make_ascii_lowercase();
}

/// Appends a key whose byte order is: group, then natural order ignoring case. Each digit run
/// becomes '0', its length without leading zeros, then the digits, so 2 sorts before 10.
pub fn key_into(group: u8, name: &[u8], folded: &mut Vec<u8>, out: &mut Vec<u8>) {
    folded.clear();
    fold_into(name, folded);
    out.push(group);
    let mut i = 0;
    while i < folded.len() {
        if !folded[i].is_ascii_digit() {
            out.push(folded[i]);
            i += 1;
            continue;
        }
        let end = i + folded[i..].iter().take_while(|b| b.is_ascii_digit()).count();
        let zeros = folded[i..end].iter().take_while(|b| **b == b'0').count();
        let digits = &folded[i + zeros..end];
        out.push(b'0');
        let mut len = digits.len();
        while len >= 255 {
            out.push(255);
            len -= 255;
        }
        out.push(len as u8);
        out.extend_from_slice(digits);
        i = end;
    }
}
