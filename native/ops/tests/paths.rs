//! Path escapes, symlinks, protected folders, names, rename and create_dir.

mod common;

use blitz_ops::{Conflict, Ops, Outcome, SkipReason};
use common::*;
use std::fs;
use std::os::unix::fs::symlink;
use std::path::PathBuf;
use std::sync::atomic::AtomicBool;

#[test]
fn bad_paths_are_refused_by_every_operation() {
    let t = Temp::new();
    let ops = t.ops();
    let outside = t.base.join("outside");
    fs::write(&outside, b"outside").unwrap();
    t.file("d/a", b"a");
    let root = b(&t.root).to_vec();
    let with = |tail: &[u8]| [root.as_slice(), tail].concat();
    let bad = [
        b"d/a".to_vec(),
        root.clone(),
        with(b"/"),
        with(b"/../outside"),
        with(b"/d/../../outside"),
        with(b"/d/./a"),
        with(b"/d//a"),
        with(b"/d/a/"),
        with(b"/d/a\0x"),
        with(b"x/d/a"),
        b(&outside).to_vec(),
    ];
    let cancel = AtomicBool::new(false);
    let dest = with(b"/d");
    for path in &bad {
        let one = [path.as_slice()];
        let failed = |out: Vec<Outcome>| assert!(matches!(out[0], Outcome::Failed(_)), "{path:?}");
        failed(ops.copy(&one, &dest, Conflict::Replace, |_| {}, &cancel));
        failed(ops.move_to(&one, &dest, Conflict::Replace, |_| {}, &cancel));
        // The root itself is a valid destination and parent; see root_is_a_destination.
        if *path != root {
            failed(ops.copy(&[with(b"/d/a")], path, Conflict::Replace, |_| {}, &cancel));
            failed(ops.move_to(&[with(b"/d/a")], path, Conflict::Replace, |_| {}, &cancel));
            assert!(ops.create_dir(path, b"z").is_err(), "{path:?}");
        }
        failed(ops.trash(&one));
        assert!(ops.rename(path, b"z").is_err(), "{path:?}");
    }
    assert_eq!(read(&outside), b"outside");
    assert_eq!(read(&t.path("d/a")), b"a");
    assert_eq!(names(&t.base), ["outside", "root"]);
    assert!(Ops::new(b(&t.root), b(&outside)).is_err());
    assert!(Ops::new(b(&t.root), b(&t.root)).is_err());
    assert!(Ops::new("relative", "relative/bin").is_err());
}

#[test]
fn symlinks_are_never_followed() {
    let t = Temp::new();
    if !symlinks_work(&t) {
        return;
    }
    let ops = t.ops();
    let secret = t.base.join("secret");
    fs::create_dir(&secret).unwrap();
    fs::write(secret.join("f"), b"untouched").unwrap();
    let cancel = AtomicBool::new(false);
    t.file("d/a", b"a");
    symlink(&secret, t.path("d/dirlink")).unwrap();
    symlink(secret.join("f"), t.path("filelink")).unwrap();
    let through = t.path("d/dirlink/f");
    let dest = t.dir("dst");

    // A link as a parent leads nowhere.
    for out in [
        copy(&ops, &[&through], &dest, Conflict::Replace),
        mv(&ops, &[&through], &dest, Conflict::Replace),
        trash(&ops, &[&through]),
        copy(&ops, &[&t.path("d/a")], &t.path("d/dirlink"), Conflict::Replace),
        mv(&ops, &[&t.path("d/a")], &t.path("d/dirlink"), Conflict::Replace),
    ] {
        assert!(matches!(out[0], Outcome::Failed(_)), "{out:?}");
    }
    assert!(ops.rename(b(&through), b"z").is_err());
    assert!(ops.create_dir(b(&t.path("d/dirlink")), b"z").is_err());

    // Copy skips links and says so, also inside folders.
    assert_eq!(
        copy(&ops, &[&t.path("filelink")], &dest, Conflict::Skip),
        [Outcome::Skipped(SkipReason::Symlink)]
    );
    let out = ops.copy(&[b(&t.path("d"))], b(&dest), Conflict::Skip, |_| {}, &cancel);
    match &out[0] {
        Outcome::Partial { path, skipped } => {
            assert_eq!(read(&p(path).join("a")), b"a");
            assert_eq!(names(&p(path)), ["a"]);
            assert_eq!(skipped, &[(b(&t.path("d/dirlink")).to_vec(), SkipReason::Symlink)]);
        }
        other => panic!("{other:?}"),
    }

    // A link that is the target of Replace is binned as a link, not written through.
    let source = t.file("src/filelink", b"real");
    symlink(secret.join("f"), dest.join("filelink")).unwrap();
    done(&copy(&ops, &[&source], &dest, Conflict::Replace)[0]);
    assert_eq!(read(&dest.join("filelink")), b"real");
    assert_eq!(read(&secret.join("f")), b"untouched");
    // Binning a link and deleting it forever leaves what it points to.
    let link = t.path("d/dirlink");
    done(&trash(&ops, &[&link])[0]);
    done(&ops.delete_forever(&ids(&ops))[0]);
    assert_eq!(read(&secret.join("f")), b"untouched");
    assert_eq!(names(&secret), ["f"]);
}

