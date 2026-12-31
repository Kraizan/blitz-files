//! Merging folders: what is at the destination stays or goes to the bin, never anything else,
//! and a move takes away only what has arrived.

mod common;

use blitz_ops::{Conflict, Ops, Outcome, Progress, SkipReason};
use common::*;
use std::fs;
use std::os::unix::fs::symlink;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering::SeqCst};

const MODES: [Conflict; 3] = [Conflict::MergeSkip, Conflict::MergeKeepBoth, Conflict::MergeReplace];

fn merge_with(
    ops: &Ops, moving: bool, sources: &[&Path], dest: &Path, mode: Conflict, cancel: &AtomicBool,
    progress: impl FnMut(Progress),
) -> Vec<Outcome> {
    let sources: Vec<&[u8]> = sources.iter().map(|s| b(s)).collect();
    ops.merge(ops, moving, &sources, b(dest), mode, progress, cancel)
}

fn merge(ops: &Ops, moving: bool, sources: &[&Path], dest: &Path, mode: Conflict) -> Vec<Outcome> {
    merge_with(ops, moving, sources, dest, mode, &AtomicBool::new(false), |_| {})
}

/// Every file below `dir` with its contents, and every folder with a '/', hidden ones too.
fn tree(dir: &Path) -> Vec<(String, String)> {
    fn walk(dir: &Path, under: &Path, out: &mut Vec<(String, String)>) {
        for entry in fs::read_dir(dir).unwrap() {
            let path = entry.unwrap().path();
            let name = path.strip_prefix(under).unwrap().to_string_lossy().into_owned();
            let meta = fs::symlink_metadata(&path).unwrap();
            if meta.is_dir() {
                out.push((name + "/", String::new()));
                walk(&path, under, out);
            } else if meta.is_symlink() {
                out.push((name, format!("-> {}", fs::read_link(&path).unwrap().display())));
            } else {
                out.push((name, String::from_utf8_lossy(&read(&path)).into_owned()));
            }
        }
    }
    let mut out = Vec::new();
    walk(dir, dir, &mut out);
    out.sort();
    out
}

fn expect(dir: &Path, want: &[(&str, &str)]) {
    let mut want: Vec<(String, String)> =
        want.iter().map(|(a, c)| (a.to_string(), c.to_string())).collect();
    want.sort();
    assert_eq!(tree(dir), want);
}

/// src/a and dst/a, with a clash at two depths and something of its own on each side.
fn two(t: &Temp) -> (PathBuf, PathBuf) {
    t.file("src/a/same.txt", b"new");
    t.file("src/a/mine.txt", b"mine");
    t.file("src/a/sub/deep.txt", b"new deep");
    t.file("src/a/sub/more.txt", b"more");
    t.file("src/a/only/x", b"x");
    t.file("dst/a/same.txt", b"old");
    t.file("dst/a/theirs.txt", b"theirs");
    t.file("dst/a/sub/deep.txt", b"old deep");
    (t.path("src/a"), t.path("dst"))
}

fn binned(ops: &Ops) -> Vec<String> {
    let mut all: Vec<String> = ops
        .list_trash()
        .unwrap()
        .iter()
        .map(|item| String::from_utf8_lossy(&read(&p(&item.stored_at))).into_owned())
        .collect();
    all.sort();
    all
}

#[test]
fn every_mode_copies_and_moves_and_keeps_what_was_there() {
    for moving in [false, true] {
        for mode in MODES {
            let t = Temp::new();
            let ops = t.ops();
            let (a, dst) = two(&t);
            let before = tree(&a);
            let out = merge(&ops, moving, &[&a], &dst, mode);
            let arrived = dst.join("a");
            let mut want = vec![
                ("mine.txt", "mine"), ("only/", ""), ("only/x", "x"), ("sub/", ""),
                ("sub/more.txt", "more"), ("theirs.txt", "theirs"),
            ];
            match mode {
                Conflict::MergeSkip => {
                    want.extend([("same.txt", "old"), ("sub/deep.txt", "old deep")]);
                    let Outcome::Partial { path, skipped } = &out[0] else { panic!("{out:?}") };
                    assert_eq!(p(path), arrived);
                    let mut left: Vec<_> = skipped.iter().map(|s| (p(&s.0), s.1)).collect();
                    left.sort_by(|a, b| a.0.cmp(&b.0));
                    assert_eq!(left, [
                        (a.join("same.txt"), SkipReason::Exists),
                        (a.join("sub/deep.txt"), SkipReason::Exists),
                    ]);
                    assert!(binned(&ops).is_empty());
                }
                Conflict::MergeKeepBoth => {
                    want.extend([
                        ("same.txt", "old"), ("same (1).txt", "new"),
                        ("sub/deep.txt", "old deep"), ("sub/deep (1).txt", "new deep"),
                    ]);
                    assert_eq!(done(&out[0]), arrived);
                    assert!(binned(&ops).is_empty());
                }
                _ => {
                    want.extend([("same.txt", "new"), ("sub/deep.txt", "new deep")]);
                    assert_eq!(done(&out[0]), arrived);
                    assert_eq!(binned(&ops), ["old", "old deep"]);
                }
            }
            expect(&arrived, &want);
            match (moving, mode) {
                (false, _) => assert_eq!(tree(&a), before),
                // What was left behind stays, in its folders; emptied ones go.
                (true, Conflict::MergeSkip) => expect(&a, &[
                    ("same.txt", "new"), ("sub/", ""), ("sub/deep.txt", "new deep"),
                ]),
                (true, _) => assert!(!exists(&a)),
            }
        }
    }
}

