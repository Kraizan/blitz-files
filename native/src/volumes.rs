//! JNI for `app.blitzfiles.NativeVolumes`: the cards and drives that are there, an index of
//! each, and searches across them. Without any, a search is the internal index's alone.

use crate::{bytes, confine, int_call, lock, EINVAL, EIO};
use blitz_core::index::Index;
use blitz_core::packed::{self, Reader};
use blitz_ops::Volume;
use jni::objects::{JByteArray, JClass};
use jni::sys::jint;
use jni::JNIEnv;
use std::collections::HashSet;
use std::os::unix::ffi::OsStrExt;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::{Arc, Mutex};

/// Fewer than the internal index's: a card or drive is slow to read side by side.
const BUILD_THREADS: usize = 4;
/// The largest file FAT32 takes.
const FAT32_MAX: u64 = u32::MAX as u64;
/// NativeVolumes.kt's type byte for a volume known to be FAT32.
const FAT32: u8 = 1;

struct Known {
    volume: Volume,
    index: Option<Arc<Index>>,
}

static VOLUMES: Mutex<Vec<Known>> = Mutex::new(Vec::new());

/// The volumes that file actions may act on.
pub fn current() -> Vec<Volume> {
    lock(&VOLUMES).iter().map(|k| k.volume.clone()).collect()
}

/// Replaces the list; a volume still there keeps its index.
fn set(list: &[u8]) -> Result<(), i32> {
    let list = Reader::new(list).ok_or(libc::EINVAL)?;
    let mut next = Vec::new();
    for i in 0..list.count() {
        let root = list.name(i).ok_or(libc::EINVAL)?.to_vec();
        confine::check(&root)?;
        if root.first() != Some(&b'/') || root.len() < 2 {
            return Err(libc::EINVAL);
        }
        let max_file = if list.kind(i) == Some(FAT32) { FAT32_MAX } else { u64::MAX };
        next.push(Known { volume: Volume { root, max_file }, index: None });
    }
    let mut held = lock(&VOLUMES);
    for known in &mut next {
        known.index = held.iter().find(|k| k.volume.root == known.volume.root).and_then(|k| k.index.clone());
    }
    *held = next;
    Ok(())
}

/// Keeps `index` for its volume, unless that has gone meanwhile.
fn keep(root: &[u8], index: Index) -> Result<i32, i32> {
    let count = i32::try_from(index.len()).map_err(|_| EIO)?;
    let mut held = lock(&VOLUMES);
    let known = held.iter_mut().find(|k| k.volume.root == root).ok_or(libc::ENODEV)?;
    known.index = Some(Arc::new(index));
    Ok(count)
}

/// Lower is better: words not in the name, where the best one stands in it, its length. The
/// same order as the index's own, so that merging never reorders one volume's results.
fn rank(path: &[u8], words: &[String]) -> (usize, u8, usize) {
    let name = path.rsplit(|&b| b == b'/').next().unwrap_or(path);
    let name = String::from_utf8_lossy(name).to_lowercase();
    let mut missing = 0;
    let mut place = u8::MAX;
    for word in words {
        let Some(at) = name.find(word.as_str()) else {
            missing += 1;
            continue;
        };
        let rest = &name[word.len()..];
        let here = if name.starts_with(word.as_str()) {
            let whole = rest.is_empty() || (rest.starts_with('.') && !rest[1..].contains('.'));
            u8::from(!whole)
        } else if name[..at].ends_with(|c: char| c.is_ascii() && !c.is_ascii_alphanumeric()) {
            2
        } else {
            3
        };
        place = place.min(here);
    }
    (missing, place, name.len())
}