#[test]
fn delete_forever_does_not_follow_links_inside_a_folder() {
    let t = Temp::new();
    if !symlinks_work(&t) {
        return;
    }
    let ops = t.ops();
    let secret = t.base.join("secret");
    fs::create_dir(&secret).unwrap();
    fs::write(secret.join("f"), b"untouched").unwrap();
    t.file("d/sub/deeper/x", b"x");
    symlink(&secret, t.path("d/sub/out")).unwrap();
    done(&trash(&ops, &[&t.path("d")])[0]);
    done(&ops.delete_forever(&ids(&ops))[0]);
    assert!(ids(&ops).is_empty());
    assert!(names(&t.path(".bin/records")).is_empty());
    assert_eq!(read(&secret.join("f")), b"untouched");
}

#[test]
fn a_parent_swapped_for_a_symlink() {
    let t = Temp::new();
    if !symlinks_work(&t) {
        return;
    }
    let ops = t.ops();
    let outside = t.base.join("outside");
    fs::create_dir(&outside).unwrap();
    fs::write(outside.join("a"), b"outside").unwrap();
    let a = t.file("d/a", b"mine");
    done(&trash(&ops, &[&a])[0]);
    let id = ids(&ops).remove(0);
    fs::rename(t.path("d"), t.path("moved")).unwrap();
    symlink(&outside, t.path("d")).unwrap();

    let out = ops.restore(std::slice::from_ref(&id), Conflict::Replace);
    assert!(matches!(out[0], Outcome::Failed(_)), "{out:?}");
    assert!(matches!(trash(&ops, &[&a])[0], Outcome::Failed(_)));
    assert_eq!(read(&outside.join("a")), b"outside");
    assert_eq!(names(&outside), ["a"]);
    assert_eq!(read(&t.path(".bin/files").join(p(&id))), b"mine");
}

#[test]
fn a_source_folder_swapped_for_a_symlink_during_a_copy() {
    let t = Temp::new();
    if !symlinks_work(&t) {
        return;
    }
    let ops = t.ops();
    let outside = t.base.join("outside");
    fs::create_dir(&outside).unwrap();
    fs::write(outside.join("x"), b"secret").unwrap();
    t.file("src/d/sub/x", b"mine");
    let dest = t.dir("dst");
    let mut swapped = false;
    // The first progress call comes after listing and before any file is opened.
    let out = ops.copy(
        &[b(&t.path("src/d"))],
        b(&dest),
        Conflict::Skip,
        |_| {
            if !swapped {
                swapped = true;
                fs::rename(t.path("src/d/sub"), t.path("src/kept")).unwrap();
                symlink(&outside, t.path("src/d/sub")).unwrap();
            }
        },
        &AtomicBool::new(false),
    );
    assert!(matches!(out[0], Outcome::Failed(_)), "{out:?}");
    assert!(names(&dest).is_empty());
    assert_eq!(read(&outside.join("x")), b"secret");
    assert_eq!(read(&t.path("src/kept/x")), b"mine");
}

