//! Times search inside documents, the finding of likenesses, and titles on
//! made-up collections.
//!
//!     cargo run --release -p blitz-core --bin docs_bench -- [documents] [runs]

#[path = "../../tests/made_up/mod.rs"]
mod made_up;

use blitz_core::docs::alike::similar;
use blitz_core::docs::search::{search, Query, ORDER_BEST};
use blitz_core::docs::Store;
use std::sync::atomic::AtomicBool;
use std::time::Instant;

fn median_and_p95(mut times: Vec<u128>) -> (u128, u128) {
    times.sort_unstable();
    (times[times.len() / 2], times[times.len() * 95 / 100])
}

/// `DocumentLimits.BATCH`.
const WRITE_BATCH: usize = 8;

/// Times taking `more` documents into an index of `count`.
fn adding(count: usize, more: usize, runs: usize) {
    let docs = made_up::many(count + more, 5);
    let dir = made_up::temporary(&format!("adding-{count}"));
    let mut times = Vec::new();
    for _ in 0..runs {
        let mut store = made_up::store(&dir, &docs[..count], 500);
        store.sync(docs.iter().map(made_up::found).collect(), &Default::default(), true).unwrap();
        let readings: Vec<_> = docs[count..].iter().map(made_up::reading).collect();
        let started = Instant::now();
        // In batches, as `Indexer` writes them.
        let mut readings = readings.into_iter().peekable();
        while readings.peek().is_some() {
            store.add(readings.by_ref().take(WRITE_BATCH).collect()).unwrap();
        }
        times.push(started.elapsed().as_millis());
    }
    let (median, p95) = median_and_p95(times);
    println!("adding {more} to {count}: {median} / {p95} ms");
    let _ = std::fs::remove_dir_all(dir);
}

fn main() {
    let mut args = std::env::args().skip(1).map(|a| a.parse::<usize>().unwrap_or(0));
    let count = args.next().unwrap_or(1000);
    let runs = args.next().unwrap_or(40).max(1);
    if let Some(more) = args.next().filter(|&n| n > 0) {
        return adding(count, more, runs.min(5));
    }
    let docs = made_up::many(count, 5);
    let dir = made_up::temporary(&format!("bench-{count}"));
    let started = Instant::now();
    // In batches, as reading adds them.
    drop(made_up::store(&dir, &docs, 10));
    println!("{count} documents, built in batches of 10: {} ms", started.elapsed().as_millis());

    let mut opening = Vec::new();
    for _ in 0..runs {
        let started = Instant::now();
        std::hint::black_box(Store::open(dir.as_os_str().as_encoded_bytes()));
        opening.push(started.elapsed().as_micros());
    }
    let store = Store::open(dir.as_os_str().as_encoded_bytes());
    let view = store.view();
    let stats = view.stats();
    let words: usize = docs.iter()
        .map(|d| {
            let mut set = std::collections::HashSet::new();
            d.pages.iter().for_each(|p| {
                blitz_core::docs::words::of_text(p, |w| { set.insert(w.to_string()); })
            });
            set.len()
        })
        .sum();
    let (median, p95) = median_and_p95(opening);
    println!("index {} kB, {} bytes per document of {} words on average; open {median}/{p95} us",
        stats.bytes / 1024, stats.bytes / count, words / count);

    // A common word, rare words from one document, two words, a prefix, a typo, nothing.
    let rare: Vec<&str> = docs[count / 2].pages[0].split(' ').filter(|w| w.len() > 6).take(2).collect();
    let typo = rare[0].chars().enumerate().filter(|(i, _)| *i != 3).map(|(_, c)| c).collect::<String>();
    let queries = ["the", "th", rare[0], &format!("the total {}", rare[1]), &rare[0][..4], &typo,
        "zzzzqqqq", "of the and to in"];
    for text in queries {
        let query = Query { text, order: ORDER_BEST, bounds: None, limit: 50 };
        let cancel = AtomicBool::new(false);
        let mut times = Vec::new();
        let mut hits = 0;
        for _ in 0..runs {
            let started = Instant::now();
            hits = std::hint::black_box(search(&view, &query, &cancel)).len();
            times.push(started.elapsed().as_micros());
        }
        let (median, p95) = median_and_p95(times);
        println!("search {text:<22} {median:>6} / {p95:<6} us  ({hits} hits)");
    }

    let cancel = AtomicBool::new(false);
    let mut times = Vec::new();
    let mut matched = 0;
    for run in 0..runs {
        // A document of a series and a one-off in turn.
        let asked = made_up::found(&docs[(run * 3 + run % 2) * 7 % docs.len()]).path;
        let started = Instant::now();
        matched += std::hint::black_box(similar(&view, &asked, 30, &cancel)).len();
        times.push(started.elapsed().as_micros());
    }
    let (median, p95) = median_and_p95(times);
    println!("similar {median} / {p95} us  ({} found on average)", matched / runs);

    let paths: Vec<Vec<u8>> = docs.iter().take(20).map(|d| made_up::found(d).path).collect();
    let started = Instant::now();
    std::hint::black_box(view.title(&paths[0]));
    let first = started.elapsed().as_micros();
    let started = Instant::now();
    for path in &paths {
        std::hint::black_box(view.title(path));
    }
    println!("titles: first {first} us, then 20 rows in {} us", started.elapsed().as_micros());
    let _ = std::fs::remove_dir_all(dir);
}
