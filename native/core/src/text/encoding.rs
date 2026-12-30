//! Which encoding a file is in, and turning its bytes into text. Nothing here reads files.

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Encoding {
    Utf8,
    Utf16Le,
    Utf16Be,
    Windows1252,
}

/// Of this many characters, more than one control character means the file is not text.
const CONTROL_SHARE: usize = 10;
/// UTF-16 without a mark: this many in ten pairs have a zero high byte, and fewer than one in a
/// hundred a zero low byte.
const HIGH_ZEROS_IN_TEN: usize = 3;
const LOW_ZEROS_ONE_IN: usize = 100;

/// Windows-1252 from 0x80 to 0x9F; the rest is the same as Latin-1.
const WINDOWS_HIGH: [u16; 32] = [
    0x20AC, 0xFFFD, 0x201A, 0x0192, 0x201E, 0x2026, 0x2020, 0x2021, 0x02C6, 0x2030, 0x0160,
    0x2039, 0x0152, 0xFFFD, 0x017D, 0xFFFD, 0xFFFD, 0x2018, 0x2019, 0x201C, 0x201D, 0x2022,
    0x2013, 0x2014, 0x02DC, 0x2122, 0x0161, 0x203A, 0x0153, 0xFFFD, 0x017E, 0x0178,
];

impl Encoding {
    /// Bytes in one code unit.
    pub fn unit_size(self) -> usize {
        match self {
            Encoding::Utf16Le | Encoding::Utf16Be => 2,
            _ => 1,
        }
    }

    /// The code unit starting at byte `at`, or None if it isn't all there.
    pub fn unit(self, bytes: &[u8], at: usize) -> Option<u16> {
        match self {
            Encoding::Utf16Le => Some(u16::from_le_bytes([*bytes.get(at)?, *bytes.get(at + 1)?])),
            Encoding::Utf16Be => Some(u16::from_be_bytes([*bytes.get(at)?, *bytes.get(at + 1)?])),
            _ => bytes.get(at).map(|&b| u16::from(b)),
        }
    }

    /// Bytes that aren't valid, and NULs, come out as the replacement character.
    pub fn decode(self, bytes: &[u8]) -> String {
        let text = match self {
            Encoding::Utf8 => String::from_utf8_lossy(bytes).into_owned(),
            Encoding::Windows1252 => bytes
                .iter()
                .map(|&b| {
                    let code = match b {
                        0x80..=0x9F => WINDOWS_HIGH[usize::from(b - 0x80)],
                        _ => u16::from(b),
                    };
                    char::from_u32(u32::from(code)).unwrap_or(char::REPLACEMENT_CHARACTER)
                })
                .collect(),
            Encoding::Utf16Le | Encoding::Utf16Be => {
                let units = (0..bytes.len() / 2).filter_map(|i| self.unit(bytes, i * 2));
                let mut text: String = char::decode_utf16(units)
                    .map(|c| c.unwrap_or(char::REPLACEMENT_CHARACTER))
                    .collect();
                if bytes.len() % 2 != 0 {
                    text.push(char::REPLACEMENT_CHARACTER);
                }
                text
            }
        };
        if text.contains('\0') {
            text.replace('\0', "\u{FFFD}")
        } else {
            text
        }
    }

    /// The largest place at or before `cut` that doesn't split a character.
    pub fn boundary(self, bytes: &[u8], cut: usize) -> usize {
        let mut at = cut.min(bytes.len());
        match self {
            Encoding::Utf8 => {
                // A character has at most three continuation bytes; more is invalid anyway.
                for _ in 0..3 {
                    if at > 0 && bytes.get(at).is_some_and(|&b| b & 0xC0 == 0x80) {
                        at -= 1;
                    }
                }
            }
            Encoding::Utf16Le | Encoding::Utf16Be => {
                at &= !1;
                // Not between the two halves of a pair.
                if at >= 2 && self.unit(bytes, at).is_some_and(|u| (0xDC00..0xE000).contains(&u)) {
                    at -= 2;
                }
            }
            Encoding::Windows1252 => {}
        }
        at
    }
}

/// The encoding of a file starting with `sample` and the length of its byte order mark, or None if
/// it doesn't look like text.
pub fn detect(sample: &[u8]) -> Option<(Encoding, usize)> {
    let (encoding, mark) = if sample.starts_with(&[0xEF, 0xBB, 0xBF]) {
        (Encoding::Utf8, 3)
    } else if sample.starts_with(&[0xFF, 0xFE]) {
        (Encoding::Utf16Le, 2)
    } else if sample.starts_with(&[0xFE, 0xFF]) {
        (Encoding::Utf16Be, 2)
    } else if let Some(wide) = unmarked_utf16(sample) {
        (wide, 0)
    } else if mostly_utf8(sample) {
        (Encoding::Utf8, 0)
    } else {
        (Encoding::Windows1252, 0)
    };
    is_text(encoding, sample.get(mark..).unwrap_or_default()).then_some((encoding, mark))
}

fn unmarked_utf16(sample: &[u8]) -> Option<Encoding> {
    let pairs = sample.len() / 2;
    if pairs == 0 {
        return None;
    }
    let zeros = |from: usize| sample.iter().skip(from).step_by(2).filter(|&&b| b == 0).count();
    let (first, second) = (zeros(0), zeros(1));
    let clear = |high: usize, low: usize| {
        high * 10 > pairs * HIGH_ZEROS_IN_TEN && low * LOW_ZEROS_ONE_IN < pairs
    };
    if clear(second, first) {
        Some(Encoding::Utf16Le)
    } else if clear(first, second) {
        Some(Encoding::Utf16Be)
    } else {
        None
    }
}

/// Valid, or with more good multi-byte characters than bad places.
fn mostly_utf8(sample: &[u8]) -> bool {
    let (mut good, mut bad) = (0usize, 0usize);
    for chunk in sample.utf8_chunks() {
        good += chunk.valid().chars().filter(|c| !c.is_ascii()).count();
        // The sample may end in the middle of a character.
        let end = chunk.invalid().as_ptr_range().end;
        let cut_off = end == sample.as_ptr_range().end && chunk.invalid().first() >= Some(&0xC2);
        if !chunk.invalid().is_empty() && !cut_off {
            bad += 1;
        }
    }
    bad == 0 || good > bad
}

fn is_text(encoding: Encoding, sample: &[u8]) -> bool {
    let size = encoding.unit_size();
    let (mut all, mut controls) = (0usize, 0usize);
    for unit in (0..sample.len() / size).filter_map(|i| encoding.unit(sample, i * size)) {
        all += 1;
        match unit {
            0 => return false,
            // Tab, line ends, form feed and the escape of coloured logs are ordinary.
            9 | 10 | 12 | 13 | 27 => {}
            1..=31 | 127 => controls += 1,
            _ => {}
        }
    }
    controls * CONTROL_SHARE <= all
}