#[test]
fn a_file_against_a_folder_of_its_name_is_never_replaced() {
    for moving in [false, true] {
        for mode in MODES {
            let t = Temp::new();
            let ops = t.ops();
            t.file("src/a/one", b"a file");
            t.file("src/a/two/inner", b"a folder");
            t.file("dst/a/one/kept", b"there");
            t.file("dst/a/two", b"there too");
            let (a, dst) = (t.path("src/a"), t.path("dst"));
            let out = merge(&ops, moving, &[&a], &dst, mode);
            assert!(binned(&ops).is_empty(), "{mode:?}");
            let mut want =
                vec![("one/", ""), ("one/kept", "there"), ("two", "there too")];
            if mode == Conflict::MergeSkip {
                assert_eq!(out, [Outcome::Skipped(SkipReason::Exists)]);
                assert_eq!(names(&a), ["one", "two"]);
            } else {
                done(&out[0]);
                want.extend([("one (1)", "a file"), ("two (1)/", ""), ("two (1)/inner", "a folder")]);
                assert_eq!(exists(&a), !moving);
            }
            expect(&dst.join("a"), &want);
        }
    }
}

#[test]
fn a_file_among_the_sources_that_meets_a_folder_keeps_both() {
    let t = Temp::new();
    let ops = t.ops();
    let file = t.file("src/a", b"file");
    t.file("dst/a/x", b"x");
    let out = merge(&ops, true, &[&file], &t.path("dst"), Conflict::MergeReplace);
    assert_eq!(done(&out[0]), t.path("dst/a (1)"));
    expect(&t.path("dst"), &[("a (1)", "file"), ("a/", ""), ("a/x", "x")]);
}

#[test]
fn files_and_folders_among_the_sources_each_get_their_own_outcome() {
    for moving in [false, true] {
        let t = Temp::new();
        let ops = t.ops();
        let folder = t.file("src/f/in", b"1").parent().unwrap().to_path_buf();
        let file = t.file("src/note", b"new");
        let fresh = t.file("src/fresh", b"2");
        let gone = t.path("src/gone");
        t.file("dst/f/old", b"0");
        t.file("dst/note", b"old");
        let dst = t.path("dst");
        let out = merge(&ops, moving, &[&folder, &gone, &file, &fresh], &dst, Conflict::MergeReplace);
        assert_eq!(done(&out[0]), t.path("dst/f"));
        assert_eq!(out[1], Outcome::Failed(libc::ENOENT));
        assert_eq!(done(&out[2]), t.path("dst/note"));
        assert_eq!(done(&out[3]), t.path("dst/fresh"));
        expect(&dst, &[("f/", ""), ("f/in", "1"), ("f/old", "0"), ("fresh", "2"), ("note", "new")]);
        assert_eq!(binned(&ops), ["old"]);
        assert_eq!(exists(&file), !moving);
    }
}

#[test]
fn links_are_never_followed() {
    for moving in [false, true] {
        for mode in MODES {
            let t = Temp::new();
            if !symlinks_work(&t) {
                return;
            }
            let ops = t.ops();
            fs::create_dir_all(t.base.join("outside")).unwrap();
            fs::write(t.base.join("outside/secret"), "secret").unwrap();
            t.file("src/a/dir/new", b"new");
            t.file("src/a/plain", b"plain");
            symlink(t.base.join("outside"), t.path("src/a/link")).unwrap();
            t.dir("dst/a");
            // A link where a folder or a file would go.
            symlink(t.base.join("outside"), t.path("dst/a/dir")).unwrap();
            symlink(t.base.join("outside/secret"), t.path("dst/a/plain")).unwrap();
            let (a, dst) = (t.path("src/a"), t.path("dst"));
            let out = merge(&ops, moving, &[&a], &dst, mode);
            assert_eq!(names(&t.base.join("outside")), ["secret"]);
            assert_eq!(read(&t.base.join("outside/secret")), b"secret");
            assert!(fs::symlink_metadata(t.path("dst/a/dir")).unwrap().is_symlink());
            assert!(fs::symlink_metadata(t.path("dst/a/plain")).unwrap().is_symlink());
            assert!(binned(&ops).is_empty(), "{mode:?}");
            if mode != Conflict::MergeSkip {
                assert_eq!(read(&t.path("dst/a/plain (1)")), b"plain");
                assert_eq!(read(&t.path("dst/a/dir (1)/new")), b"new");
            }
            // A move takes links along; a copy leaves them and says so.
            let link = fs::symlink_metadata(t.path("dst/a/link"));
            assert_eq!(link.is_ok_and(|m| m.is_symlink()), moving);
            if !moving {
                let Outcome::Partial { skipped, .. } = &out[0] else { panic!("{out:?}") };
                assert!(skipped.iter().any(|s| s.1 == SkipReason::Symlink));
            }
        }
    }
}

