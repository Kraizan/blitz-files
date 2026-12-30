//! The router: each item is acted on by the volume that holds it, and each has its own bin.

mod common;

use blitz_ops::{Conflict, Outcome, Router, Volume};
use common::{b, Temp};
use std::fs;
use std::os::unix::ffi::OsStrExt;
use std::path::Path;
use std::sync::atomic::AtomicBool;
use std::sync::Arc;

/// A phone and a card. The card may also be inside the phone's storage, as the test build's is.
fn router(phone: &Temp, card: &Path) -> Router {
    let volume = Volume { root: card.as_os_str().as_bytes().to_vec(), max_file: u64::MAX };
    Router::new(Arc::new(phone.ops()), vec![volume], ".bin")
}

fn path(bytes: &[u8]) -> &Path {
    Path::new(std::ffi::OsStr::from_bytes(bytes))
}

fn done(outcomes: &[Outcome]) -> bool {
    outcomes.iter().all(|o| matches!(o, Outcome::Done(_)))
}

#[test]
fn each_volume_has_its_own_bin_and_both_are_listed() {
    let phone = Temp::new();
    let card = phone.dir("pretend-card");
    let here = phone.file("here.txt", b"phone");
    let there = phone.file("pretend-card/there.txt", b"card");
    let all = router(&phone, &card);
    let binned = all.trash(&[b(&here), b(&there)]);
    assert!(done(&binned), "{binned:?}");
    assert_eq!(fs::read_dir(card.join(".bin/files")).unwrap().count(), 1);
    assert_eq!(fs::read_dir(phone.path(".bin/files")).unwrap().count(), 1);
    let listed = all.list_trash().unwrap();
    let places: Vec<_> = listed.iter().map(|i| path(i.original_path.as_ref().unwrap()).to_owned()).collect();
    assert_eq!(places, [here.clone(), there.clone()]);
    // Without the card, its items are not there to be acted on.
    let without = Router::new(Arc::new(phone.ops()), Vec::new(), ".bin");
    assert_eq!(without.list_trash().unwrap().len(), 1);
    let ids: Vec<_> = listed.iter().map(|i| i.id.clone()).collect();
    assert!(matches!(without.delete_forever(&ids[1..])[0], Outcome::Failed(_)));
    let back = all.restore(&ids, Conflict::Skip);
    assert!(done(&back), "{back:?}");
    assert_eq!(fs::read(&here).unwrap(), b"phone");
    assert_eq!(fs::read(&there).unwrap(), b"card");
}

#[test]
fn a_mixed_selection_goes_to_the_card_in_order() {
    let phone = Temp::new();
    let card = Temp::new();
    let a = phone.file("a", b"a");
    let c = card.file("in/c", b"c");
    let d = phone.file("d", b"d");
    let dest = card.dir("dest");
    let all = router(&phone, &card.root);
    let moved = all.move_to(&[b(&a), b(&c), b(&d)], b(&dest), Conflict::Skip, |_| {}, &AtomicBool::new(false));
    assert!(done(&moved), "{moved:?}");
    for (outcome, name) in moved.iter().zip(["a", "c", "d"]) {
        let Outcome::Done(at) = outcome else { panic!() };
        assert_eq!(path(at), dest.join(name));
    }
    assert!(!a.exists() && !c.exists() && !d.exists());
}

#[test]
fn a_volume_that_has_gone_is_said_to_be_gone() {
    let phone = Temp::new();
    let a = phone.file("a", b"a");
    let all = router(&phone, &phone.base.join("unplugged"));
    let dest = phone.base.join("unplugged");
    let cancel = AtomicBool::new(false);
    let moved = all.move_to(&[b(&a)], b(&dest), Conflict::Skip, |_| {}, &cancel);
    assert_eq!(moved, [Outcome::Failed(libc::ENODEV)]);
    let other = all.copy(&[b"/storage/1234-ABCD/x".as_slice()], b(&phone.root), Conflict::Skip, |_| {}, &cancel);
    assert_eq!(other, [Outcome::Failed(libc::ENODEV)]);
    assert!(a.exists());
}

