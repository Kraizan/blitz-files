//! One immutable piece of the text index: a sorted list of words and, for each, the documents
//! that have it and the first page they have it on. Mapped, checked when opened.
//!
//! ```text
//!     magic, u32 words, u32 word bytes, u32 posting bytes, u64 checksum of what follows
//!     u32 word_end[words]     (ends in the word bytes)
//!     u32 posting_end[words]  (ends in the posting bytes)
//!     word bytes, in order
//!     postings: for each word, (varint: document id less the one before, u8 page)...
//! ```

use std::fs::File;
use std::io::Write;
use std::os::fd::AsRawFd;
use std::path::Path;

const MAGIC: &[u8; 8] = b"BLZDSEG1";
const HEADER: usize = 8 + 3 * 4 + 8;

/// A file mapped to be read. Never written once made, so the bytes don't change under us.
struct Mapped {
    at: *const u8,
    len: usize,
}

// Read-only memory.
unsafe impl Send for Mapped {}
unsafe impl Sync for Mapped {}

impl Mapped {
    fn open(path: &Path) -> Option<Mapped> {
        let file = File::open(path).ok()?;
        let len = usize::try_from(file.metadata().ok()?.len()).ok()?;
        if len < HEADER {
            return None;
        }
        // SAFETY: a new read-only mapping of an open file, of the length it has.
        let at = unsafe {
            libc::mmap(std::ptr::null_mut(), len, libc::PROT_READ, libc::MAP_PRIVATE,
                file.as_raw_fd(), 0)
        };
        (at != libc::MAP_FAILED).then_some(Mapped { at: at.cast(), len })
    }

    fn bytes(&self) -> &[u8] {
        // SAFETY: mapped for `len` bytes until dropped.
        unsafe { std::slice::from_raw_parts(self.at, self.len) }
    }
}

impl Drop for Mapped {
    fn drop(&mut self) {
        // SAFETY: what `open` mapped, once.
        unsafe { libc::munmap(self.at.cast_mut().cast(), self.len) };
    }
}

/// Eight bytes at a time: enough to tell a torn or damaged file from a whole one.
pub(super) fn checksum(bytes: &[u8]) -> u64 {
    let mut sum = 0xcbf2_9ce4_8422_2325u64 ^ bytes.len() as u64;
    let mut chunks = bytes.chunks_exact(8);
    for chunk in &mut chunks {
        let word = u64::from_le_bytes(chunk.try_into().unwrap_or_default());
        sum = (sum ^ word).wrapping_mul(0x0100_0000_01b3).rotate_left(23);
    }
    for &byte in chunks.remainder() {
        sum = (sum ^ u64::from(byte)).wrapping_mul(0x0100_0000_01b3);
    }
    sum
}

pub struct Segment {
    map: Mapped,
    pub number: u32,
    words: usize,
    text: usize,
}

impl Segment {
    pub fn open(path: &Path, number: u32) -> Option<Segment> {
        let map = Mapped::open(path)?;
        let data = map.bytes();
        let number_at = |at: usize| -> Option<usize> {
            Some(u32::from_le_bytes(data.get(at..at + 4)?.try_into().ok()?) as usize)
        };
        if &data[..8] != MAGIC {
            return None;
        }
        let (words, text, postings) = (number_at(8)?, number_at(12)?, number_at(16)?);
        let sum = u64::from_le_bytes(data.get(20..28)?.try_into().ok()?);
        let whole = HEADER
            .checked_add(words.checked_mul(8)?)?
            .checked_add(text)?
            .checked_add(postings)?;
        if whole != data.len() || checksum(&data[HEADER..]) != sum {
            return None;
        }
        // Every end in order and inside its part, so that nothing later can be out of bounds.
        let rising = |from: usize, most: usize| {
            let mut last = 0;
            (0..words).all(|i| {
                let Some(end) = number_at(from + i * 4) else { return false };
                let ok = end >= last && end <= most;
                last = end;
                ok
            })
        };
        if !rising(HEADER, text) || !rising(HEADER + words * 4, postings) {
            return None;
        }
        Some(Segment { map, number, words, text })
    }

