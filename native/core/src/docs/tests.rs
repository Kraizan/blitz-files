//! The list on disk, titles and all.

use super::*;

fn folder(name: &str) -> PathBuf {
    let dir = std::env::temp_dir().join(format!("blitz-titles-{name}-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&dir);
    dir
}

fn open(dir: &Path) -> Store {
    Store::open(dir.as_os_str().as_bytes())
}

fn found(path: &str, size: u64) -> Found {
    Found { path: path.into(), size, mtime: 100 }
}

fn reading(path: &str, size: u64, text: &str, title: Option<&str>) -> Reading {
    Reading {
        path: path.into(), size, mtime: 100, status: READ,
        pages: if text.is_empty() { Vec::new() } else { vec![text.to_string()] },
        title: title.map(str::to_string),
    }
}

/// The list as it was written before titles.
fn save_untitled(dir: &Path, view: &View) {
    let mut body = Vec::new();
    let number = |body: &mut Vec<u8>, n: u32| body.extend_from_slice(&n.to_le_bytes());
    for n in [view.next_id, view.next_segment, view.segments.len() as u32] {
        number(&mut body, n);
    }
    view.segments.iter().for_each(|s| number(&mut body, s.number));
    number(&mut body, view.docs.len() as u32);
    for doc in &view.docs {
        number(&mut body, doc.id);
        body.extend_from_slice(&[doc.status, doc.attempts, u8::from(doc.hidden)]);
        body.extend_from_slice(&doc.size.to_le_bytes());
        body.extend_from_slice(&doc.mtime.to_le_bytes());
        number(&mut body, doc.path.len() as u32);
        body.extend_from_slice(&doc.path);
    }
    let mut file = UNTITLED_MAGIC.to_vec();
    file.extend_from_slice(&checksum(&body).to_le_bytes());
    file.extend_from_slice(&body);
    std::fs::write(dir.join(LIST), file).unwrap();
}

#[test]
fn a_title_stays_with_its_document_and_goes_with_its_text() {
    let dir = folder("kept");
    let mut store = open(&dir);
    let none = HashSet::new();
    store.sync(vec![found("/s/a.pdf", 1)], &none, true).unwrap();
    store.add(vec![reading("/s/a.pdf", 1, "boarding gate", Some(" Boarding\n\tPass "))]).unwrap();
    assert_eq!(store.view().title(b"/s/a.pdf").0, "Boarding Pass");
    drop(store);
    let mut store = open(&dir);
    assert_eq!(store.view().title(b"/s/a.pdf").0, "Boarding Pass");
    // Renamed and moved.
    store.sync(vec![found("/s/sub/b.pdf", 1)], &none, true).unwrap();
    assert_eq!(store.view().title(b"/s/sub/b.pdf").0, "Boarding Pass");
    assert_eq!(store.view().title(b"/s/a.pdf").0, "");
    assert!(store.view().pending(9).is_empty());
    // Changed: read again, and until then there is none.
    store.sync(vec![found("/s/sub/b.pdf", 2)], &none, true).unwrap();
    assert_eq!(store.view().title(b"/s/sub/b.pdf").0, "");
    assert_eq!(store.view().pending(9)[0].status, PENDING);
    std::fs::remove_dir_all(dir).unwrap();
}

#[test]
fn a_list_without_titles_is_kept_and_only_titles_are_looked_for() {
    let dir = folder("older");
    let mut store = open(&dir);
    let none = HashSet::new();
    let files = || vec![found("/s/a.pdf", 1), found("/s/scan.pdf", 2), found("/s/new.pdf", 3)];
    store.sync(files(), &none, true).unwrap();
    store.add(vec![reading("/s/a.pdf", 1, "boarding gate", None),
        reading("/s/scan.pdf", 2, "", None)]).unwrap();
    save_untitled(&dir, &store.view());
    drop(store);

    let mut store = open(&dir);
    let view = store.view();
    assert_eq!(view.docs.len(), 3);
    assert_eq!(view.stats().ready, 1);
    // What is to be read comes first. A scan has no text and so no title.
    let pending: Vec<_> = view.pending(9).iter().map(|d| (d.name(), d.status)).collect();
    assert_eq!(pending, [(&b"new.pdf"[..], PENDING), (&b"a.pdf"[..], READ)]);

    // Only the title is taken: the words stay as they were.
    store.add(vec![reading("/s/a.pdf", 1, "other words", Some("Boarding Pass"))]).unwrap();
    let view = store.view();
    assert_eq!(view.title(b"/s/a.pdf").0, "Boarding Pass");
    assert_eq!(view.pending(9).len(), 1);
    let query = search::Query {
        text: "gate", order: search::ORDER_BEST, bounds: None, limit: 9,
    };
    assert_eq!(search::search(&view, &query, &Default::default()).len(), 1);
    drop(store);
    assert_eq!(open(&dir).view().title(b"/s/a.pdf").0, "Boarding Pass");
    std::fs::remove_dir_all(dir).unwrap();
}

#[test]
fn a_damaged_list_with_titles_empties_the_folder() {
    let dir = folder("damaged");
    let mut store = open(&dir);
    store.sync(vec![found("/s/a.pdf", 1)], &HashSet::new(), true).unwrap();
    store.add(vec![reading("/s/a.pdf", 1, "boarding gate", Some("Boarding Pass"))]).unwrap();
    drop(store);
    let whole = std::fs::read(dir.join(LIST)).unwrap();
    for cut in [whole.len() - 1, whole.len() - 14, 20] {
        std::fs::write(dir.join(LIST), &whole[..cut]).unwrap();
        assert!(load(&dir).is_none(), "{cut}");
    }
    assert!(open(&dir).view().docs.is_empty());
    std::fs::remove_dir_all(dir).unwrap();
}

#[test]
fn a_name_is_said_to_say_nothing_by_its_shape_or_by_how_many_share_it() {
    let dir = folder("names");
    let mut store = open(&dir);
    store.sync(vec![
        found("/s/downloadfile.pdf", 1), found("/s/a/downloadfile.pdf", 2),
        found("/s/b/downloadfile.pdf", 3), found("/s/Lease.pdf", 4),
        // Copies of one file are one document.
        found("/s/Warranty.pdf", 5), found("/s/a/Warranty.pdf", 5), found("/s/b/Warranty.pdf", 5),
    ], &HashSet::new(), true).unwrap();
    let view = store.view();
    let nothing = |path: &str| view.title(path.as_bytes()).1;
    assert!(nothing("/s/downloadfile.pdf"));
    assert!(nothing("/s/DOC-20260101-WA0003.pdf"));
    assert!(nothing("/s/Print(1).pdf"));
    assert!(nothing("/s/Scan_002.pdf"));
    assert!(!nothing("/s/Lease.pdf"));
    assert!(!nothing("/s/Warranty.pdf"));
    assert!(!nothing("/s/Rent agreement (1).pdf"));
    std::fs::remove_dir_all(dir).unwrap();
}