#[test]
fn a_bin_item_is_not_restored_across_volumes() {
    let phone = Temp::new();
    let card = Temp::new();
    let a = card.file("a", b"a");
    let all = router(&phone, &card.root);
    let Outcome::Done(kept) = all.trash(&[b(&a)]).remove(0) else { panic!() };
    let id = path(&kept).file_name().unwrap().as_bytes().to_vec();
    assert_eq!(all.restore_to(&[id], b(&phone.root), Conflict::Skip), [Outcome::Failed(libc::EXDEV)]);
    assert!(path(&kept).exists());
}

#[test]
fn zips_go_between_volumes_and_their_undo_into_the_right_bin() {
    let phone = Temp::new();
    let card = Temp::new();
    let a = phone.file("set/a.txt", b"aaaa");
    let c = card.file("c.txt", b"cc");
    let all = router(&phone, &card.root);
    let cancel = AtomicBool::new(false);
    let made = all.compress(&[b(&a), b(&c)], b(&card.root), b"both.zip", |_| {}, &cancel);
    assert!(done(&made), "{made:?}");
    let zip = card.path("both.zip");
    let out = all.extract(b(&zip), &[], b(&phone.root), None, |_| {}, &cancel);
    assert!(matches!(out, Outcome::Done(_)), "{out:?}");
    assert_eq!(fs::read(phone.path("both/c.txt")).unwrap(), b"cc");
    let back = all.extract(b(&zip), &[], b(&card.root), None, |_| {}, &cancel);
    let Outcome::Done(folder) = back else { panic!("{back:?}") };
    assert!(done(&all.trash(&[folder])));
    assert_eq!(fs::read_dir(card.path(".bin/files")).unwrap().count(), 1);
    assert!(!phone.path(".bin").exists());
}

#[test]
fn a_zip_the_drive_cannot_take_is_refused_and_leaves_nothing() {
    let phone = Temp::new();
    let card = Temp::new();
    // Stored as it is, so known to be too large before writing; the other only while writing.
    let packed = phone.file("photo.jpg", &[7; 200]);
    let odd = phone.file("noise.bin", &(0..200u8).collect::<Vec<_>>());
    let volume = Volume { root: card.root.as_os_str().as_bytes().to_vec(), max_file: 150 };
    let all = Router::new(Arc::new(phone.ops()), vec![volume], ".bin");
    let cancel = AtomicBool::new(false);
    for source in [&packed, &odd] {
        let made = all.compress(&[b(source)], b(&card.root), b"z.zip", |_| {}, &cancel);
        assert_eq!(made, [Outcome::Failed(libc::EFBIG)]);
    }
    let zip = phone.path("big.zip");
    let made = all.compress(&[b(&packed)], b(&phone.root), b"big.zip", |_| {}, &cancel);
    assert!(done(&made), "{made:?}");
    let out = all.extract(b(&zip), &[], b(&card.root), None, |_| {}, &cancel);
    assert_eq!(out, Outcome::Failed(libc::EFBIG));
    assert_eq!(fs::read_dir(&card.root).unwrap().count(), 0);
    let name = all.compress(&[b(&packed)], b(&card.root), b"a?.zip", |_| {}, &cancel);
    assert_eq!(name, [Outcome::Failed(libc::EILSEQ)]);
}

#[test]
fn names_a_drive_cannot_keep_are_left_out_of_an_extraction() {
    let phone = Temp::new();
    let card = Temp::new();
    let fine = phone.file("odd?/fine", b"1");
    let bad = phone.file("odd?/what?", b"2");
    let all = router(&phone, &card.root);
    let cancel = AtomicBool::new(false);
    let zip = phone.path("odd?.zip");
    let made = all.compress(&[b(&fine), b(&bad)], b(&phone.root), b"odd?.zip", |_| {}, &cancel);
    assert!(done(&made), "{made:?}");
    let out = all.extract(b(&zip), &[], b(&card.root), None, |_| {}, &cancel);
    let Outcome::Partial { path: at, skipped } = out else { panic!("{out:?}") };
    assert_eq!(path(&at), card.path("odd_"));
    assert_eq!(skipped, [(b"what?".to_vec(), blitz_ops::SkipReason::Unsafe)]);
    assert!(card.path("odd_/fine").exists());
}
