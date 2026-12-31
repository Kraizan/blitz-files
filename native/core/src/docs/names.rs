//! What a file's name is worth, and the title and name of each document by its path. A name that
//! says nothing is told by its shape, or by how many documents share it; never by a list of words.

use super::{words, Doc, View};
use std::collections::{HashMap, HashSet};

/// This many different documents of one name make it a name that says nothing, such as "Scan".
const SHARED_BY: usize = 3;
/// An app's pattern, as in `DOC-20260101-WA0003`: the most letters before the date and after it,
/// and the fewest digits of the date and of the number at the end.
const APP_BEFORE: usize = 4;
const APP_DATE: usize = 6;
const APP_AFTER: usize = 3;
const APP_NUMBER: usize = 2;
/// A run of hex digits this long, with a digit in it, is an id and no word.
const HEX_RUN: usize = 8;
/// A run this long that goes between letters and digits this often is an id too.
const MIXED_RUN: usize = 8;
const MIXED_TURNS: usize = 3;
/// An id this long beside one word leaves the word saying only what kind of file it is, as in
/// `ticket_455c1f3c2a4d4f404bf7d4`. Longer than a date with its time.
const LONG_ID: usize = 16;
/// The fewest characters of a word; ideographs say as much with fewer.
const WORD: usize = 3;
const WORD_IDEOGRAPHS: usize = 2;

