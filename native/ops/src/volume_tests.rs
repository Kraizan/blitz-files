//! Moving between volumes: nothing is lost, whatever goes wrong on the way. The two volumes are
//! two folders, each with its own `Ops`, so that no rename goes between them.

use crate::faults::{self, Fault};
use crate::{Conflict, Ops, Outcome, SkipReason};
use std::fs;
use std::os::unix::ffi::OsStrExt;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering::SeqCst};
use std::sync::Arc;

struct Two {
    base: PathBuf,
    phone: PathBuf,
    card: PathBuf,
}

impl Two {
    fn new() -> Two {
        let base = std::env::temp_dir().join(format!("blitz-volumes-{}", crate::copy::unique()));
        let (phone, card) = (base.join("phone"), base.join("card"));
        fs::create_dir_all(&phone).unwrap();
        fs::create_dir_all(&card).unwrap();
        Two { base, phone, card }
    }
    fn phone(&self) -> Ops {
        Ops::new(b(&self.phone), b(&self.phone.join(".bin"))).unwrap()
    }
    fn card(&self) -> Ops {
        Ops::new(b(&self.card), b(&self.card.join(".bin"))).unwrap().removable(u64::MAX)
    }
    fn file(&self, rel: &str, data: &[u8]) -> PathBuf {
        let path = self.base.join(rel);
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(&path, data).unwrap();
        path
    }
    /// Every file under the card, hidden ones too, temporary names among them.
    fn on_card(&self) -> Vec<String> {
        fn walk(dir: &Path, under: &Path, out: &mut Vec<String>) {
            for entry in fs::read_dir(dir).unwrap() {
                let path = entry.unwrap().path();
                if path.is_dir() {
                    walk(&path, under, out);
                } else {
                    out.push(path.strip_prefix(under).unwrap().to_string_lossy().into_owned());
                }
            }
        }
        let mut out = Vec::new();
        walk(&self.card, &self.card, &mut out);
        out.sort();
        out
    }
    fn send(&self, sources: &[&Path], conflict: Conflict, cancel: &AtomicBool) -> Vec<Outcome> {
        let sources: Vec<&[u8]> = sources.iter().map(|p| b(p)).collect();
        self.card().move_from(&self.phone(), &sources, b(&self.card), conflict, |_| {}, cancel)
    }
}

impl Drop for Two {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.base);
    }
}

fn b(p: &Path) -> &[u8] {
    p.as_os_str().as_bytes()
}

fn read(path: &Path) -> Vec<u8> {
    fs::read(path).unwrap()
}

fn kept(outcome: &Outcome) -> bool {
    matches!(outcome, Outcome::Partial { skipped, .. } | Outcome::Unconfirmed { skipped, .. }
        if skipped.iter().any(|s| s.1 == SkipReason::Kept))
}

#[test]
fn a_move_copies_everything_then_removes_the_original() {
    let t = Two::new();
    let one = t.file("phone/one.txt", b"one");
    t.file("phone/trip/a", b"a");
    t.file("phone/trip/deep/b", b"bb");
    fs::create_dir_all(t.phone.join("trip/empty")).unwrap();
    let trip = t.phone.join("trip");
    let done = t.send(&[&one, &trip], Conflict::Skip, &AtomicBool::new(false));
    assert!(done.iter().all(|o| matches!(o, Outcome::Done(_))), "{done:?}");
    assert!(!one.exists() && !trip.exists());
    assert_eq!(t.on_card(), ["one.txt", "trip/a", "trip/deep/b"]);
    assert!(t.card.join("trip/empty").is_dir());
    assert_eq!(read(&t.card.join("trip/deep/b")), b"bb");
}

#[test]
fn a_failed_write_to_the_card_keeps_the_original_and_leaves_nothing() {
    for fault in [Fault::FileFsync, Fault::DirFsync, Fault::NoSpace] {
        let t = Two::new();
        t.file("phone/trip/a", b"precious");
        faults::arm(Some(fault));
        let done = t.send(&[&t.phone.join("trip")], Conflict::Skip, &AtomicBool::new(false));
        faults::arm(None);
        assert!(matches!(done[..], [Outcome::Failed(_)]), "{done:?}");
        assert_eq!(read(&t.phone.join("trip/a")), b"precious");
        assert!(t.on_card().is_empty(), "{:?}", t.on_card());
    }
}