#[test]
fn root_the_bin_and_its_parents_are_protected() {
    let t = Temp::new();
    let ops = Ops::new(b(&t.root), b(&t.path("a/b/.bin"))).unwrap();
    let keep = t.file("a/keep", b"keep");
    let other = t.file("other", b"other");
    done(&trash(&ops, &[&other])[0]);
    let id = ids(&ops).remove(0);
    let inside = t.path("a/b/.bin/files").join(p(&id));
    let record = t.path("a/b/.bin/records");
    let dest = t.dir("dst");
    // Upper case too: storage ignores case.
    for path in [
        t.path("a"),
        t.path("A"),
        t.path("a/b"),
        t.path("a/b/.bin"),
        t.path("a/b/.BIN/files"),
        inside.clone(),
        record,
    ] {
        for out in [
            trash(&ops, &[&path]),
            mv(&ops, &[&path], &dest, Conflict::Replace),
            copy(&ops, &[&path], &dest, Conflict::Replace),
        ] {
            assert!(matches!(out[0], Outcome::Failed(_)), "{path:?} {out:?}");
        }
        assert!(ops.rename(b(&path), b"zzz").is_err(), "{path:?}");
    }
    let into_bin = t.path("a/b/.bin/files");
    assert!(matches!(mv(&ops, &[&keep], &into_bin, Conflict::Skip)[0], Outcome::Failed(_)));
    assert!(ops.create_dir(b(&into_bin), b"z").is_err());

    // Replacing a folder that contains the bin is refused.
    let impostor = t.file("src/a", b"impostor");
    let holder = t.dir("holder");
    let nested = Ops::new(b(&t.root), b(&holder.join("a/.bin"))).unwrap();
    t.file("holder/a/f", b"f");
    let out = copy(&nested, &[&impostor], &holder, Conflict::Replace);
    assert_eq!(out, [Outcome::Failed(libc::EPERM)]);
    assert_eq!(read(&holder.join("a/f")), b"f");
    assert_eq!(names(&holder), ["a"]);

    assert_eq!(read(&keep), b"keep");
    assert_eq!(read(&inside), b"other");
    assert!(names(&dest).is_empty());
}

#[test]
fn a_folder_cannot_go_into_itself() {
    let t = Temp::new();
    let ops = t.ops();
    let f = t.file("d/sub/f", b"f");
    let d = t.path("d");
    for dest in [d.clone(), t.path("d/sub")] {
        for op in [copy, mv] {
            for mode in [Conflict::Skip, Conflict::KeepBoth, Conflict::Replace] {
                assert_eq!(op(&ops, &[&d], &dest, mode), [Outcome::Failed(libc::EINVAL)]);
            }
        }
    }
    assert_eq!(read(&f), b"f");
    assert_eq!(names(&d), ["sub"]);
    assert_eq!(names(&t.path("d/sub")), ["f"]);
}

#[test]
fn rename_never_overwrites() {
    let t = Temp::new();
    let ops = t.ops();
    let a = t.file("a", b"a");
    let c = t.file("c", b"c");
    t.file("full/f", b"f");
    t.dir("empty");
    assert_eq!(ops.rename(b(&a), b"c"), Err(libc::EEXIST));
    assert_eq!(ops.rename(b(&t.path("full")), b"empty"), Err(libc::EEXIST));
    for bad in [&b""[..], b".", b"..", b"x/y", b"x\0"] {
        assert_eq!(ops.rename(b(&a), bad), Err(libc::EINVAL), "{bad:?}");
    }
    assert_eq!(ops.rename(b(&a), &[b'x'; 256]), Err(libc::ENAMETOOLONG));
    assert_eq!(ops.rename(b(&a), b".bin"), Err(libc::EPERM));
    assert_eq!(read(&a), b"a");
    assert_eq!(read(&c), b"c");
    assert_eq!(read(&t.path("full/f")), b"f");
    assert_eq!(ops.rename(b(&a), b"a"), Ok(b(&a).to_vec()));
    let renamed = p(&ops.rename(b(&a), &[b'x'; 255]).unwrap());
    assert_eq!(read(&renamed), b"a");
}