#[test]
fn a_folder_is_not_merged_into_itself_or_a_folder_that_holds_it() {
    for moving in [false, true] {
        let t = Temp::new();
        let ops = t.ops();
        t.file("x/x/x/file", b"1");
        let before = tree(&t.root);
        // Into its own inside, where a folder of its name is.
        let out = merge(&ops, moving, &[&t.path("x")], &t.path("x"), Conflict::MergeReplace);
        assert_eq!(out, [Outcome::Failed(libc::EINVAL)]);
        // Into the folder that holds the folder of its name that holds it.
        let out = merge(&ops, moving, &[&t.path("x/x")], &t.root, Conflict::MergeReplace);
        assert_eq!(out, [Outcome::Failed(libc::EINVAL)]);
        assert_eq!(tree(&t.root), before);
        // Where it already is.
        let out = merge(&ops, moving, &[&t.path("x/x")], &t.path("x"), Conflict::MergeReplace);
        assert_eq!(out, [Outcome::Skipped(SkipReason::SameItem)]);
        assert_eq!(tree(&t.root), before);
    }
}

#[test]
fn a_source_is_never_replaced_by_another_source() {
    for moving in [false, true] {
        let t = Temp::new();
        let ops = t.ops();
        t.file("other/a/f", b"incoming");
        t.file("dst/a/f", b"selected");
        let (folder, file) = (t.path("other/a"), t.path("dst/a/f"));
        merge(&ops, moving, &[&folder, &file], &t.path("dst"), Conflict::MergeReplace);
        assert!(binned(&ops).is_empty());
        assert_eq!(read(&t.path("dst/f")), b"selected");
        // The folder is merged while the selected file is still in it, so the incoming one
        // goes beside it.
        assert_eq!(read(&t.path("dst/a/f (1)")), b"incoming");
        assert_eq!(exists(&t.path("dst/a/f")), !moving);
    }
}

#[test]
fn two_sources_of_one_name_are_both_kept_or_merged() {
    for moving in [false, true] {
        let t = Temp::new();
        let ops = t.ops();
        t.file("one/n", b"first");
        t.file("two/n", b"second");
        t.file("one/d/a", b"a");
        t.file("two/d/b", b"b");
        t.dir("dst");
        let sources = [t.path("one/n"), t.path("two/n"), t.path("one/d"), t.path("two/d")];
        let sources: Vec<&Path> = sources.iter().map(PathBuf::as_path).collect();
        let out = merge(&ops, moving, &sources, &t.path("dst"), Conflict::MergeReplace);
        out.iter().for_each(|o| {
            done(o);
        });
        expect(&t.path("dst"), &[
            ("d/", ""), ("d/a", "a"), ("d/b", "b"), ("n", "first"), ("n (1)", "second"),
        ]);
    }
}

/// On storage that ignores case, a folder or file under another spelling is the same name.
#[test]
fn another_spelling_is_the_same_name_where_storage_says_so() {
    let t = Temp::new();
    t.file("probe", b"");
    if !exists(&t.path("PROBE")) {
        println!("SKIPPED: this storage tells letter case apart");
        return;
    }
    for moving in [false, true] {
        let t = Temp::new();
        let ops = t.ops();
        t.file("src/Photos/IMG.jpg", b"new");
        t.file("src/Photos/Été.txt", b"accent");
        t.file("dst/photos/img.JPG", b"old");
        let out = merge(&ops, moving, &[&t.path("src/Photos")], &t.path("dst"), Conflict::MergeReplace);
        assert_eq!(done(&out[0]), t.path("dst/photos"));
        assert_eq!(names(&t.path("dst")), ["photos"]);
        assert_eq!(read(&t.path("dst/photos/img.jpg")), b"new");
        assert_eq!(read(&t.path("dst/photos/Été.txt")), b"accent");
        assert_eq!(binned(&ops), ["old"]);
    }
}