#[test]
fn an_unconfirmed_name_keeps_the_original() {
    let t = Two::new();
    let one = t.file("phone/one", b"precious");
    faults::arm(Some(Fault::FinalSync));
    let done = t.send(&[&one], Conflict::Skip, &AtomicBool::new(false));
    faults::arm(None);
    assert!(matches!(done[0], Outcome::Unconfirmed { .. }) && kept(&done[0]), "{done:?}");
    assert_eq!(read(&one), b"precious");
}

/// The drive's path goes while it is being written to. The original stays, and whatever has a
/// real name over there is whole.
#[test]
fn a_drive_pulled_mid_copy_keeps_the_original() {
    let t = Two::new();
    let big = t.file("phone/pulled-big.bin", &vec![7u8; 8 * 1024 * 1024]);
    let (card, gone) = (t.card.clone(), t.base.join("pulled"));
    faults::on_chunk(b"pulled-big.bin", move || {
        let _ = fs::rename(&card, &gone);
    });
    let done = t.send(&[&big], Conflict::Skip, &AtomicBool::new(false));
    assert!(!matches!(done[0], Outcome::Done(_)), "{done:?}");
    assert_eq!(read(&big).len(), 8 * 1024 * 1024);
    let pulled = t.base.join("pulled");
    assert!(!pulled.join("pulled-big.bin").exists() || read(&pulled.join("pulled-big.bin")).len() == 8 << 20);
}

#[test]
fn a_copy_that_is_gone_before_the_original_is_removed_keeps_it() {
    let t = Two::new();
    let one = t.file("phone/vanishing", b"precious");
    let copy = t.card.join("vanishing");
    faults::on_chunk(b"release:vanishing", move || fs::remove_file(&copy).unwrap());
    let done = t.send(&[&one], Conflict::Skip, &AtomicBool::new(false));
    assert!(kept(&done[0]), "{done:?}");
    assert_eq!(read(&one), b"precious");
}

#[test]
fn an_original_changed_after_its_copy_is_kept() {
    let t = Two::new();
    t.file("phone/changing/a", b"a");
    t.file("phone/changing/b", b"b");
    let changed = t.phone.join("changing/b");
    faults::on_chunk(b"release:changing", move || fs::write(&changed, b"newer text").unwrap());
    let done = t.send(&[&t.phone.join("changing")], Conflict::Skip, &AtomicBool::new(false));
    assert!(kept(&done[0]), "{done:?}");
    // Nothing of it was removed, not even the file that didn't change.
    assert_eq!(read(&t.phone.join("changing/a")), b"a");
    assert_eq!(read(&t.phone.join("changing/b")), b"newer text");
}

#[test]
fn a_file_added_to_the_original_is_not_removed() {
    let t = Two::new();
    t.file("phone/growing/a", b"a");
    let late = t.phone.join("growing/late");
    let add = late.clone();
    faults::on_chunk(b"release:growing", move || fs::write(&add, b"late").unwrap());
    let done = t.send(&[&t.phone.join("growing")], Conflict::Skip, &AtomicBool::new(false));
    assert!(kept(&done[0]), "{done:?}");
    assert_eq!(read(&late), b"late");
}

#[test]
fn cancel_keeps_the_original_and_leaves_no_part_of_a_file() {
    let t = Two::new();
    let big = t.file("phone/cancelled-big.bin", &vec![1u8; 8 * 1024 * 1024]);
    let cancel = Arc::new(AtomicBool::new(false));
    let now = cancel.clone();
    faults::on_chunk(b"cancelled-big.bin", move || now.store(true, SeqCst));
    let done = t.send(&[&big], Conflict::Skip, &cancel);
    assert_eq!(done, [Outcome::Skipped(SkipReason::Cancelled)]);
    assert!(big.exists());
    assert!(t.on_card().is_empty());
}

#[test]
fn a_taken_name_is_never_overwritten() {
    let t = Two::new();
    let a = t.file("phone/a", b"new");
    t.file("card/a", b"old");
    let done = t.send(&[&a], Conflict::Skip, &AtomicBool::new(false));
    assert_eq!(done, [Outcome::Skipped(SkipReason::Exists)]);
    assert_eq!(read(&a), b"new");
    let done = t.send(&[&a], Conflict::Replace, &AtomicBool::new(false));
    assert!(matches!(done[0], Outcome::Done(_)), "{done:?}");
    assert_eq!(read(&t.card.join("a")), b"new");
    // The replaced one is in the card's own bin.
    let binned = t.card().list_trash().unwrap();
    assert_eq!(read(Path::new(std::str::from_utf8(&binned[0].stored_at).unwrap())), b"old");
}