/// Merges packed lists, each best first, into one of at most `limit`.
fn merge(lists: &[Vec<u8>], query: &[u8], limit: usize, skip: impl Fn(usize, &[u8]) -> bool) -> Vec<u8> {
    let words: Vec<String> = String::from_utf8_lossy(query)
        .to_lowercase()
        .split_whitespace()
        .map(str::to_owned)
        .collect();
    let mut readers = Vec::new();
    for list in lists {
        match Reader::new(list) {
            Some(reader) => readers.push((reader, 0)),
            // An error from the internal index is the answer.
            None => return list.clone(),
        }
    }
    let mut found: Vec<(&[u8], u8)> = Vec::new();
    while found.len() < limit {
        let mut best: Option<((usize, u8, usize), usize, &[u8], u8)> = None;
        for (n, (reader, at)) in readers.iter_mut().enumerate() {
            while reader.name(*at).is_some_and(|path| skip(n, path)) {
                *at += 1;
            }
            let (Some(path), Some(kind)) = (reader.name(*at), reader.kind(*at)) else { continue };
            let key = rank(path, &words);
            if best.as_ref().is_none_or(|b| key < b.0) {
                best = Some((key, n, path, kind));
            }
        }
        let Some((_, n, path, kind)) = best else { break };
        readers[n].1 += 1;
        found.push((path, kind));
    }
    packed::pack(found.iter().copied())
}

/// `main`, then what each of `more` has that isn't there yet, up to `limit` in all. Each is told
/// how many there are ahead of it.
fn append(main: Vec<u8>, more: impl Iterator<Item = impl FnOnce(usize) -> Vec<u8>>, limit: usize) -> Vec<u8> {
    let Some(first) = Reader::new(&main) else { return main };
    let mut found: Vec<(Vec<u8>, u8)> = (0..first.count())
        .filter_map(|i| Some((first.name(i)?.to_vec(), first.kind(i)?)))
        .collect();
    let mut have: HashSet<Vec<u8>> = found.iter().map(|(path, _)| path.clone()).collect();
    for run in more {
        let list = run(found.len());
        let Some(list) = Reader::new(&list) else { continue };
        for i in 0..list.count() {
            let (Some(path), Some(kind)) = (list.name(i), list.kind(i)) else { continue };
            if found.len() < limit && have.insert(path.to_vec()) {
                found.push((path.to_vec(), kind));
            }
        }
    }
    packed::pack(found.iter().map(|(path, kind)| (path.as_slice(), *kind)))
}

/// Similar names: `main`, the internal index's, then each volume's own, which `run` finds.
pub fn also_similar(main: Vec<u8>, limit: usize, run: impl Fn(&Arc<Index>, usize) -> Vec<u8>) -> Vec<u8> {
    let volumes: Vec<Arc<Index>> = lock(&VOLUMES).iter().filter_map(|k| k.index.clone()).collect();
    if volumes.is_empty() {
        return main;
    }
    let run = &run;
    append(main, volumes.iter().map(|index| move |found| run(index, found)), limit)
}

/// The index of each volume that has one, with its root.
pub fn indexes() -> Vec<(Vec<u8>, Arc<Index>)> {
    lock(&VOLUMES)
        .iter()
        .filter_map(|k| Some((k.volume.root.clone(), k.index.clone()?)))
        .collect()
}