    pub fn len(&self) -> usize {
        self.words
    }

    pub fn is_empty(&self) -> bool {
        self.words == 0
    }

    /// The size of the file.
    pub fn bytes(&self) -> usize {
        self.map.len
    }

    fn end(&self, table: usize, i: usize) -> usize {
        let at = HEADER + table * self.words * 4 + i * 4;
        let bytes = &self.map.bytes()[at..at + 4];
        u32::from_le_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]) as usize
    }

    fn span(&self, table: usize, i: usize) -> (usize, usize) {
        (if i == 0 { 0 } else { self.end(table, i - 1) }, self.end(table, i))
    }

    pub fn word(&self, i: usize) -> &[u8] {
        let (from, to) = self.span(0, i);
        &self.map.bytes()[HEADER + self.words * 8..][from..to]
    }

    /// The first word that isn't before `key`.
    pub fn lower_bound(&self, key: &[u8]) -> usize {
        let (mut from, mut to) = (0, self.words);
        while from < to {
            let mid = (from + to) / 2;
            if self.word(mid) < key {
                from = mid + 1;
            } else {
                to = mid;
            }
        }
        from
    }

    /// The (document, page) pairs of word `i`, in document order.
    pub fn postings(&self, i: usize) -> Postings<'_> {
        let (from, to) = self.span(1, i);
        let all = &self.map.bytes()[HEADER + self.words * 8 + self.text..];
        Postings { data: &all[from..to], doc: 0 }
    }
}

pub struct Postings<'a> {
    data: &'a [u8],
    doc: u32,
}

impl Iterator for Postings<'_> {
    type Item = (u32, u8);

    #[inline]
    fn next(&mut self) -> Option<(u32, u8)> {
        let (mut delta, mut shift, mut at) = (0u32, 0, 0);
        loop {
            let byte = *self.data.get(at)?;
            at += 1;
            delta |= u32::from(byte & 0x7f).checked_shl(shift)?;
            shift += 7;
            if byte < 0x80 {
                break;
            }
        }
        let page = *self.data.get(at)?;
        self.data = &self.data[at + 1..];
        self.doc = self.doc.wrapping_add(delta);
        Some((self.doc, page))
    }
}

/// Makes a segment from words given in order, each with its documents in order.
#[derive(Default)]
pub struct Writer {
    word_ends: Vec<u8>,
    posting_ends: Vec<u8>,
    text: Vec<u8>,
    postings: Vec<u8>,
}

impl Writer {
    pub fn push(&mut self, word: &[u8], documents: impl Iterator<Item = (u32, u8)>) {
        let before = self.postings.len();
        let mut last = 0;
        for (doc, page) in documents {
            let mut delta = doc - last;
            last = doc;
            while delta >= 0x80 {
                self.postings.push(delta as u8 | 0x80);
                delta >>= 7;
            }
            self.postings.push(delta as u8);
            self.postings.push(page);
        }
        // A word whose documents have all gone goes too.
        if self.postings.len() == before {
            return;
        }
        self.text.extend_from_slice(word);
        self.word_ends.extend_from_slice(&(self.text.len() as u32).to_le_bytes());
        self.posting_ends.extend_from_slice(&(self.postings.len() as u32).to_le_bytes());
    }

    /// Writes the file and has it on storage before returning.
    pub fn save(self, path: &Path) -> std::io::Result<()> {
        let mut body = self.word_ends;
        let words = body.len() / 4;
        body.extend_from_slice(&self.posting_ends);
        body.extend_from_slice(&self.text);
        body.extend_from_slice(&self.postings);
        let mut head = MAGIC.to_vec();
        for n in [words, self.text.len(), self.postings.len()] {
            head.extend_from_slice(&(n as u32).to_le_bytes());
        }
        head.extend_from_slice(&checksum(&body).to_le_bytes());
        let mut file = File::create(path)?;
        file.write_all(&head)?;
        file.write_all(&body)?;
        file.sync_all()
    }
}
