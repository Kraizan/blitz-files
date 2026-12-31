//! The faults found in review of the first version, kept from coming back.
use blitz_core::index::{count_stated, search_stated, Bounds, Filter, Order, Part, Search, StatCache, TYPE_ARCHIVE, TYPE_APP, TYPE_AUDIO, TYPE_DOCUMENT, TYPE_FOLDER, TYPE_IMAGE, TYPE_PDF, TYPE_SHEET, TYPE_VIDEO};
use blitz_core::{folder_totals, list_dir, packed::Reader, sort_listing, Index};
use blitz_core::{FOLDERS_FIRST, FOLDER_SIZES, UNSORTED};
use std::os::unix::ffi::OsStrExt;
use std::sync::atomic::AtomicBool;

fn names(list: &[u8]) -> Vec<String> {
    let r = Reader::new(list).expect("valid list");
    (0..r.count()).map(|i| String::from_utf8_lossy(r.name(i).unwrap()).into_owned()).collect()
}

fn temp(tag: &str) -> std::path::PathBuf {
    let dir = std::env::temp_dir().join(format!("blitz-{tag}-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();
    dir
}

#[test]
fn folder_words_reach_files_and_survive_the_cache() {
    let root = temp("search");
    for file in ["Download/HDFC Bank/Statement_nov.pdf", "Download/HSBC/Statement_nov.pdf", "a/hdfc.txt"] {
        let path = root.join(file);
        std::fs::create_dir_all(path.parent().unwrap()).unwrap();
        std::fs::write(path, "x").unwrap();
    }
    let bytes = root.as_os_str().as_bytes();
    let built = Index::build(bytes, 4).unwrap();
    let cache = temp("cache").join("index");
    built.save(cache.as_os_str().as_bytes()).unwrap();
    let loaded = Index::load(cache.as_os_str().as_bytes(), bytes).unwrap();
    let live = AtomicBool::new(false);
    for index in [&built, &loaded] {
        assert_eq!(index.len(), 7);
        for query in ["hdfc bank statement", "STATEMENT hdfc", "download hdfc nov"] {
            let found = names(&index.search(query.as_bytes(), 10, &live));
            assert_eq!(found, [root.join("Download/HDFC Bank/Statement_nov.pdf").to_string_lossy()], "{query}");
        }
        assert_eq!(names(&index.search(b"nothing here", 10, &live)).len(), 0);
        assert_eq!(names(&index.search(b"statement", 1, &live)).len(), 1);
    }
    let data = std::fs::read(&cache).unwrap();
    for cut in 0..data.len() {
        std::fs::write(&cache, &data[..cut]).unwrap();
        assert!(Index::load(cache.as_os_str().as_bytes(), bytes).is_err());
    }
}

#[test]
fn listing_order_and_errors() {
    let root = temp("list");
    std::fs::create_dir(root.join("zeta")).unwrap();
    for file in ["file10", "File2", "file1", "file01", ".hidden", "Éa", "éb"] {
        std::fs::write(root.join(file), "").unwrap();
    }
    let bytes = root.as_os_str().as_bytes();
    assert_eq!(names(&list_dir(bytes, false)), ["zeta", "file01", "file1", "File2", "file10", "Éa", "éb"]);
    assert_eq!(names(&list_dir(bytes, true)).len(), 8);
    let missing = list_dir(b"/no/such/folder", false);
    assert_eq!(missing, (-libc::ENOENT).to_le_bytes());
}

#[test]
fn index_list_simple() {
    let root = temp("index_list_simple");
    std::fs::create_dir(root.join("sub")).unwrap();
    for file in ["a.txt", "b.txt"] {
        std::fs::write(root.join(file), "").unwrap();
    }
    std::fs::write(root.join("sub").join("c.txt"), "").unwrap();

    let bytes = root.as_os_str().as_bytes();
    let built = Index::build(bytes, 1).unwrap();

    // Test root
    let root_disk = list_dir(bytes, false);
    let root_index = built.list(bytes, false).expect("root should be in index");
    assert_eq!(root_disk, root_index, "Root mismatch");

    // Test sub
    let sub = [root.to_str().unwrap(), "/sub"].concat();
    let sub_bytes = sub.as_bytes();
    let sub_disk = list_dir(sub_bytes, false);
    let sub_index = built.list(sub_bytes, false).expect("sub should be in index");
    assert_eq!(sub_disk, sub_index, "Sub mismatch");
}

#[test]
fn index_list_matches_disk() {
    let root = temp("index_list");
    // Build a small tree with nested folders, hidden files, mixed case, numbers, and empty folder.
    std::fs::create_dir(root.join("empty")).unwrap();
    std::fs::create_dir(root.join("Sub Dir")).unwrap();
    std::fs::create_dir(root.join("Sub Dir/nested")).unwrap();
    for file in ["file10", "File2", ".hidden", "1_start", "2_another"] {
        std::fs::write(root.join(file), "").unwrap();
    }
    for file in ["nested.txt", ".secret"] {
        std::fs::write(root.join("Sub Dir").join(file), "").unwrap();
    }
    for file in ["deep.txt"] {
        std::fs::write(root.join("Sub Dir/nested").join(file), "").unwrap();
    }
    for dir in ["Android/data/app", "Android/obb", "Android/media"] {
        std::fs::create_dir_all(root.join(dir)).unwrap();
    }
    std::fs::write(root.join("Android/media/clip.mp4"), "").unwrap();

    let bytes = root.as_os_str().as_bytes();
    let built = Index::build(bytes, 2).unwrap();

    // Test all folders with both show_hidden settings.
    let test_folder = |path: &[u8], show_hidden: bool| {
        let disk = list_dir(path, show_hidden);
        let indexed = match built.list(path, show_hidden) {
            Some(list) => list,
            None => {
                panic!("list() returned None for path: {:?}", String::from_utf8_lossy(path));
            }
        };
        assert_eq!(disk, indexed, "Mismatch for {:?} show_hidden={}", String::from_utf8_lossy(path), show_hidden);
    };

    test_folder(bytes, false);
    test_folder(bytes, true);

    let sub_dir = [root.to_str().unwrap(), "/Sub Dir"].concat();
    let sub_bytes = sub_dir.as_bytes();
    test_folder(sub_bytes, false);
    test_folder(sub_bytes, true);

    let nested = [root.to_str().unwrap(), "/Sub Dir/nested"].concat();
    let nested_bytes = nested.as_bytes();
    test_folder(nested_bytes, false);
    test_folder(nested_bytes, true);

    let empty = [root.to_str().unwrap(), "/empty"].concat();
    let empty_bytes = empty.as_bytes();
    test_folder(empty_bytes, false);
    test_folder(empty_bytes, true);

    // Test None for missing paths.
    let missing = [root.to_str().unwrap(), "/no_such_folder"].concat();
    assert!(built.list(missing.as_bytes(), false).is_none());

    // Siblings that share the root's text, files, and empty components are not folders in it.
    let base = root.to_str().unwrap();
    for suffix in ["x", "Sub Dir", "x/Sub Dir", "/File2", "/Sub Dir/nested.txt", "/", "//Sub Dir", "/Sub Dir/"] {
        assert!(built.list(format!("{base}{suffix}").as_bytes(), false).is_none(), "{suffix}");
    }
    // The walk skips Android/data and Android/obb, so only storage can list Android.
    for suffix in ["/Android", "/Android/data", "/Android/obb"] {
        assert!(built.list(format!("{base}{suffix}").as_bytes(), false).is_none(), "{suffix}");
    }
    test_folder(format!("{base}/Android/media").as_bytes(), false);

    // Test after save and load.
    let cache = temp("cache_list").join("index");
    built.save(cache.as_os_str().as_bytes()).unwrap();
    let loaded = Index::load(cache.as_os_str().as_bytes(), bytes).unwrap();

    let test_folder_loaded = |path: &[u8], show_hidden: bool| {
        let disk = list_dir(path, show_hidden);
        let indexed = loaded.list(path, show_hidden).expect("list should return Some");
        assert_eq!(disk, indexed, "Mismatch (loaded) for {:?} show_hidden={}", String::from_utf8_lossy(path), show_hidden);
    };

    test_folder_loaded(bytes, false);
    test_folder_loaded(bytes, true);
    test_folder_loaded(sub_bytes, false);
    test_folder_loaded(sub_bytes, true);
    test_folder_loaded(nested_bytes, false);
    test_folder_loaded(empty_bytes, false);
    assert!(loaded.list(missing.as_bytes(), false).is_none());
}

#[test]
fn filtered_search_matches_reference() {
    let root = temp("filtered");
    for folder in ["Download", "DCIM/Camera", "WhatsApp/Media/Images", "Notes/report"] {
        std::fs::create_dir_all(root.join(folder)).unwrap();
        for i in 0..30 {
            let ext = ["jpg", "MP4", "mp3", "pdf", "apk", "bin", "xlsx", "txt"][i % 8];
            std::fs::write(root.join(folder).join(format!("report {i}.{ext}")), "").unwrap();
        }
    }
    let bytes = root.as_os_str().as_bytes();
    let index = Index::build(bytes, 4).unwrap();
    let live = AtomicBool::new(false);

    // Every third entry, in an order of its own, stands for the files a time filter gives.
    let everything = names_with_kind(&index.search(b"o", usize::MAX, &live))
        .into_iter()
        .chain(names_with_kind(&index.search(b"e", usize::MAX, &live)))
        .collect::<std::collections::BTreeMap<_, _>>();
    let mut times: Vec<&String> = everything.keys().step_by(3).collect();
    times.reverse();
    // Those files are recent, the newest first in the list's order; all others are old.
    let stamp = |path: &str, seconds: u64| {
        let time = std::time::UNIX_EPOCH + std::time::Duration::from_secs(seconds);
        std::fs::File::open(path).unwrap().set_modified(time).unwrap();
    };
    let mut left = vec![root.clone()];
    while let Some(folder) = left.pop() {
        for entry in std::fs::read_dir(folder).unwrap() {
            let entry = entry.unwrap().path();
            stamp(entry.to_str().unwrap(), 1_000);
            if entry.is_dir() {
                left.push(entry);
            }
        }
    }
    for (i, path) in times.iter().enumerate() {
        stamp(path, 1_000_000 - i as u64);
    }
    let bounds = Bounds { since: 500_000, ..Bounds::NONE };
    let stats = StatCache::new(&index);

    let path = |name: &str| root.join(name).to_string_lossy().into_owned();
    let sources = [path("Download"), path("WhatsApp/Media"), path("Missing")];
    let extensions: [(u32, &[&str]); 7] = [
        (TYPE_IMAGE, &["jpg"]),
        (TYPE_VIDEO, &["mp4"]),
        (TYPE_AUDIO, &["mp3"]),
        (TYPE_DOCUMENT, &["pdf", "xlsx", "txt"]),
        (TYPE_PDF, &["pdf"]),
        (TYPE_SHEET, &["xlsx"]),
        (TYPE_APP, &["apk"]),
    ];
    for types in [0, TYPE_IMAGE, TYPE_VIDEO | TYPE_DOCUMENT, TYPE_FOLDER, TYPE_APP | TYPE_AUDIO,
        TYPE_PDF, TYPE_SHEET, TYPE_IMAGE | TYPE_PDF, TYPE_PDF | TYPE_SHEET,
        TYPE_DOCUMENT | TYPE_PDF | TYPE_SHEET] {
        for chosen in [&sources[..0], &sources[..1], &sources[..2], &sources[2..]] {
            let keep = |path: &str, folder: bool| {
                let inside = chosen.is_empty()
                    || chosen.iter().any(|s| path.starts_with(&format!("{s}/")));
                let lower = path.to_lowercase();
                let typed = types == 0
                    || (folder && types & TYPE_FOLDER != 0)
                    || (!folder && extensions.iter().any(|(bit, list)| {
                        types & bit != 0 && list.iter().any(|e| lower.ends_with(&format!(".{e}")))
                    }));
                inside && typed
            };
            let wanted: Vec<&[u8]> = chosen.iter().map(|s| s.as_bytes()).collect();
            for timed in [false, true] {
                let filter = Filter { types, sources: &wanted, stated: timed.then_some((&bounds, &stats)) };
                for limit in [1, 7, 500] {
                    for query in ["report", "report 1", "download report", "zzz"] {
                        // Unfiltered and unlimited, then filtered, then cut to the limit.
                        let all = index.search(query.as_bytes(), usize::MAX, &live);
                        let reference: Vec<String> = names_with_kind(&all)
                            .into_iter()
                            .filter(|(p, folder)| keep(p, *folder) && (!timed || times.contains(&p)))
                            .map(|(p, _)| p)
                            .take(limit)
                            .collect();
                        let found = names(&index.search_filtered(query.as_bytes(), limit, &filter, &live));
                        assert_eq!(found, reference, "{query} types={types} {chosen:?} {timed} {limit}");
                    }
                    if !timed {
                        continue;
                    }
                    let reference: Vec<String> = times
                        .iter()
                        .filter(|p| keep(p, everything[**p]))
                        // Without words, folders only when asked for.
                        .filter(|p| types != 0 || !everything[**p])
                        .map(|p| p.to_string())
                        .take(limit)
                        .collect();
                    let search = Search {
                        query: b" ", limit, types, sources: &wanted, bounds,
                        order: Order::Best, hidden: false,
                    };
                    let part = Part { index: &index, stats: &stats, skip: &[] };
                    let found = names(&search_stated(&[part], &search, &live));
                    assert_eq!(found, reference, "newest types={types} {chosen:?} {limit}");
                }
            }
        }
    }
}

fn names_with_kind(list: &[u8]) -> Vec<(String, bool)> {
    let r = Reader::new(list).expect("valid list");
    names(list).into_iter().enumerate().map(|(i, n)| (n, r.kind(i) == Some(1))).collect()
}

#[test]
fn sort_orders_keep_name_order_for_ties() {
    let entries: [(&str, u8, i64, i64); 7] = [
        ("a dir", 1, 4096, 30),
        ("b dir", 1, 8192, 30),
        ("a.txt", 0, 5, 20),
        ("b.JPG", 0, 5, 10),
        ("c", 0, 9, 20),
        ("d.jpg", 0, 1, 20),
        ("e.txt", 0, -1, -1),
    ];
    let listing = blitz_core::packed::pack(entries.iter().map(|e| (e.0.as_bytes(), e.1)));
    let order = |by, descending: bool| {
        let mut stats: Vec<i64> = entries.iter().flat_map(|e| [e.2, e.3]).collect();
        let sorted = names(&sort_listing(&listing, by, descending, FOLDERS_FIRST, &mut stats));
        // The stats move with their entries.
        for (name, pair) in sorted.iter().zip(stats.chunks(2)) {
            let entry = entries.iter().find(|e| e.0 == name).unwrap();
            assert_eq!(pair, [entry.2, entry.3], "{name}");
        }
        sorted.join(",")
    };
    assert_eq!(order(0, true), "b dir,a dir,e.txt,d.jpg,c,b.JPG,a.txt");
    assert_eq!(order(1, false), "a dir,b dir,e.txt,b.JPG,a.txt,c,d.jpg");
    assert_eq!(order(1, true), "a dir,b dir,a.txt,c,d.jpg,b.JPG,e.txt");
    assert_eq!(order(2, false), "a dir,b dir,e.txt,d.jpg,a.txt,b.JPG,c");
    assert_eq!(order(2, true), "a dir,b dir,c,a.txt,b.JPG,d.jpg,e.txt");
    assert_eq!(order(3, false), "a dir,b dir,c,b.JPG,d.jpg,a.txt,e.txt");
    assert_eq!(order(3, true), "a dir,b dir,a.txt,e.txt,b.JPG,d.jpg,c");
}

#[test]
fn the_recycle_bin_is_not_indexed_so_it_cannot_use_up_a_search_limit() {
    let root = temp("bin");
    let bin = root.join(".Blitz-Recycle-Bin/files");
    std::fs::create_dir_all(&bin).unwrap();
    for i in 0..300 {
        std::fs::write(bin.join(format!("report{i}.txt")), "x").unwrap();
    }
    // Only the one at the root is the bin.
    let inner = root.join("Download/.blitz-recycle-bin");
    std::fs::create_dir_all(&inner).unwrap();
    std::fs::write(inner.join("report-kept-inner.txt"), "x").unwrap();
    std::fs::write(root.join("Download/report-kept.txt"), "x").unwrap();
    let bytes = root.as_os_str().as_bytes();
    let index = Index::build(bytes, 4).unwrap();
    let live = AtomicBool::new(false);
    let found = names(&index.search(b"report", 200, &live));
    assert_eq!(found.len(), 2, "{found:?}");
    assert!(found.iter().all(|path| path.contains("report-kept")));
    assert_eq!(names(&index.list(bytes, true).unwrap()), ["Download"]);
    std::fs::remove_dir_all(&root).unwrap();
}

#[test]
fn folders_first_or_mixed_in_every_order() {
    // (name, folder, size or total, time)
    let entries: [(&str, u8, i64, i64); 5] =
        [("b", 1, 70, 5), ("d", 1, 1, 40), ("a.txt", 0, 50, 30), ("c.jpg", 0, 60, 20), ("e.doc", 0, 2, 10)];
    let listing = blitz_core::packed::pack(entries.iter().map(|e| (e.0.as_bytes(), e.1)));
    let order = |by, descending, flags| {
        let mut stats: Vec<i64> = entries.iter().flat_map(|e| [e.2, e.3]).collect();
        let sorted = names(&sort_listing(&listing, by, descending, flags, &mut stats));
        for (name, pair) in sorted.iter().zip(stats.chunks(2)) {
            let entry = entries.iter().find(|e| e.0 == name).unwrap();
            assert_eq!(pair, [entry.2, entry.3], "{name}");
        }
        sorted.join(",")
    };
    let first = FOLDERS_FIRST | FOLDER_SIZES;
    let mixed = FOLDER_SIZES;
    assert_eq!(order(0, false, first), "b,d,a.txt,c.jpg,e.doc");
    assert_eq!(order(0, false, mixed), "a.txt,b,c.jpg,d,e.doc");
    assert_eq!(order(0, true, first), "d,b,e.doc,c.jpg,a.txt");
    assert_eq!(order(0, true, mixed), "e.doc,d,c.jpg,b,a.txt");
    assert_eq!(order(1, false, first), "b,d,e.doc,c.jpg,a.txt");
    assert_eq!(order(1, false, mixed), "b,e.doc,c.jpg,a.txt,d");
    assert_eq!(order(1, true, mixed), "d,a.txt,c.jpg,e.doc,b");
    // Folders by their totals.
    assert_eq!(order(2, false, first), "d,b,e.doc,a.txt,c.jpg");
    assert_eq!(order(2, true, first), "b,d,c.jpg,a.txt,e.doc");
    assert_eq!(order(2, false, mixed), "d,e.doc,a.txt,c.jpg,b");
    assert_eq!(order(2, true, mixed), "b,c.jpg,a.txt,e.doc,d");
    // Until the totals are in, folders stay first and by name.
    assert_eq!(order(2, true, 0), "b,d,c.jpg,a.txt,e.doc");
    // By type, folders have none.
    assert_eq!(order(3, false, first), "b,d,e.doc,c.jpg,a.txt");
    assert_eq!(order(3, false, mixed), "b,d,e.doc,c.jpg,a.txt");
    assert_eq!(order(3, true, mixed), "a.txt,c.jpg,e.doc,b,d");
}

#[test]
fn full_paths_sort_by_their_names() {
    let paths = ["/z/b10.txt", "/a/B2.txt", "/m/a.zip"];
    let listing = blitz_core::packed::pack(paths.iter().map(|p| (p.as_bytes(), 0)));
    let order = |by| names(&sort_listing(&listing, by, false, UNSORTED, &mut [])).join(",");
    assert_eq!(order(0), "/m/a.zip,/a/B2.txt,/z/b10.txt");
    assert_eq!(order(3), "/a/B2.txt,/z/b10.txt,/m/a.zip");
}

#[test]
fn sizes_and_times_are_read_from_storage() {
    let root = temp("stated");
    std::fs::create_dir_all(root.join("Download/.hidden")).unwrap();
    let file = |name: &str, size: usize, time: u64| {
        std::fs::write(root.join(name), vec![0u8; size]).unwrap();
        let at = std::time::UNIX_EPOCH + std::time::Duration::from_secs(time);
        std::fs::File::open(root.join(name)).unwrap().set_modified(at).unwrap();
    };
    file("Download/small.zip", 10, 300);
    file("Download/large.bin", 3000, 100);
    file("Download/.hidden/h.zip", 500, 400);
    file("middle.zip", 200, 200);
    let index = Index::build(root.as_os_str().as_bytes(), 2).unwrap();
    let stats = StatCache::new(&index);
    let live = AtomicBool::new(false);
    let found = |query: &str, types, bounds, order, hidden, limit| {
        let search = Search {
            query: query.as_bytes(), limit, types, sources: &[], bounds, order, hidden,
        };
        let part = Part { index: &index, stats: &stats, skip: &[] };
        names(&search_stated(&[part], &search, &live))
            .iter()
            .map(|p| p.rsplit('/').next().unwrap().to_string())
            .collect::<Vec<_>>()
            .join(",")
    };
    let none = Bounds::NONE;
    let over = Bounds { least: 200, ..none };
    let between = Bounds { least: 10, most: 500, ..none };
    assert_eq!(found("", TYPE_ARCHIVE, none, Order::Best, false, 9), "small.zip,middle.zip");
    assert_eq!(found("", TYPE_ARCHIVE, none, Order::Best, true, 9), "h.zip,small.zip,middle.zip");
    assert_eq!(found("zip", 0, none, Order::Largest, false, 2), "h.zip,middle.zip");
    assert_eq!(found("zip", 0, none, Order::Newest, false, 9), "h.zip,small.zip,middle.zip");
    assert_eq!(found("", 0, over, Order::Largest, false, 9), "large.bin,middle.zip");
    assert_eq!(found("", 0, between, Order::Largest, false, 9), "middle.zip,small.zip");
    let early = Bounds { since: 100, until: 300, ..none };
    assert_eq!(found("", 0, early, Order::Newest, false, 9), "middle.zip,large.bin");
    // Without words a filter lists files; folders only when asked for.
    let ever = Bounds { since: 1, ..none };
    assert_eq!(found("", 0, ever, Order::Newest, false, 9), "small.zip,middle.zip,large.bin");
    assert_eq!(found("", TYPE_FOLDER, ever, Order::Newest, false, 9), "Download");
    // Best match keeps the search's own order.
    assert_eq!(found("l", 0, Bounds { most: 5000, ..none }, Order::Best, false, 9),
        "large.bin,small.zip,middle.zip");
    let count = |query: &str, types, bounds, hidden| {
        let search = Search {
            query: query.as_bytes(), limit: 1, types, sources: &[], bounds, order: Order::Best, hidden,
        };
        count_stated(&[Part { index: &index, stats: &stats, skip: &[] }], &search, &live)
    };
    // The whole number, whatever the limit; with a size there is no telling without reading.
    assert_eq!(count("zip", 0, none, false), Some(3));
    assert_eq!(count("", TYPE_ARCHIVE, none, false), Some(2));
    assert_eq!(count("", TYPE_ARCHIVE, none, true), Some(3));
    assert_eq!(count("zip", 0, over, false), None);
    assert_eq!(count("", 0, none, false), Some(3));
    assert_eq!(count("", TYPE_FOLDER, none, false), Some(1));
    live.store(true, std::sync::atomic::Ordering::Relaxed);
    assert_eq!(found("zip", 0, over, Order::Best, false, 9), "");
    std::fs::remove_dir_all(&root).unwrap();
}

#[test]
fn folder_totals_add_up_all_the_way_down_and_follow_no_link() {
    let root = temp("totals");
    let file = |name: &str, size: usize| {
        std::fs::create_dir_all(root.join(name).parent().unwrap()).unwrap();
        std::fs::write(root.join(name), vec![0u8; size]).unwrap();
    };
    file("a/one", 1);
    file("a/b/c/two", 20);
    file("a/.dot/three", 300);
    file("a/.four", 4000);
    file("z/five", 50);
    std::fs::create_dir_all(root.join("empty")).unwrap();
    std::os::unix::fs::symlink(root.join("z"), root.join("a/link")).unwrap();
    let dir = root.as_os_str().as_bytes();
    let names: [&[u8]; 4] = [b"a", b"z", b"empty", b"gone"];
    let live = AtomicBool::new(false);
    assert_eq!(folder_totals(dir, &names, false, &live), [21, 50, 0, 0]);
    assert_eq!(folder_totals(dir, &names, true, &live), [4321, 50, 0, 0]);
    assert_eq!(folder_totals(dir, &[], true, &live), [0i64; 0]);
    let cancelled = AtomicBool::new(true);
    assert_eq!(folder_totals(dir, &names, true, &cancelled), [-1; 4]);
    std::fs::remove_dir_all(&root).unwrap();
}

/// What a refresh asks after a walk: whether anything changed by name since the last.
#[test]
fn a_walk_tells_outside_changes_by_name() {
    let dir = std::env::temp_dir().join(format!("blitz-same-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(dir.join("in")).unwrap();
    std::fs::write(dir.join("in/a"), b"a").unwrap();
    let walk = || blitz_core::Index::build(dir.to_str().unwrap().as_bytes(), 2).unwrap();
    let first = walk();
    assert!(first.same(&walk()));
    std::fs::write(dir.join("in/a"), b"longer").unwrap();
    assert!(first.same(&walk()), "contents aren't indexed");
    std::fs::write(dir.join("in/b"), b"").unwrap();
    let added = walk();
    assert!(!first.same(&added));
    std::fs::rename(dir.join("in/b"), dir.join("in/c")).unwrap();
    assert!(!added.same(&walk()));
    std::fs::rename(dir.join("in/c"), dir.join("c")).unwrap();
    let moved = walk();
    std::fs::rename(dir.join("c"), dir.join("in/c")).unwrap();
    assert!(!moved.same(&walk()));
    std::fs::remove_dir_all(dir).unwrap();
}
