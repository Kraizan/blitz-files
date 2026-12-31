//! Text split into words, the same way for what is read and for what is typed. No word lists:
//! it works for any script that puts spaces between words.

use crate::index::plain;

/// The fewest and most characters a kept word has.
const SHORTEST: usize = 2;
const LONGEST: usize = 32;
/// A word of digits only is kept from this length: shorter ones say nothing.
const SHORTEST_NUMBER: usize = 3;

/// Whether `c` is part of a word. Marks that are not letters, such as the Devanagari virama and
/// most vowel signs of Indian and Thai scripts, belong to the word they stand in.
pub fn in_word(c: char) -> bool {
    if c.is_ascii() {
        return c.is_ascii_alphanumeric();
    }
    c.is_alphanumeric()
        || matches!(c,
            '\u{300}'..='\u{36f}' | '\u{591}'..='\u{5c7}' | '\u{610}'..='\u{61a}'
            | '\u{64b}'..='\u{65f}' | '\u{900}'..='\u{963}' | '\u{980}'..='\u{dff}'
            | '\u{e00}'..='\u{e4e}' | '\u{200c}' | '\u{200d}')
}

/// `word` lowercased and without accents.
pub fn fold(word: &str, out: &mut String) {
    out.clear();
    for c in word.chars() {
        if c.is_ascii() {
            out.push(c.to_ascii_lowercase());
        } else if !matches!(c, '\u{200c}' | '\u{200d}') {
            out.extend(c.to_lowercase().filter_map(plain));
        }
    }
}

/// Each word of `text`, folded. `shortest` is 1 for what is typed, where a letter still counts.
pub fn each(text: &str, shortest: usize, mut found: impl FnMut(&str)) {
    let mut folded = String::new();
    for word in text.split(|c| !in_word(c)).filter(|w| !w.is_empty()) {
        // Longer than any word in any form: an encoded blob, not text.
        if word.len() > LONGEST * 4 {
            continue;
        }
        fold(word, &mut folded);
        let letters = folded.chars().count();
        let number = folded.bytes().all(|b| b.is_ascii_digit());
        let least = if number && shortest > 1 { SHORTEST_NUMBER } else { shortest };
        if letters >= least && letters <= LONGEST {
            found(&folded);
        }
    }
}

/// [`each`] for the text of a document.
pub fn of_text(text: &str, found: impl FnMut(&str)) {
    each(text, SHORTEST, found);
}

#[cfg(test)]
mod tests {
    use super::*;

    fn words(text: &str) -> Vec<String> {
        let mut out = Vec::new();
        of_text(text, |w| out.push(w.to_string()));
        out
    }

    #[test]
    fn splits_and_folds() {
        assert_eq!(words("Electricity-Bill: Rs.1,234 a 12"), ["electricity", "bill", "rs", "234"]);
        assert_eq!(words("Facturación Électrique"), ["facturacion", "electrique"]);
        // Vowel signs and the virama stay inside their words.
        assert_eq!(words("बिजली का बिल, विद्युत।"), ["बिजली", "का", "बिल", "विद्युत"]);
    }
}
