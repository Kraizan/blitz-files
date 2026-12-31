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

/// `count` words of their own, led by `of`.
fn text(of: &str, count: usize) -> String {
    (0..count).map(|i| {
        let tail = [(i / 26) as u8, (i % 26) as u8].map(|n| (b'a' + n) as char);
        format!("{of}{}{} ", tail[0], tail[1])
    }).collect()
}

fn filled(name: &str, files: &[(&str, &str, Option<&str>)]) -> (Store, PathBuf) {
    let dir = folder(name);
    let mut store = open(&dir);
    store.sync(files.iter().enumerate().map(|(i, f)| found(f.0, i as u64 + 1)).collect(),
        &HashSet::new(), true).unwrap();
    store.add(files.iter().enumerate()
        .map(|(i, f)| reading(f.0, i as u64 + 1, f.1, f.2)).collect()).unwrap();
    (store, dir)
}

fn paths(proposal: &series::Proposal) -> Vec<String> {
    let mut all: Vec<String> = proposal.docs.iter()
        .map(|d| String::from_utf8_lossy(&d.path).into_owned()).collect();
    all.sort();
    all
}

#[test]
fn a_series_takes_three_that_are_all_alike_and_is_named_by_what_their_names_share() {
    let rent = text("rent", 40);
    let (march, april, may) =
        (format!("{rent} march"), format!("{rent} april"), format!("{rent} may"));
    let (two_a, two_b) = (text("bank", 40), format!("{} more", text("bank", 40)));
    let (short_a, short_b, short_c) =
        (text("stamp", 8), format!("{} x1", text("stamp", 8)), format!("{} x2", text("stamp", 8)));
    let other = text("other", 40);
    let (store, dir) = filled("series", &[
        ("/s/Rent receipt March.pdf", &march, None),
        ("/s/Rent receipt April.pdf", &april, None),
        ("/s/Rent receipt May.pdf", &may, None),
        // Only two, and too little said.
        ("/s/Bank one.pdf", &two_a, None), ("/s/Bank two.pdf", &two_b, None),
        ("/s/a.pdf", &short_a, None), ("/s/b.pdf", &short_b, None), ("/s/c.pdf", &short_c, None),
        ("/s/Other.pdf", &other, None),
    ]);
    let view = store.view();
    let found = series::proposals(&view, &[]);
    assert_eq!(found.len(), 1);
    assert_eq!(found[0].into, None);
    assert_eq!(found[0].name, "Rent receipt");
    assert_eq!(paths(&found[0]), [
        "/s/Rent receipt April.pdf", "/s/Rent receipt March.pdf", "/s/Rent receipt May.pdf",
    ]);
    // Files that are in a collection are not offered as a series again.
    let own = vec![vec![b"/s/Rent receipt May.pdf".to_vec()]];
    assert!(series::proposals(&view, &own).is_empty());
    std::fs::remove_dir_all(dir).unwrap();
}

#[test]
fn a_series_with_no_name_to_rely_on_has_none_and_a_shared_title_is_one() {
    let a = text("slip", 40);
    let (b, c) = (format!("{a} one"), format!("{a} two"));
    let (x, y) = (text("other", 40), text("else", 40));
    let (store, dir) = filled("unnamed", &[
        ("/s/1001.pdf", &a, None), ("/s/1002.pdf", &b, None), ("/s/1003.pdf", &c, None),
        ("/s/x.pdf", &x, None), ("/s/y.pdf", &y, None),
    ]);
    assert_eq!(series::proposals(&store.view(), &[])[0].name, "");
    std::fs::remove_dir_all(dir).unwrap();
    let (store, dir) = filled("titled", &[
        ("/s/1001.pdf", &a, Some("Salary Slip")), ("/s/1002.pdf", &b, Some("Salary Slip")),
        ("/s/1003.pdf", &c, Some("Salary Slip")),
        ("/s/x.pdf", &x, None), ("/s/y.pdf", &y, None),
    ]);
    assert_eq!(series::proposals(&store.view(), &[])[0].name, "Salary Slip");
    std::fs::remove_dir_all(dir).unwrap();
}

#[test]
fn files_like_two_of_a_collection_are_offered_to_it_when_there_are_three() {
    let base = text("lease", 40);
    let all: Vec<String> = ["one", "two", "three", "four", "five"].iter()
        .map(|n| format!("{base} {n}")).collect();
    let other = text("other", 40);
    let (store, dir) = filled("additions", &[
        ("/s/1.pdf", &all[0], None), ("/s/2.pdf", &all[1], None), ("/s/3.pdf", &all[2], None),
        ("/s/4.pdf", &all[3], None), ("/s/5.pdf", &all[4], None), ("/s/6.pdf", &other, None),
    ]);
    let view = store.view();
    let own = |names: &[&str]| vec![names.iter().map(|n| n.as_bytes().to_vec()).collect()];
    // The three are a series of their own too: which of the two is offered is the app's to say.
    let found = series::proposals(&view, &own(&["/s/1.pdf", "/s/2.pdf"]));
    assert_eq!(found.len(), 2);
    assert_eq!(found[0].into, Some(0));
    assert_eq!(paths(&found[0]), ["/s/3.pdf", "/s/4.pdf", "/s/5.pdf"]);
    // One file says too little of a collection, and two candidates are too few.
    assert!(series::proposals(&view, &own(&["/s/1.pdf"])).iter().all(|p| p.into.is_none()));
    assert!(series::proposals(&view, &own(&["/s/1.pdf", "/s/2.pdf", "/s/3.pdf"]))
        .iter().all(|p| p.into.is_none()));
    std::fs::remove_dir_all(dir).unwrap();
}