#[test]
fn an_empty_folder_merged_is_done_and_a_moved_one_goes() {
    for moving in [false, true] {
        let t = Temp::new();
        let ops = t.ops();
        t.dir("src/a/empty");
        t.file("dst/a/empty/there", b"1");
        let out = merge(&ops, moving, &[&t.path("src/a")], &t.path("dst"), Conflict::MergeSkip);
        assert_eq!(done(&out[0]), t.path("dst/a"));
        expect(&t.path("dst/a"), &[("empty/", ""), ("empty/there", "1")]);
        assert_eq!(exists(&t.path("src/a")), !moving);
    }
}

#[test]
fn a_folder_that_cannot_be_read_is_listed_and_stays() {
    let t = Temp::new();
    if !modes_work(&t) {
        return;
    }
    for moving in [false, true] {
        let t = Temp::new();
        let ops = t.ops();
        t.file("src/a/shut/inner", b"1");
        t.file("src/a/open", b"2");
        t.file("dst/a/shut/there", b"3");
        mode(&t.path("src/a/shut"), 0o000);
        let out = merge(&ops, moving, &[&t.path("src/a")], &t.path("dst"), Conflict::MergeReplace);
        mode(&t.path("src/a/shut"), 0o755);
        let Outcome::Partial { skipped, .. } = &out[0] else { panic!("{out:?}") };
        assert_eq!(skipped.len(), 1);
        assert_eq!(skipped[0].1, SkipReason::Failed(libc::EACCES));
        assert_eq!(read(&t.path("src/a/shut/inner")), b"1");
        assert_eq!(read(&t.path("dst/a/open")), b"2");
    }
}

#[test]
fn cancel_stops_a_merge_and_leaves_each_file_on_one_side_or_both() {
    for moving in [false, true] {
        // Cancelled after the nth report of progress, for every n that there is.
        for stop_at in 0..40 {
            let t = Temp::new();
            let ops = t.ops();
            let (a, dst) = two(&t);
            let cancel = AtomicBool::new(false);
            let mut reports = 0;
            let out = merge_with(&ops, moving, &[&a], &dst, Conflict::MergeReplace, &cancel, |_| {
                if reports == stop_at {
                    cancel.store(true, SeqCst);
                }
                reports += 1;
            });
            let cancelled = match &out[0] {
                Outcome::Done(_) => false,
                Outcome::Skipped(SkipReason::Cancelled) => true,
                Outcome::Partial { skipped, .. } => {
                    assert!(skipped.iter().all(|s| s.1 == SkipReason::Cancelled), "{skipped:?}");
                    true
                }
                other => panic!("{other:?}"),
            };
            let all: Vec<String> =
                tree(&t.root).into_iter().map(|(_, contents)| contents).collect();
            for contents in ["new", "mine", "new deep", "more", "x", "old", "theirs", "old deep"] {
                assert!(all.iter().any(|c| c == contents), "{contents} is gone ({moving}, {stop_at})");
            }
            if !cancelled {
                break;
            }
        }
    }
}

#[test]
fn progress_counts_every_file_of_a_copy() {
    let t = Temp::new();
    let ops = t.ops();
    let (a, dst) = two(&t);
    let mut seen = Vec::new();
    merge_with(&ops, false, &[&a], &dst, Conflict::MergeSkip, &AtomicBool::new(false), |p| seen.push(p));
    let last = seen.last().unwrap();
    assert_eq!((last.files_done, last.files_total), (5, 5));
    assert_eq!(last.bytes_done, last.bytes_total);
    assert!(seen.windows(2).all(|w| w[0].files_done <= w[1].files_done));
}

#[test]
fn a_mode_that_does_not_merge_is_refused() {
    let t = Temp::new();
    let ops = t.ops();
    let (a, dst) = two(&t);
    let out = merge(&ops, false, &[&a], &dst, Conflict::Replace);
    assert_eq!(out, [Outcome::Failed(libc::EINVAL)]);
}

/// The way the app calls it.
#[test]
fn the_router_merges_and_puts_back() {
    let t = Temp::new();
    let router = blitz_ops::Router::new(std::sync::Arc::new(t.ops()), Vec::new(), ".bin");
    let (a, dst) = two(&t);
    let go = AtomicBool::new(false);
    let out = router.move_to(&[b(&a)], b(&dst), Conflict::MergeReplace, |_| {}, &go);
    assert_eq!(done(&out[0]), dst.join("a"));
    let file = dst.join("a/mine.txt");
    let stamp = router.stamp(b(&file));
    let now = p(&router.rename(b(&file), b"yours.txt").unwrap());
    assert_eq!(done(&router.put_back(b(&now), &stamp, b(&file))), file);
}
