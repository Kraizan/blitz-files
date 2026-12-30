//! Where one row ends: a line or a piece of a long one, or a table's record. Nothing here reads
//! files.

use super::encoding::Encoding;

/// The most bytes of a line that are shown as one row.
pub const MAX_PIECE: usize = 4096;
/// The most bytes of a record, whose quoted fields may hold line ends.
pub const MAX_RECORD: usize = 64 * 1024;
/// A window this much longer than the limit also holds the line end.
pub const SLACK: usize = 8;
/// How far back a cut looks for a space or a comma.
const NICE_CUT: usize = 256;

const LF: u16 = b'\n' as u16;
const CR: u16 = b'\r' as u16;
const QUOTE: u16 = b'"' as u16;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Found {
    /// Bytes of the row without its line end.
    pub content: usize,
    /// From this row's start to the next one's.
    pub next: usize,
    /// False for a piece that the next row carries on.
    pub ends_line: bool,
}

/// The row at the start of `window`, which holds `MAX_PIECE + SLACK` bytes unless the file ends
/// first.
pub fn line(encoding: Encoding, window: &[u8]) -> Found {
    let size = encoding.unit_size();
    let searched = window.len().min(MAX_PIECE + size);
    let end = if size == 1 {
        memchr::memchr2(b'\n', b'\r', &window[..searched])
    } else {
        (0..searched / 2)
            .map(|i| i * 2)
            .find(|&at| matches!(encoding.unit(window, at), Some(LF | CR)))
    };
    match end {
        Some(at) => ended(encoding, window, at),
        None => unended(encoding, window, MAX_PIECE),
    }
}

/// The record at the start of `window`, which holds `MAX_RECORD + SLACK` bytes unless the file
/// ends first. A quote opens a quoted field only where a field starts.
pub fn record(encoding: Encoding, window: &[u8], separator: u8) -> Found {
    let size = encoding.unit_size();
    let separator = u16::from(separator);
    let (mut quoted, mut field_start) = (false, true);
    let mut at = 0;
    while at <= MAX_RECORD {
        let Some(unit) = encoding.unit(window, at) else { break };
        if quoted {
            if unit == QUOTE {
                if encoding.unit(window, at + size) == Some(QUOTE) {
                    at += size;
                } else {
                    quoted = false;
                }
            }
        } else if unit == LF || unit == CR {
            return ended(encoding, window, at);
        } else {
            quoted = unit == QUOTE && field_start;
            field_start = unit == separator;
        }
        at += size;
    }
    unended(encoding, window, MAX_RECORD)
}

fn ended(encoding: Encoding, window: &[u8], at: usize) -> Found {
    let size = encoding.unit_size();
    let both = encoding.unit(window, at) == Some(CR) && encoding.unit(window, at + size) == Some(LF);
    Found { content: at, next: at + if both { 2 * size } else { size }, ends_line: true }
}

/// The end of the file, or a cut.
fn unended(encoding: Encoding, window: &[u8], most: usize) -> Found {
    if window.len() <= most {
        return Found { content: window.len(), next: window.len(), ends_line: true };
    }
    let cut = cut(encoding, window, most);
    Found { content: cut, next: cut, ends_line: false }
}

fn cut(encoding: Encoding, window: &[u8], most: usize) -> usize {
    let size = encoding.unit_size();
    let mut at = most - most % size;
    while at > most - NICE_CUT {
        let before = encoding.unit(window, at - size);
        if before.is_some_and(|u| [b' ', b'\t', b',', b';'].iter().any(|&c| u == u16::from(c))) {
            return at;
        }
        at -= size;
    }
    encoding.boundary(window, most)
}