#[test]
fn what_the_drive_cannot_keep_is_refused_before_anything_is_written() {
    let t = Two::new();
    t.file("phone/odd/fine", b"1");
    t.file("phone/odd/what?.txt", b"2");
    let big = t.file("phone/big/over", &[0u8; 100]);
    let card = t.card().removable(99);
    let phone = t.phone();
    let sources = [t.phone.join("odd"), t.phone.join("big")];
    let sources: Vec<&[u8]> = sources.iter().map(|p| b(p)).collect();
    let done = card.move_from(&phone, &sources, b(&t.card), Conflict::Skip, |_| {}, &AtomicBool::new(false));
    assert_eq!(done, [Outcome::Failed(libc::EILSEQ), Outcome::Failed(libc::EFBIG)]);
    assert!(big.exists() && t.phone.join("odd/fine").exists());
    assert!(t.on_card().is_empty());
    assert_eq!(card.create_dir(b(&t.card), b"a:b"), Err(libc::EILSEQ));
    assert_eq!(card.create_dir(b(&t.card), b"dots."), Err(libc::EILSEQ));
}

#[cfg(unix)]
#[test]
fn a_folder_with_something_that_cannot_be_copied_is_kept_whole() {
    let t = Two::new();
    t.file("phone/linked/a", b"a");
    std::os::unix::fs::symlink("nowhere", t.phone.join("linked/l")).unwrap();
    let done = t.send(&[&t.phone.join("linked")], Conflict::Skip, &AtomicBool::new(false));
    assert!(kept(&done[0]), "{done:?}");
    assert!(t.phone.join("linked/a").exists());
    assert!(fs::symlink_metadata(t.phone.join("linked/l")).is_ok());
}

/// phone/a merging into card/a, with a clash, something new and something of the card's own.
fn merging(t: &Two) -> PathBuf {
    t.file("phone/a/same", b"new");
    t.file("phone/a/sub/fresh", b"fresh");
    t.file("phone/a/mine", b"mine");
    t.file("card/a/same", b"old");
    t.file("card/a/theirs", b"theirs");
    t.phone.join("a")
}

fn merge(t: &Two, moving: bool, a: &Path, conflict: Conflict, cancel: &AtomicBool) -> Outcome {
    t.card().merge(&t.phone(), moving, &[b(a)], b(&t.card), conflict, |_| {}, cancel).remove(0)
}

#[test]
fn a_merge_to_another_volume_copies_or_moves() {
    for moving in [false, true] {
        let t = Two::new();
        let a = merging(&t);
        let out = merge(&t, moving, &a, Conflict::MergeReplace, &AtomicBool::new(false));
        assert_eq!(out, Outcome::Done(b(&t.card.join("a")).to_vec()));
        assert_eq!(read(&t.card.join("a/same")), b"new");
        assert_eq!(read(&t.card.join("a/sub/fresh")), b"fresh");
        assert_eq!(read(&t.card.join("a/theirs")), b"theirs");
        let old = t.card().list_trash().unwrap();
        assert_eq!(old.len(), 1);
        assert_eq!(a.exists(), !moving);
    }
}

#[test]
fn a_skipped_file_stays_on_the_phone_with_its_folder() {
    let t = Two::new();
    let a = merging(&t);
    let out = merge(&t, true, &a, Conflict::MergeSkip, &AtomicBool::new(false));
    assert!(matches!(&out, Outcome::Partial { skipped, .. }
        if skipped == &[(b(&a.join("same")).to_vec(), SkipReason::Exists)]));
    assert_eq!(read(&a.join("same")), b"new");
    assert!(!a.join("sub").exists() && !a.join("mine").exists());
}