/// `run` on the internal index, and on each volume's that is ready.
pub fn search(main: &Index, query: &[u8], limit: usize, run: impl Fn(&Index) -> Vec<u8>) -> Vec<u8> {
    let volumes = indexes();
    if volumes.is_empty() {
        return run(main);
    }
    let mut lists = vec![run(main)];
    lists.extend(volumes.iter().map(|(_, index)| run(index)));
    merge(&lists, query, limit, |n, path| {
        // The test build's pretend card lies inside internal storage, which would list it twice.
        n == 0 && volumes.iter().any(|(root, _)| {
            path.strip_prefix(root.as_slice()).is_some_and(|rest| rest.starts_with(b"/"))
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeVolumes_set<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    list: JByteArray<'a>,
) -> jint {
    int_call(|| set(&bytes(&env, &list)?).map(|()| 0))
}

/// Loads a volume's cached index. Its entry count, or 0 without a usable cache.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeVolumes_indexOpen<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    cache_file: JByteArray<'a>,
    root: JByteArray<'a>,
) -> jint {
    int_call(|| {
        let (cache, root) = (bytes(&env, &cache_file)?, bytes(&env, &root)?);
        confine::check(&root)?;
        match Index::load(&cache, &root) {
            Ok(index) => keep(&root, index),
            Err(_) => Ok(0),
        }
    })
}

/// Walks the volume, and saves what it found.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeVolumes_indexRefresh<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    cache_file: JByteArray<'a>,
    root: JByteArray<'a>,
) -> jint {
    int_call(|| {
        let (cache, root) = (bytes(&env, &cache_file)?, bytes(&env, &root)?);
        confine::check(&root)?;
        if cache.is_empty() {
            return Err(EINVAL);
        }
        let index = catch_unwind(AssertUnwindSafe(|| Index::build(&root, BUILD_THREADS))).map_err(|_| EIO)??;
        let kept = indexes();
        if kept.iter().any(|(at, old)| *at == root && crate::unchanged(old, &index, &cache)) {
            return Ok(crate::UNCHANGED);
        }
        // A cache that can't be written costs the next start a walk, no more.
        if index.save(&cache).is_err() {
            let _ = std::fs::remove_file(std::ffi::OsStr::from_bytes(&cache));
        }
        keep(&root, index)
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_volumes_similar_names_follow_once_and_within_the_limit() {
        let card = list(&["/i/a", "/c/b", "/c/d"]);
        let all = append(list(&["/i/a"]), std::iter::once(|_| card), 2);
        assert_eq!(all, list(&["/i/a", "/c/b"]));
    }

    fn list(paths: &[&str]) -> Vec<u8> {
        packed::pack(paths.iter().map(|p| (p.as_bytes(), 0)))
    }

    fn names(list: &[u8]) -> Vec<String> {
        let reader = Reader::new(list).unwrap();
        (0..reader.count()).map(|i| String::from_utf8_lossy(reader.name(i).unwrap()).into()).collect()
    }

    #[test]
    fn merging_keeps_each_volumes_order_and_puts_better_names_first() {
        let phone = list(&["/i/tax.pdf", "/i/a tax return.pdf", "/i/syntax.txt"]);
        let card = list(&["/c/tax", "/c/taxes of 2020.pdf"]);
        let all = merge(&[phone.clone(), card], b"tax", 4, |_, _| false);
        assert_eq!(names(&all), ["/c/tax", "/i/tax.pdf", "/c/taxes of 2020.pdf", "/i/a tax return.pdf"]);
        assert_eq!(names(&merge(&[phone], b"tax", 9, |_, p| p.ends_with(b".txt"))).len(), 2);
    }

    #[test]
    fn an_error_from_the_index_stays_an_error() {
        let error = packed::error(libc::EIO);
        assert_eq!(merge(&[error.clone(), list(&["/c/a"])], b"a", 5, |_, _| false), error);
    }

    #[test]
    fn a_search_includes_a_volume_only_while_it_is_there() {
        let base = std::env::temp_dir().join(format!("blitz-volume-index-{}", std::process::id()));
        let (phone, card) = (base.join("phone"), base.join("card"));
        std::fs::create_dir_all(&phone).unwrap();
        std::fs::create_dir_all(&card).unwrap();
        std::fs::write(phone.join("note-here"), "x").unwrap();
        std::fs::write(card.join("note-there"), "x").unwrap();
        let bytes = |p: &std::path::Path| p.to_str().unwrap().as_bytes().to_vec();
        let main = Index::build(&bytes(&phone), 2).unwrap();
        let cancel = std::sync::atomic::AtomicBool::new(false);
        let run = |index: &Index| index.search(b"note", 10, &cancel);
        set(&packed::pack([(bytes(&card).as_slice(), 0u8)].into_iter())).unwrap();
        keep(&bytes(&card), Index::build(&bytes(&card), 2).unwrap()).unwrap();
        assert_eq!(names(&search(&main, b"note", 10, run)).len(), 2);
        set(&packed::empty()).unwrap();
        assert_eq!(names(&search(&main, b"note", 10, run)), [format!("{}/note-here", phone.display())]);
        std::fs::remove_dir_all(&base).unwrap();
    }
}