/// The name without the marks of a copy, in lowercase.
pub fn original(stem: &str) -> String {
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

/// The name before its ending, and the ending.
pub fn split(name: &str) -> (&str, &str) {
    name.rsplit_once('.').unwrap_or((name, ""))
}

/// Whether the shape of a name alone leaves no word in it: only numbers, ids and what apps make.
pub fn no_words(stem: &str) -> bool {
    word_count(stem) == 0
}

/// Whether a name has a run of hex digits or of letters and digits in turn that no one types.
fn long_id(stem: &str) -> bool {
    let id = |chunk: &str| {
        let digits = chunk.bytes().filter(u8::is_ascii_digit).count();
        let turns = chunk.as_bytes().windows(2)
            .filter(|two| two[0].is_ascii_digit() != two[1].is_ascii_digit()).count();
        chunk.len() >= LONG_ID && digits > 0
            && (chunk.bytes().all(|b| b.is_ascii_hexdigit()) || turns > MIXED_TURNS)
    };
    // A UUID is one id, written in five parts.
    let parts: Vec<&str> = stem.split(|c: char| !c.is_ascii_alphanumeric()).collect();
    let uuid = parts.windows(5).any(|five| {
        five.iter().map(|p| p.len()).eq([8, 4, 4, 4, 12])
            && five.iter().all(|p| p.bytes().all(|b| b.is_ascii_hexdigit()))
    });
    uuid || stem.split(|c| !words::in_word(c)).any(id)
}

/// The words of a name: what [`no_words`] leaves.
fn word_count(stem: &str) -> usize {
    // Runs of letters, or of digits.
    let mut runs: Vec<(bool, &str)> = Vec::new();
    for chunk in stem.split(|c| !words::in_word(c)) {
        let digits = chunk.bytes().filter(u8::is_ascii_digit).count();
        // Digits alone are a number, which counts in an app's pattern.
        let hex = chunk.len() >= HEX_RUN && digits > 0 && digits < chunk.len()
            && chunk.bytes().all(|b| b.is_ascii_hexdigit());
        if chunk.is_empty() || hex {
            continue;
        }
        let first = runs.len();
        let mut from = 0;
        for (at, c) in chunk.char_indices().skip(1) {
            if c.is_numeric() != chunk[from..].starts_with(char::is_numeric) {
                runs.push((chunk[from..].starts_with(char::is_numeric), &chunk[from..at]));
                from = at;
            }
        }
        runs.push((chunk[from..].starts_with(char::is_numeric), &chunk[from..]));
        if runs.len() - first > MIXED_TURNS && chunk.chars().count() >= MIXED_RUN {
            runs.truncate(first);
        }
    }
    let mut app = vec![false; runs.len()];
    for (i, four) in runs.windows(4).enumerate() {
        let [(a, before), (b, date), (c, after), (d, number)] = [four[0], four[1], four[2], four[3]];
        if !a && b && !c && d && before.len() <= APP_BEFORE && date.len() >= APP_DATE
            && after.len() <= APP_AFTER && number.len() >= APP_NUMBER {
            app[i] = true;
            app[i + 2] = true;
        }
    }
    runs.iter().zip(app).filter(|&(&(number, run), app)| {
        let ideographs = run.chars().all(|c| matches!(c, '\u{3040}'..='\u{9fff}' | '\u{ac00}'..='\u{d7af}'));
        !number && !app && run.chars().count() >= if ideographs { WORD_IDEOGRAPHS } else { WORD }
    }).count()
}

/// The name without copy marks and the numbers at its end, in lowercase.
fn bare(stem: &str) -> String {
    let mut name = original(stem);
    loop {
        let before = name.len();
        let end = name.trim_end_matches(|c: char| c.is_numeric() || " _-.#()".contains(c)).len();
        name.truncate(end);
        name = original(&name);
        if name.len() == before {
            return name;
        }
    }
}

/// What is looked up by path, made once for a [`View`].
pub(super) struct Named {
    /// The position in [`View::docs`] of each path's document.
    at: HashMap<Vec<u8>, u32>,
    /// Names that [`SHARED_BY`] documents or more have.
    shared: HashSet<String>,
}

impl Named {
    fn new(view: &View) -> Named {
        let mut at = HashMap::with_capacity(view.docs.len());
        // The sizes under each name: copies of one file are one document.
        let mut sizes: HashMap<String, Vec<u64>> = HashMap::new();
        // Those in the recycle bin are found by where they were, unless another is there now.
        for (i, doc) in view.docs.iter().enumerate().filter(|(_, d)| d.hidden) {
            at.insert(doc.path.clone(), i as u32);
        }
        for (i, doc) in view.docs.iter().enumerate().filter(|(_, d)| !d.hidden) {
            at.insert(doc.path.clone(), i as u32);
            let name = String::from_utf8_lossy(doc.name());
            let under = sizes.entry(bare(split(&name).0)).or_default();
            if under.len() < SHARED_BY && !under.contains(&doc.size) {
                under.push(doc.size);
            }
        }
        let shared = sizes.into_iter()
            .filter(|(name, under)| !name.is_empty() && under.len() >= SHARED_BY)
            .map(|(name, _)| name)
            .collect();
        Named { at, shared }
    }

    fn says_nothing(&self, name: &str) -> bool {
        let stem = split(name).0;
        let found = word_count(&original(stem));
        if found == 0 || found == 1 && long_id(stem) {
            return true;
        }
        let bare = bare(stem);
        // One word with only a number or the mark of a copy, such as "Print(1)".
        let numbered = bare != stem.to_lowercase() && bare.chars().all(words::in_word);
        numbered || self.shared.contains(&bare)
    }
}

impl View {
    /// What is known of the file at `path`, or of the one that was there and is now in the bin.
    pub fn document(&self, path: &[u8]) -> Option<&Doc> {
        let named = self.named.get_or_init(|| Named::new(self));
        named.at.get(path).map(|&i| &self.docs[i as usize])
    }

    /// The title of the file at `path`, empty where there is none, and whether its name says
    /// nothing. Reads nothing from storage.
    pub fn title(&self, path: &[u8]) -> (&str, bool) {
        let named = self.named.get_or_init(|| Named::new(self));
        let title = self.document(path).map_or("", |d| d.title.as_str());
        let name = path.rsplit(|&b| b == b'/').next().unwrap_or(path);
        (title, named.says_nothing(&String::from_utf8_lossy(name)))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn numbers_ids_and_app_patterns_are_no_words() {
        for name in [
            "26038387", "DOC-20260101-WA0003", "IMG_20260101_WA0012", "2026-01-01 10.22.31",
            "550e8400-e29b-41d4-a716-446655440000", "9f86d081884c7d659a2feaa0c55ad015", "a1B2c3D4e5",
            "12 (1)", "A4",
        ] {
            assert!(no_words(name), "{name}");
        }
        for name in [
            "Boarding Pass", "Print", "Invoice-20260101", "INV2026", "बिल", "发票", "rent_03",
            "DOC-20260101-WA0003 lease",
        ] {
            assert!(!no_words(name), "{name}");
        }
    }

    #[test]
    fn one_word_with_a_long_id_says_nothing() {
        let named = Named { at: HashMap::new(), shared: HashSet::new() };
        for name in [
            "ticket_455c1f3c2a4d4f404bf7d4.pdf", "Statement-1234567890123456.pdf",
            "receipt_550e8400-e29b-41d4-a716-446655440000.pdf", "order xK9pQ2mZ7rT4vB1n.pdf",
        ] {
            assert!(named.says_nothing(name), "{name}");
        }
        for name in [
            "e-PAN_card.pdf", "Invoice March.pdf", "Boarding_Pass(BLR-JAI).pdf",
            "rent agreement 455c1f3c2a4d4f404bf7d4.pdf", "Lease 2026-01-01 flat.pdf",
        ] {
            assert!(!named.says_nothing(name), "{name}");
        }
    }

    #[test]
    fn copy_marks_and_numbers_leave_the_bare_name() {
        assert_eq!(bare("Print(1)"), "print");
        assert_eq!(bare("Print_2 - Copy"), "print");
        assert_eq!(bare("Scan 001 (3)"), "scan");
        assert_eq!(bare("downloadfile-12"), "downloadfile");
    }
}
