//! Engine-only timings. Prints counts and microseconds, never filenames.
use blitz_core::{index, list_dir, packed, packed::Reader, Index};
use std::hint::black_box;
use std::sync::atomic::AtomicBool;
use std::time::Instant;

fn measure<T>(label: &str, runs: usize, mut run: impl FnMut() -> T, count: impl Fn(&T) -> i64) {
    let mut times = Vec::new();
    let mut last = 0;
    for _ in 0..runs.max(1) {
        let start = Instant::now();
        let value = black_box(run());
        times.push(start.elapsed().as_micros());
        last = count(&value);
    }
    let first = times[0];
    times.sort_unstable();
    let at = |p: usize| times[(times.len() - 1) * p / 100];
    println!(
        "{label}: count={last} runs={} first={first} min={} median={} p95={} max={} us",
        times.len(), at(0), at(50), at(95), at(100)
    );
}

fn packed_count(list: &Vec<u8>) -> i64 {
    Reader::new(list).map_or_else(
        || i32::from_le_bytes(list[..4].try_into().unwrap_or([255; 4])) as i64,
        |r| r.count() as i64,
    )
}

/// `count` empty files in folders of a hundred, made once.
fn made_tree(root: &str, count: usize) {
    for n in 0..count {
        let folder = format!("{root}/folder{}", n / 100);
        if n % 100 == 0 {
            std::fs::create_dir_all(&folder).expect("folder");
        }
        let file = format!("{folder}/file {n}.jpg");
        if std::fs::metadata(&file).is_err() {
            std::fs::write(&file, b"").expect("file");
        }
    }
}

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let arg = |i: usize| args.get(i).map_or("", String::as_str);
    let num = |i: usize, default: usize| arg(i).parse().unwrap_or(default);
    let live = AtomicBool::new(false);
    match arg(0) {
        "list" => measure("list", num(2, 30), || list_dir(arg(1).as_bytes(), true), packed_count),
        "index" => {
            let (root, cache) = (arg(1).as_bytes(), arg(2).as_bytes());
            let threads = num(3, 8);
            let size = |r: &Result<Index, i32>| r.as_ref().map_or_else(|e| -*e as i64, |i| i.len() as i64);
            measure("walk", num(4, 5), || Index::build(root, threads), size);
            let saved = Index::build(root, threads).and_then(|i| i.save(cache));
            println!("save: {saved:?}");
            measure("load", 10, || Index::load(cache, root), size);
        }
        "refresh" => {
            let (root, cache) = (arg(1).as_bytes(), arg(2).as_bytes());
            made_tree(arg(1), num(3, 100_000));
            let mut current: Option<Index> = None;
            // As `indexRefresh` does it.
            let mut refresh = || {
                let i = Index::build(root, 8).expect("walk");
                let count = i.len();
                if !current.as_ref().is_some_and(|c| c.same(&i)) {
                    i.save(cache).expect("save");
                    current = Some(i);
                }
                count
            };
            measure("unchanged", num(4, 30), &mut refresh, |&n| n as i64);
            let extra = format!("{}/folder0/extra.pdf", arg(1));
            let mut there = false;
            let changed = || {
                there = !there;
                if there {
                    std::fs::write(&extra, b"x").expect("write");
                } else {
                    std::fs::remove_file(&extra).expect("remove");
                }
                refresh()
            };
            measure("one changed", num(4, 30), changed, |&n| n as i64);
            let _ = std::fs::remove_file(&extra);
        }
        "search" => match Index::load(arg(1).as_bytes(), arg(2).as_bytes()) {
            Ok(i) => measure("search", num(4, 100), || i.search(arg(3).as_bytes(), 200, &live), packed_count),
            Err(e) => println!("load failed: errno {e}"),
        },
        "synthetic" => {
            let i = index::synthetic(num(1, 500_000));
            println!("entries={}", i.len());
            measure("search", num(3, 100), || i.search(arg(2).as_bytes(), 200, &live), packed_count);
        }
        "similar" => {
            let i = index::synthetic(num(1, 100_000));
            println!("entries={}", i.len());
            let (all, none) = (index::Filter::default(), index::Extras::default());
            let similar = || i.similar(arg(2).as_bytes(), 200, &all, &none, 0, usize::MAX, &live);
            measure("similar", num(3, 100), || similar().paths, packed_count);
        }
        "browse" => {
            let (i, path) = index::synthetic_browse(num(1, 500_000), num(2, 10_000));
            println!("entries={}", i.len());
            let list = || i.list(&path, false).unwrap_or_else(|| packed::error(2));
            measure("browse", num(3, 100), list, packed_count);
        }
        _ => {
            eprintln!("usage: blitz_bench list <dir> [runs] | index <root> <cache> [threads] [runs]");
            eprintln!("       search <cache> <root> <query> [runs] | synthetic <count> <query> [runs]");
            eprintln!("       similar <count> <query> [runs]");
            eprintln!("       refresh <new-dir> <cache> [files] [runs]");
            eprintln!("       browse [count] [folder-size] [runs]");
            std::process::exit(2);
        }
    }
}
