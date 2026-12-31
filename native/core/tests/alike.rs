//! The documents like one, on made-up letters and bills.

use blitz_core::docs::alike::similar;
use blitz_core::docs::{Found, Reading, Store, EMPTY, READ};
use std::collections::HashSet;
use std::sync::atomic::AtomicBool;

/// Name, size, text and title.
type Paper = (&'static str, u64, &'static str, &'static str);

const PAPERS: &[Paper] = &[
    ("water1.pdf", 10, "water supply meter reading kilolitre tariff sewer 111", "Water Bill"),
    ("water2.pdf", 11, "water supply meter reading kilolitre tariff sewer 222", "Water Bill"),
    ("water3.pdf", 12, "water supply meter reading arrears rebate", ""),
    ("water1 (1).pdf", 10, "water supply meter reading kilolitre tariff sewer 111", "Water Bill"),
    // Little in common with the first, but under its title.
    ("new tank.pdf", 13, "water supply plumber valve overflow ladder brick hose clamp", "WATER BILL"),
    ("lease.pdf", 14, "tenant landlord premises deposit lease monthly clause", "Rent Agreement"),
    ("lease2.pdf", 15, "tenant landlord premises deposit lease notice", "Rent Agreement"),
    ("recipe.pdf", 16, "flour butter sugar oven whisk bake", ""),
    ("poem.pdf", 17, "river moon lantern orchard sparrow", ""),
    ("ticket.pdf", 18, "platform coach berth departure arrival", ""),
    ("scan.pdf", 19, "", ""),
];

fn index(name: &str, papers: &[Paper]) -> (Store, std::path::PathBuf) {
    let dir = std::env::temp_dir().join(format!("blitz-alike-{name}-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&dir);
    let mut store = Store::open(dir.as_os_str().as_encoded_bytes());
    let found = papers.iter()
        .map(|p| Found { path: format!("/s/{}", p.0).into_bytes(), size: p.1, mtime: 100 })
        .collect();
    store.sync(found, &HashSet::new(), true).unwrap();
    // One at a time, so that the words are over several segments.
    for &(name, size, text, title) in papers {
        store.add(vec![Reading {
            path: format!("/s/{name}").into_bytes(), size, mtime: 100,
            status: if text.is_empty() { EMPTY } else { READ },
            pages: vec![text.to_string()], title: Some(title.to_string()),
        }]).unwrap();
    }
    (store, dir)
}

fn like(store: &Store, name: &str, limit: usize) -> Vec<(String, bool)> {
    let view = store.view();
    similar(&view, format!("/s/{name}").as_bytes(), limit, &AtomicBool::new(false)).iter()
        .map(|a| (String::from_utf8_lossy(a.doc.name()).into_owned(), a.copy))
        .collect()
}

fn names(found: &[(String, bool)]) -> Vec<&str> {
    found.iter().map(|f| f.0.as_str()).collect()
}

#[test]
fn copies_come_first_then_the_likest() {
    let (store, dir) = index("order", PAPERS);
    let found = like(&store, "water1.pdf", 9);
    assert_eq!(names(&found), ["water1 (1).pdf", "water2.pdf", "water3.pdf", "new tank.pdf"]);
    assert_eq!(found.iter().map(|f| f.1).collect::<Vec<_>>(), [true, false, false, false]);
    assert_eq!(names(&like(&store, "water1.pdf", 2)), ["water1 (1).pdf", "water2.pdf"]);
    // A copy of another is listed once.
    assert_eq!(like(&store, "water2.pdf", 9).iter().filter(|f| f.0.starts_with("water1")).count(), 1);
    assert_eq!(names(&like(&store, "lease.pdf", 9)), ["lease2.pdf"]);

    let view = store.view();
    let all = similar(&view, b"/s/water1.pdf", 9, &AtomicBool::new(false));
    assert!(all[1].likeness > all[2].likeness && all[2].likeness >= 0.2);
    assert!(all[3].likeness < 0.2, "the title counted: {}", all[3].likeness);
    drop(store);
    std::fs::remove_dir_all(dir).unwrap();
}

#[test]
fn nothing_is_like_a_scan_or_an_unknown_file_and_a_cancelled_look_gives_nothing() {
    let (store, dir) = index("none", PAPERS);
    assert!(like(&store, "scan.pdf", 9).is_empty());
    assert!(like(&store, "missing.pdf", 9).is_empty());
    assert!(like(&store, "poem.pdf", 9).is_empty());
    let view = store.view();
    assert!(similar(&view, b"/s/water1.pdf", 9, &AtomicBool::new(true)).is_empty());
    drop(store);
    std::fs::remove_dir_all(dir).unwrap();
}
