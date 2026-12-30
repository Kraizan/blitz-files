//! A text file read a few rows at a time, with positioned reads: a file that shrinks while open
//! gives short reads, where a mapping would kill the process. Memory stays bounded whatever the
//! size: a sparse index of row starts, and one read buffer per call.

mod encoding;
mod rows;
mod table;

use std::ffi::OsStr;
use std::fs::{File, OpenOptions};
use std::io;
use std::os::unix::ffi::OsStrExt;
use std::os::unix::fs::{FileExt, OpenOptionsExt};
use std::sync::{Mutex, MutexGuard, PoisonError};

pub use encoding::Encoding;

/// What the first screen is made from, and what the encoding and the table are judged by.
const SAMPLE: usize = 64 * 1024;
const CHUNK: usize = 256 * 1024;
/// Bytes indexed by one `index_step`, so that the caller can stop between them.
const STEP: u64 = 4 << 20;
/// Every this many rows is remembered at first; doubled whenever the list is full.
const FIRST_STRIDE: u64 = 128;
const MAX_MARKS: usize = 32 * 1024;
/// The most rows one call returns.
pub const MAX_ROWS: usize = 512;
/// The most bytes of one table cell that are handed over.
const MAX_CELL: usize = 4096;

/// How the file is to be read.
#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Shape {
    Lines,
    Csv,
    Tsv,
}

pub enum OpenError {
    Errno(i32),
    NotText,
}

/// A row's start.
#[derive(Clone, Copy)]
struct Mark {
    offset: u64,
    /// The logical line (or record) it belongs to, from 0.
    line: u64,
    /// It carries on the row before it.
    continued: bool,
}

struct Index {
    stride: u64,
    /// The starts of rows 0, stride, 2 * stride and so on.
    marks: Vec<Mark>,
    /// The first row not yet counted.
    next: Mark,
    rows: u64,
    done: bool,
}

pub struct Info {
    pub encoding: Encoding,
    /// The table's separator, or None for plain text.
    pub separator: Option<u8>,
    pub rows: u64,
    pub lines: u64,
    pub indexed: u64,
    pub length: u64,
    pub done: bool,
}

pub struct Row {
    pub offset: u64,
    pub line: u64,
    pub continued: bool,
    /// One for plain text; a table's fields otherwise.
    pub cells: Vec<String>,
}

pub struct TextFile {
    file: File,
    /// The length at opening. What is added later isn't shown.
    length: u64,
    encoding: Encoding,
    separator: Option<u8>,
    index: Mutex<Index>,
    /// One indexing step at a time.
    stepping: Mutex<()>,
}

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}

fn errno(error: io::Error) -> OpenError {
    OpenError::Errno(error.raw_os_error().unwrap_or(libc::EIO))
}

/// Fills as much of `buffer` as the file has from `at`. A read that fails ends it, like the end.
fn read_full(file: &File, buffer: &mut [u8], at: u64) -> usize {
    let mut filled = 0;
    while filled < buffer.len() {
        match file.read_at(&mut buffer[filled..], at + filled as u64) {
            Ok(0) => break,
            Ok(n) => filled += n,
            Err(e) if e.kind() == io::ErrorKind::Interrupted => {}
            Err(_) => break,
        }
    }
    filled
}

/// The part of the file that rows are being looked for in.
struct Window<'a> {
    file: &'a File,
    length: u64,
    buffer: Vec<u8>,
    start: u64,
    filled: usize,
}

impl<'a> Window<'a> {
    fn new(file: &'a File, length: u64) -> Self {
        Window { file, length, buffer: Vec::new(), start: 0, filled: 0 }
    }

    /// `want` bytes from `at`, or fewer where the file ends.
    fn at(&mut self, at: u64, want: usize) -> &[u8] {
        let need = self.length.saturating_sub(at).min(want as u64);
        if at < self.start || at + need > self.start + self.filled as u64 {
            let size = self.length.saturating_sub(at).min(CHUNK.max(want) as u64) as usize;
            self.buffer.resize(size, 0);
            self.filled = read_full(self.file, &mut self.buffer, at);
            self.start = at;
        }
        let from = ((at - self.start) as usize).min(self.filled);
        &self.buffer[from..self.filled.min(from + want)]
    }
}

impl TextFile {
    /// Opens `path` and indexes its first part.
    pub fn open(path: &[u8], shape: Shape) -> Result<TextFile, OpenError> {
        // Non-blocking so that a pipe of that name can't hang the open.
        let file = OpenOptions::new()
            .read(true)
            .custom_flags(libc::O_NONBLOCK)
            .open(OsStr::from_bytes(path))
            .map_err(errno)?;
        let metadata = file.metadata().map_err(errno)?;
        if !metadata.is_file() {
            return Err(OpenError::Errno(libc::EINVAL));
        }
        let length = metadata.len();
        let mut sample = vec![0; length.min(SAMPLE as u64) as usize];
        let filled = read_full(&file, &mut sample, 0);
        sample.truncate(filled);
        let (encoding, mark) = encoding::detect(&sample).ok_or(OpenError::NotText)?;
        let candidates: &[u8] = match shape {
            Shape::Lines => b"",
            Shape::Csv => b",;",
            Shape::Tsv => b"\t",
        };
        let separator =
            table::sniff(encoding, &sample[mark..], filled as u64 == length, candidates);
        let first = Mark { offset: mark as u64, line: 0, continued: false };
        let text = TextFile {
            file,
            length,
            encoding,
            separator,
            index: Mutex::new(Index {
                stride: FIRST_STRIDE,
                marks: vec![first],
                next: first,
                rows: 0,
                done: first.offset >= length,
            }),
            stepping: Mutex::new(()),
        };
        text.advance(SAMPLE as u64);
        Ok(text)
    }