#[test]
fn rename_changes_letter_case() {
    let t = Temp::new();
    let ops = t.ops();
    let a = t.file("photo.JPG", b"pixels");
    ops.rename(b(&a), b"Photo.jpg").unwrap();
    assert_eq!(names(&t.root), ["Photo.jpg"]);
    assert_eq!(read(&t.path("Photo.jpg")), b"pixels");
    t.file("Dir/f", b"f");
    ops.rename(b(&t.path("Dir")), b"dir").unwrap();
    assert_eq!(names(&t.root), ["Photo.jpg", "dir"]);
    assert_eq!(read(&t.path("dir/f")), b"f");
}

#[test]
fn unusual_names_survive_every_operation() {
    let t = Temp::new();
    let ops = t.ops();
    let long = "L".repeat(255);
    // The last is not UTF-8. Which of these can exist depends on the storage.
    let wanted: [&[u8]; 7] = [
        b"with space",
        "📁 émoji".as_bytes(),
        b"new\nline\r",
        long.as_bytes(),
        b"-rf",
        b"*?",
        b"raw-\xff\xfe",
    ];
    let mut all: Vec<Vec<u8>> = Vec::new();
    let mut refused: Vec<&[u8]> = Vec::new();
    for name in wanted {
        let probe = t.root.join(p(name));
        match fs::write(&probe, b"probe") {
            Ok(()) => {
                fs::remove_file(&probe).unwrap();
                all.push(name.to_vec());
            }
            Err(e) => {
                println!("SKIPPED: this storage refuses {:?}: {e}", String::from_utf8_lossy(name));
                refused.push(name);
            }
        }
    }
    assert!(all.len() >= 3, "only {} of the names are accepted", all.len());

    // Asking for a refused name is an error that changes nothing.
    let kept = t.file("kept", b"kept");
    for name in refused {
        assert!(ops.rename(b(&kept), name).is_err(), "{name:?}");
        assert!(ops.create_dir(b(&t.root), name).is_err(), "{name:?}");
        let there: Vec<_> = names(&t.root).into_iter().filter(|n| n != ".bin").collect();
        assert_eq!(there, ["kept"], "{name:?}");
        assert_eq!(read(&kept), b"kept");
    }

    let folder = if all.iter().any(|n| n.contains(&b'\n')) { "src\nfolder" } else { "src folder" };
    let src = t.dir(folder);
    for name in &all {
        fs::write(src.join(p(name)), name).unwrap();
    }
    let sources: Vec<PathBuf> = all.iter().map(|n| src.join(p(n))).collect();
    let refs: Vec<&std::path::Path> = sources.iter().map(PathBuf::as_path).collect();
    let (one, two) = (t.dir("one"), t.dir("two"));
    for (out, name) in copy(&ops, &refs, &one, Conflict::Skip).iter().zip(&all) {
        assert_eq!(&read(&done(out)), name);
    }
    for (out, name) in mv(&ops, &refs, &two, Conflict::Skip).iter().zip(&all) {
        assert_eq!(&read(&done(out)), name);
    }
    let moved: Vec<PathBuf> = all.iter().map(|n| two.join(p(n))).collect();
    let refs: Vec<&std::path::Path> = moved.iter().map(PathBuf::as_path).collect();
    for out in trash(&ops, &refs) {
        done(&out);
    }
    let listed = ops.list_trash().unwrap();
    assert_eq!(listed.len(), all.len());
    for item in &listed {
        let original = p(item.original_path.as_ref().unwrap());
        assert!(moved.contains(&original), "{original:?}");
    }
    let ids: Vec<_> = listed.iter().map(|i| i.id.clone()).collect();
    for out in ops.restore(&ids, Conflict::Skip) {
        let path = done(&out);
        assert_eq!(read(&path), b(&PathBuf::from(path.file_name().unwrap())));
    }
    assert!(names(&t.path(".bin/records")).is_empty());
}