#[test]
fn a_merge_that_fails_at_any_step_removes_no_original() {
    for fault in [Fault::FileFsync, Fault::DirFsync, Fault::FinalSync, Fault::NoSpace] {
        let t = Two::new();
        let a = merging(&t);
        faults::arm(Some(fault));
        let out = merge(&t, true, &a, Conflict::MergeReplace, &AtomicBool::new(false));
        faults::arm(None);
        assert!(!matches!(out, Outcome::Done(_)), "{out:?}");
        for (rel, data) in [("same", "new"), ("sub/fresh", "fresh"), ("mine", "mine")] {
            assert_eq!(read(&a.join(rel)), data.as_bytes());
        }
        // The card's own file is still there, or in its bin.
        let kept = |p: &Path| fs::read(p).is_ok_and(|d| d == b"old");
        let in_bin = t.card().list_trash().unwrap();
        assert!(kept(&t.card.join("a/same"))
            || in_bin.iter().any(|i| kept(Path::new(std::ffi::OsStr::from_bytes(&i.stored_at)))));
        assert_eq!(read(&t.card.join("a/theirs")), b"theirs");
    }
}

#[test]
fn no_space_is_the_reason_given() {
    let t = Two::new();
    let a = merging(&t);
    faults::arm(Some(Fault::NoSpace));
    let out = merge(&t, false, &a, Conflict::MergeReplace, &AtomicBool::new(false));
    faults::arm(None);
    assert_eq!(out, Outcome::Failed(libc::ENOSPC));
}

#[test]
fn cancel_during_a_file_of_a_merge_keeps_what_was_not_copied() {
    let t = Two::new();
    let a = merging(&t);
    t.file("phone/a/sub/merge-cancel-here", &[7u8; 3 << 20]);
    let cancel = Arc::new(AtomicBool::new(false));
    let flag = cancel.clone();
    faults::on_chunk(b"merge-cancel-here", move || flag.store(true, SeqCst));
    let out = merge(&t, true, &a, Conflict::MergeReplace, &cancel);
    // Files are copied side by side: the cancel may come before any other one is done.
    assert!(
        matches!(out, Outcome::Partial { .. } | Outcome::Skipped(SkipReason::Cancelled)),
        "{out:?}"
    );
    assert_eq!(read(&a.join("sub/merge-cancel-here")).len(), 3 << 20);
    assert!(!t.card.join("a/sub/merge-cancel-here").exists());
    assert!(!t.on_card().iter().any(|p| p.contains("blitz-tmp")));
}

#[test]
fn what_appears_in_a_source_folder_keeps_it() {
    let t = Two::new();
    let a = t.file("phone/appears-here/f", b"f").parent().unwrap().to_path_buf();
    t.file("card/appears-here/g", b"g");
    let late = a.join("late");
    let write = late.clone();
    faults::on_chunk(b"rmdir:appears-here", move || fs::write(&write, "late").unwrap());
    let out = merge(&t, true, &a, Conflict::MergeReplace, &AtomicBool::new(false));
    assert!(kept(&out), "{out:?}");
    assert_eq!(read(&late), b"late");
    assert_eq!(read(&t.card.join("appears-here/f")), b"f");
}

#[test]
fn an_original_changed_during_a_merge_move_is_kept() {
    let t = Two::new();
    let a = t.file("phone/a/changes-in-merge", b"first").parent().unwrap().to_path_buf();
    t.file("card/a/g", b"g");
    let file = a.join("changes-in-merge");
    let write = file.clone();
    faults::on_chunk(b"release:changes-in-merge", move || fs::write(&write, "second!").unwrap());
    let out = merge(&t, true, &a, Conflict::MergeReplace, &AtomicBool::new(false));
    assert!(kept(&out), "{out:?}");
    assert_eq!(read(&file), b"second!");
}

#[test]
fn a_failed_bin_record_stops_the_replace_and_nothing_else_is_lost() {
    for moving in [false, true] {
        let t = Two::new();
        t.file("phone/a/same", b"new");
        t.file("card/a/same", b"old");
        fs::create_dir_all(t.card.join(".bin/files")).unwrap();
        fs::create_dir_all(t.card.join(".bin/records")).unwrap();
        let a = t.phone.join("a");
        faults::arm(Some(Fault::FileFsync));
        let out = merge(&t, moving, &a, Conflict::MergeReplace, &AtomicBool::new(false));
        faults::arm(None);
        assert_eq!(out, Outcome::Failed(libc::EIO));
        assert_eq!(read(&a.join("same")), b"new");
        assert_eq!(read(&t.card.join("a/same")), b"old");
    }
}