    /// Counts the next part of the file. True once all of it is counted.
    pub fn index_step(&self) -> bool {
        self.advance(STEP)
    }

    fn advance(&self, budget: u64) -> bool {
        let _one = lock(&self.stepping);
        let (mut next, mut rows, stride, done) = {
            let index = lock(&self.index);
            (index.next, index.rows, index.stride, index.done)
        };
        if done {
            return true;
        }
        let mut window = Window::new(&self.file, self.length);
        let mut marks = Vec::new();
        let until = next.offset.saturating_add(budget);
        let mut ended = false;
        while next.offset < until {
            let at = next;
            if !self.step(&mut window, &mut next) {
                ended = true;
                break;
            }
            if rows > 0 && rows % stride == 0 {
                marks.push(at);
            }
            rows += 1;
        }
        ended |= next.offset >= self.length;
        let mut index = lock(&self.index);
        index.marks.append(&mut marks);
        while index.marks.len() > MAX_MARKS {
            let mut i = 0;
            index.marks.retain(|_| {
                i += 1;
                i % 2 == 1
            });
            index.stride *= 2;
        }
        index.next = next;
        index.rows = rows;
        index.done = ended;
        ended
    }

    /// Moves `mark` over one row. False if the file has nothing there.
    fn step(&self, window: &mut Window, mark: &mut Mark) -> bool {
        let Some((found, _)) = self.row(window, mark.offset) else { return false };
        mark.offset += found.next as u64;
        if found.ends_line {
            mark.line += 1;
        }
        mark.continued = !found.ends_line;
        true
    }

    fn row<'w>(&self, window: &'w mut Window, at: u64) -> Option<(rows::Found, &'w [u8])> {
        let most = if self.separator.is_some() { rows::MAX_RECORD } else { rows::MAX_PIECE };
        let bytes = window.at(at, most + rows::SLACK);
        if bytes.is_empty() {
            return None;
        }
        let found = match self.separator {
            Some(separator) => rows::record(self.encoding, bytes, separator),
            None => rows::line(self.encoding, bytes),
        };
        (found.next > 0).then(|| (found, &bytes[..found.content]))
    }

    pub fn info(&self) -> Info {
        let index = lock(&self.index);
        Info {
            encoding: self.encoding,
            separator: self.separator,
            rows: index.rows,
            lines: index.next.line + u64::from(index.next.continued),
            indexed: index.next.offset.min(self.length),
            length: self.length,
            done: index.done,
        }
    }

    /// The nearest remembered row at or before what `before` picks, and its number.
    fn mark(&self, before: impl FnOnce(&Index) -> usize) -> (Mark, u64, u64) {
        let index = lock(&self.index);
        let k = before(&index).min(index.marks.len() - 1);
        (index.marks[k], k as u64 * index.stride, index.rows)
    }

    /// Up to `count` rows from row `first`, among those counted so far.
    pub fn rows(&self, first: u64, count: usize) -> Vec<Row> {
        let (mut mark, mut row, total) = self.mark(|index| (first / index.stride) as usize);
        let mut out = Vec::new();
        if first >= total {
            return out;
        }
        let count = (count.min(MAX_ROWS) as u64).min(total - first) as usize;
        let mut window = Window::new(&self.file, self.length);
        while row < first {
            if !self.step(&mut window, &mut mark) {
                return out;
            }
            row += 1;
        }
        while out.len() < count {
            let Some((_, bytes)) = self.row(&mut window, mark.offset) else { break };
            let cells = self.cells(self.encoding.decode(bytes));
            out.push(Row { offset: mark.offset, line: mark.line, continued: mark.continued, cells });
            if !self.step(&mut window, &mut mark) {
                break;
            }
        }
        out
    }

    fn cells(&self, text: String) -> Vec<String> {
        let Some(separator) = self.separator else { return vec![text] };
        let (mut cells, _) = table::split(&text, char::from(separator));
        for cell in &mut cells {
            if cell.len() > MAX_CELL {
                let mut end = MAX_CELL;
                while !cell.is_char_boundary(end) {
                    end -= 1;
                }
                cell.truncate(end);
            }
        }
        cells
    }

    /// The counted row that holds byte `offset`, or the last one before it.
    pub fn row_at(&self, offset: u64) -> u64 {
        let (mut mark, mut row, total) =
            self.mark(|index| index.marks.partition_point(|m| m.offset <= offset).saturating_sub(1));
        let mut window = Window::new(&self.file, self.length);
        while row + 1 < total {
            let mut next = mark;
            if !self.step(&mut window, &mut next) || next.offset > offset {
                break;
            }
            mark = next;
            row += 1;
        }
        row.min(total.saturating_sub(1))
    }
}
