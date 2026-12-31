//! The index of documents over time: moves, the recycle bin, damage and being cut short.

mod made_up;

use blitz_core::docs::search::{search, Query, ORDER_BEST, ORDER_NEWEST};
use blitz_core::docs::{Found, Reading, Store, EMPTY, FAILED, LOCKED, PENDING, READ};
use std::collections::HashSet;
use std::path::Path;
use std::sync::atomic::AtomicBool;

fn open(dir: &Path) -> Store {
    Store::open(dir.as_os_str().as_encoded_bytes())
}

fn found(path: &str, size: u64, mtime: i64) -> Found {
    Found { path: path.into(), size, mtime }
}

fn reading(path: &str, size: u64, mtime: i64, text: &[&str]) -> Reading {
    let status = if text.is_empty() { EMPTY } else { READ };
    Reading {
        path: path.into(), size, mtime, status, title: Some(String::new()),
        pages: text.iter().map(|t| t.to_string()).collect(),
    }
}

fn hits(store: &Store, text: &str) -> Vec<(String, u8)> {
    let view = store.view();
    let query = Query { text, order: ORDER_BEST, bounds: None, limit: 50 };
    search(&view, &query, &AtomicBool::new(false)).iter()
        .map(|h| (String::from_utf8_lossy(h.doc.name()).into_owned(), h.page))
        .collect()
}

fn names(store: &Store, text: &str) -> Vec<String> {
    hits(store, text).into_iter().map(|(name, _)| name).collect()
}

#[test]
fn finds_words_inside_and_keeps_up() {
    let dir = made_up::temporary("store");
    let _ = std::fs::remove_dir_all(&dir);
    let mut store = open(&dir);
    let none = HashSet::new();
    let files = || vec![found("/s/DOC-WA0012.pdf", 10, 100), found("/s/scan.pdf", 20, 200),
        found("/s/water.pdf", 30, 300), found("/s/notes.docx", 40, 400)];
    assert!(store.sync(files(), &none, true).unwrap());
    assert!(!store.sync(files(), &none, true).unwrap());
    let view = store.view();
    let pending: Vec<_> = view.pending(9).iter().map(|d| d.name().to_vec()).collect();
    assert_eq!(pending, [b"water.pdf".to_vec(), b"scan.pdf".to_vec(), b"DOC-WA0012.pdf".to_vec()]);

    store.add(vec![reading("/s/DOC-WA0012.pdf", 10, 100, &["Your electricity bill", "Meter 4411"])]).unwrap();
    store.add(vec![reading("/s/scan.pdf", 20, 200, &[])]).unwrap();
    store.add(vec![reading("/s/water.pdf", 30, 300, &["Water supply bill"])]).unwrap();
    assert_eq!(names(&store, "electricity"), ["DOC-WA0012.pdf"]);
    // A prefix, a typo, and the page a word is first on.
    assert_eq!(names(&store, "electr"), ["DOC-WA0012.pdf"]);
    assert_eq!(names(&store, "electrcity"), ["DOC-WA0012.pdf"]);
    assert_eq!(hits(&store, "meter"), [("DOC-WA0012.pdf".to_string(), 1)]);
    // All words must be there, one of them inside.
    assert_eq!(names(&store, "bill water"), ["water.pdf"]);
    assert_eq!(names(&store, "bill 0012"), ["DOC-WA0012.pdf"]);
    assert!(names(&store, "0012").is_empty());
    assert!(names(&store, "electricity water").is_empty());
    assert!(names(&store, "e").is_empty());
    let view = store.view();
    let newest = Query { text: "bill", order: ORDER_NEWEST, bounds: None, limit: 1 };
    assert_eq!(search(&view, &newest, &AtomicBool::new(false))[0].doc.name(), b"water.pdf");
    let small = Query { text: "bill", order: ORDER_BEST, bounds: Some((0, 999, 0, 20)), limit: 9 };
    assert_eq!(search(&view, &small, &AtomicBool::new(false)).len(), 1);
    assert!(search(&view, &newest, &AtomicBool::new(true)).is_empty());
    assert_eq!(store.view().stats().ready, 2);

    // Renamed and moved: not read again. Binned: kept, not shown. Changed: read again.
    let moved = vec![found("/s/sub/power.pdf", 10, 100), found("/s/scan.pdf", 20, 200),
        found("/s/notes.docx", 40, 400)];
    store.sync(moved, &HashSet::from([(30, 300)]), true).unwrap();
    assert_eq!(names(&store, "electricity"), ["power.pdf"]);
    assert!(names(&store, "water").is_empty());
    assert!(store.view().pending(9).is_empty());
    drop(store);
    let mut store = open(&dir);
    store.sync(files(), &none, true).unwrap();
    assert_eq!(names(&store, "water"), ["water.pdf"]);
    store.sync(vec![found("/s/water.pdf", 31, 301)], &none, true).unwrap();
    assert!(names(&store, "water").is_empty() && names(&store, "electricity").is_empty());
    assert_eq!(store.view().pending(9).len(), 1);

    // A reader that dies twice is left alone; locked stays locked.
    let failed = || Reading {
        path: b"/s/water.pdf".to_vec(), size: 31, mtime: 301, status: FAILED, pages: Vec::new(),
        title: None,
    };
    store.add(vec![failed()]).unwrap();
    assert_eq!(store.view().docs[0].status, PENDING);
    store.add(vec![failed()]).unwrap();
    assert_eq!(store.view().docs[0].status, FAILED);
    store.sync(vec![found("/s/water.pdf", 32, 302)], &none, true).unwrap();
    let locked = Reading { size: 32, mtime: 302, status: LOCKED, ..failed() };
    store.add(vec![locked]).unwrap();
    assert!(store.view().pending(9).is_empty());
    std::fs::remove_dir_all(dir).unwrap();
}

