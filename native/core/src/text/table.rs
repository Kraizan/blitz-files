//! Comma, semicolon and tab separated records. Nothing here reads files.

use super::encoding::Encoding;
use super::rows;

pub const MAX_COLUMNS: usize = 256;
/// Records looked at to decide whether a file is a table.
const SNIFFED: usize = 100;
/// Of ten records, this many must have the same number of fields.
const ALIKE_IN_TEN: usize = 8;

/// The fields of one record, and whether its quoting was in order.
pub fn split(record: &str, separator: char) -> (Vec<String>, bool) {
    let mut fields = Vec::new();
    let mut field = String::new();
    let (mut quoted, mut closed, mut clean) = (false, false, true);
    let mut chars = record.chars().peekable();
    while let Some(c) = chars.next() {
        if quoted {
            if c != '"' {
                field.push(c);
            } else if chars.next_if_eq(&'"').is_some() {
                field.push('"');
            } else {
                quoted = false;
                closed = true;
            }
        } else if c == separator {
            if fields.len() + 1 >= MAX_COLUMNS {
                break;
            }
            fields.push(std::mem::take(&mut field));
            closed = false;
        } else if c == '"' && field.is_empty() && !closed {
            quoted = true;
        } else {
            // Text after a closing quote.
            clean &= !closed;
            field.push(c);
        }
    }
    fields.push(field);
    (fields, clean && !quoted)
}

/// The separator under which `sample` reads as a table, from `candidates`. `whole` says that the
/// sample is the whole file, so its last record is complete.
pub fn sniff(encoding: Encoding, sample: &[u8], whole: bool, candidates: &[u8]) -> Option<u8> {
    let mut best: Option<(usize, usize, u8)> = None;
    for &separator in candidates {
        let mut counts = Vec::new();
        let mut at = 0;
        while at < sample.len() && counts.len() < SNIFFED {
            let found = rows::record(encoding, &sample[at..], separator);
            let complete = at + found.next < sample.len() || whole;
            if !complete || found.next == 0 {
                break;
            }
            let text = encoding.decode(&sample[at..at + found.content]);
            at += found.next;
            if text.is_empty() {
                continue;
            }
            let (fields, clean) = split(&text, char::from(separator));
            counts.push(if clean && found.ends_line { fields.len() } else { 0 });
        }
        let columns = |n: usize| counts.iter().filter(|&&c| c == n).count();
        let Some((alike, width)) = counts.iter().filter(|&&c| c > 1).map(|&c| (columns(c), c)).max()
        else {
            continue;
        };
        if alike * 10 >= counts.len() * ALIKE_IN_TEN && best.is_none_or(|b| (alike, width) > (b.0, b.1)) {
            best = Some((alike, width, separator));
        }
    }
    best.map(|b| b.2)
}
