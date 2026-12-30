use std::fs;
use std::path::PathBuf;

use blitz_core::text::{Encoding, OpenError, Shape, TextFile};

struct Temp(PathBuf);

impl Temp {
    fn new(name: &str, content: &[u8]) -> Temp {
        let path = std::env::temp_dir().join(format!("blitz-text-{}-{name}", std::process::id()));
        fs::write(&path, content).unwrap();
        Temp(path)
    }

    fn open(&self, shape: Shape) -> Result<TextFile, OpenError> {
        let file = TextFile::open(self.0.as_os_str().as_encoded_bytes(), shape)?;
        while !file.index_step() {}
        Ok(file)
    }
}

impl Drop for Temp {
    fn drop(&mut self) {
        let _ = fs::remove_file(&self.0);
    }
}

fn lines(file: &TextFile) -> Vec<String> {
    file.rows(0, 512).into_iter().map(|r| r.cells.join("|")).collect()
}

#[test]
fn every_kind_of_line_end() {
    let temp = Temp::new("ends", b"one\ntwo\r\nthree\rfour\n\nsix");
    let file = temp.open(Shape::Lines).ok().unwrap();
    assert_eq!(lines(&file), ["one", "two", "three", "four", "", "six"]);
    assert_eq!(file.info().lines, 6);
}

#[test]
fn an_empty_file_has_no_rows() {
    let temp = Temp::new("empty", b"");
    let info = temp.open(Shape::Lines).ok().unwrap().info();
    assert_eq!((info.rows, info.done), (0, true));
}

#[test]
fn a_binary_file_is_not_text() {
    let temp = Temp::new("binary", &[0x7f, b'E', b'L', b'F', 0, 0, 1, 2, 3]);
    assert!(matches!(temp.open(Shape::Lines), Err(OpenError::NotText)));
}

#[test]
fn encodings() {
    let utf16: Vec<u8> = [0xFF, 0xFE]
        .into_iter()
        .chain("h\u{e9}llo\nनमस्ते".encode_utf16().flat_map(u16::to_le_bytes))
        .collect();
    let cases: [(&[u8], Encoding, &[&str]); 4] = [
        (&utf16, Encoding::Utf16Le, &["h\u{e9}llo", "नमस्ते"]),
        (b"\xEF\xBB\xBFmarked", Encoding::Utf8, &["marked"]),
        (b"caf\xE9 \x93quoted\x94", Encoding::Windows1252, &["café \u{201c}quoted\u{201d}"]),
        ("good ü ü ü bad \u{0}".trim_end_matches('\u{0}').as_bytes(), Encoding::Utf8,
            &["good ü ü ü bad "]),
    ];
    for (bytes, encoding, expected) in cases {
        let temp = Temp::new("encoding", bytes);
        let file = temp.open(Shape::Lines).ok().unwrap();
        assert_eq!(file.info().encoding, encoding);
        assert_eq!(lines(&file), expected);
    }
}

#[test]
fn a_long_line_is_cut_between_characters_and_keeps_its_number() {
    let long = "é".repeat(10_000);
    let temp = Temp::new("long", format!("{long}\nend").as_bytes());
    let file = temp.open(Shape::Lines).ok().unwrap();
    let rows = file.rows(0, 512);
    assert!(rows.len() > 3);
    assert!(rows.iter().all(|r| !r.cells[0].contains('\u{fffd}')));
    assert_eq!(rows.iter().map(|r| r.cells[0].as_str()).collect::<String>(), long + "end");
    assert!(rows[1].continued && rows[1].line == 0);
    assert_eq!(rows.last().unwrap().line, 1);
    assert_eq!(file.info().lines, 2);
}

#[test]
fn rows_far_down_a_big_file_are_found() {
    let text: String = (0..300_000).map(|i| format!("line {i}\n")).collect();
    let temp = Temp::new("big", text.as_bytes());
    let file = temp.open(Shape::Lines).ok().unwrap();
    assert_eq!(file.info().rows, 300_000);
    assert_eq!(file.rows(299_999, 10)[0].cells[0], "line 299999");
    let row = file.rows(150_001, 1).remove(0);
    assert_eq!(row.cells[0], "line 150001");
    assert_eq!(file.row_at(row.offset + 3), 150_001);
    assert!(file.rows(300_000, 1).is_empty());
}

#[test]
fn quoted_csv_with_line_ends_and_semicolons() {
    let temp = Temp::new("csv", b"name,note\n\"a, b\",\"two\nlines\"\nc,\"say \"\"hi\"\"\"\n");
    let file = temp.open(Shape::Csv).ok().unwrap();
    assert_eq!(file.info().separator, Some(b','));
    assert_eq!(lines(&file), ["name|note", "a, b|two\nlines", "c|say \"hi\""]);
    let semi = Temp::new("semi", b"a;b;c\n1,5;2;3\n4;5;6\n");
    let file = semi.open(Shape::Csv).ok().unwrap();
    assert_eq!(file.info().separator, Some(b';'));
    assert_eq!(lines(&file)[1], "1,5|2|3");
}

#[test]
fn tabs_and_a_csv_that_is_no_table() {
    let tabs = Temp::new("tsv", b"a\tb\n1\t2\n");
    assert_eq!(lines(&tabs.open(Shape::Tsv).ok().unwrap()), ["a|b", "1|2"]);
    let prose = Temp::new("prose", b"just words\nand more words\n");
    let file = prose.open(Shape::Csv).ok().unwrap();
    assert_eq!(file.info().separator, None);
}