#[test]
fn damage_and_leftovers() {
    let docs = made_up::world(0, 3);
    let dir = made_up::temporary("damage");
    let store = made_up::store(&dir, &docs, 7);
    let whole = store.view().stats();
    drop(store);
    // Killed midway: what nothing names goes.
    std::fs::write(dir.join("words.999"), b"half").unwrap();
    std::fs::write(dir.join("docs.dir.tmp"), b"half").unwrap();
    assert_eq!(open(&dir).view().stats(), whole);
    assert!(!dir.join("words.999").exists() && !dir.join("docs.dir.tmp").exists());
    // Damaged anywhere: empty, and made again.
    for entry in std::fs::read_dir(&dir).unwrap().flatten() {
        let _ = made_up::store(&dir, &docs, 7);
        let name = entry.file_name();
        let Ok(mut bytes) = std::fs::read(dir.join(&name)) else { continue };
        if bytes.is_empty() {
            // The lock holds nothing.
            continue;
        }
        let at = bytes.len() / 2;
        bytes[at] ^= 1;
        std::fs::write(dir.join(&name), &bytes).unwrap();
        assert_eq!(open(&dir).view().stats().documents, 0, "{name:?}");
        bytes.truncate(at);
        let _ = made_up::store(&dir, &docs, 7);
        std::fs::write(dir.join(&name), &bytes).unwrap();
        assert_eq!(open(&dir).view().stats().documents, 0, "{name:?}");
    }
    std::fs::remove_dir_all(dir).unwrap();
}

#[test]
fn batches_search_alike() {
    let docs = made_up::world(1, 11);
    let (one, many) = (made_up::temporary("one"), made_up::temporary("many"));
    let (a, b) = (made_up::store(&one, &docs, 1000), made_up::store(&many, &docs, 1));
    for text in ["statement", "balance branch", "बिजली", "factura", "tickt"] {
        assert_eq!(hits(&a, text), hits(&b, text), "{text}");
        assert!(!hits(&a, text).is_empty(), "{text}");
    }
    std::fs::remove_dir_all(one).unwrap();
    std::fs::remove_dir_all(many).unwrap();
}
