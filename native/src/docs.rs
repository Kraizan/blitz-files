//! JNI for `app.blitzfiles.documents.NativeDocs`: the index of the words inside documents, the
//! search of it and the groups made from it.

use crate::{bounds, bytes, cancellable_or, confine, current_index, int_call, lock, packed_call,
    source_paths, EINVAL, EIO};
use blitz_core::docs::search::{search, Query};
use blitz_core::docs::{groups, Found, Reading, Store, View, DOCUMENT_ENDINGS};
use blitz_core::index::Filter;
use blitz_core::packed;
use jni::objects::{JByteArray, JClass, JLongArray, JObjectArray, JString};
use jni::sys::{jboolean, jint, jlong};
use jni::JNIEnv;
use std::collections::HashSet;
use std::ffi::OsStr;
use std::os::unix::ffi::OsStrExt;
use std::path::Path;
use std::sync::{Arc, Mutex, PoisonError, RwLock};
use std::time::{SystemTime, UNIX_EPOCH};

/// One writer at a time.
static STORE: Mutex<Option<Store>> = Mutex::new(None);
/// What has been read and not yet written: a list and a file for each would cost too much.
static STAGED: Mutex<Vec<Reading>> = Mutex::new(Vec::new());
/// The time of the list a reader that doesn't write has open.
static READ_AT: Mutex<Option<SystemTime>> = Mutex::new(None);
/// What the last write left, so that a search never waits for one.
static VIEW: RwLock<Option<Arc<View>>> = RwLock::new(None);

fn view() -> Option<Arc<View>> {
    VIEW.read().unwrap_or_else(PoisonError::into_inner).clone()
}

fn show(view: Option<Arc<View>>) {
    let old = std::mem::replace(
        &mut *VIEW.write().unwrap_or_else(PoisonError::into_inner), view);
    // Freed here, after the lock is released.
    drop(old);
}

fn writing<T>(body: impl FnOnce(&mut Store) -> Result<T, i32>) -> Result<T, i32> {
    let mut store = lock(&STORE);
    let store = store.as_mut().ok_or(EINVAL)?;
    let done = body(store);
    show(Some(store.view()));
    done
}

fn errno(error: std::io::Error) -> i32 {
    error.raw_os_error().unwrap_or(EIO)
}

/// A file's size and time in seconds.
fn stated(path: &[u8]) -> Option<(u64, i64)> {
    let data = std::fs::metadata(OsStr::from_bytes(path)).ok()?;
    let time = data.modified().ok()?.duration_since(UNIX_EPOCH).ok()?;
    data.is_file().then_some((data.len(), i64::try_from(time.as_secs()).ok()?))
}

/// The sizes and times of the files in the recycle bin.
fn binned(dir: &Path, into: &mut HashSet<(u64, i64)>) {
    for entry in std::fs::read_dir(dir).into_iter().flatten().flatten() {
        let path = entry.path();
        if entry.file_type().is_ok_and(|t| t.is_dir()) {
            binned(&path, into);
        } else if let Some(stat) = stated(path.as_os_str().as_bytes()) {
            into.insert(stat);
        }
    }
}

/// Opens the index in `dir`. Without `write`, as in the process for other apps, it is only read,
/// and read again when the writer has changed it.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_documents_NativeDocs_open<'a>(
    env: JNIEnv<'a>, _class: JClass<'a>, dir: JByteArray<'a>, write: jboolean,
) -> jint {
    int_call(|| {
        let dir = bytes(&env, &dir)?;
        let changed = (write == 0).then(|| list_time(&dir)).flatten();
        // Already open: a search mustn't wait for a write that is under way.
        if view().is_some() && (write != 0 || *lock(&READ_AT) == changed) {
            return Ok(0);
        }
        let mut store = lock(&STORE);
        if write == 0 {
            *store = Some(Store::reader(&dir));
            *lock(&READ_AT) = changed;
        } else if !store.as_ref().is_some_and(Store::writes) {
            *store = Some(Store::open(&dir));
        }
        show(store.as_ref().map(Store::view));
        Ok(0)
    })
}

fn list_time(dir: &[u8]) -> Option<SystemTime> {
    let list = Path::new(OsStr::from_bytes(dir)).join("docs.dir");
    std::fs::metadata(list).ok()?.modified().ok()
}

/// Forgets everything that was read and removes `dir`.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_documents_NativeDocs_clear<'a>(
    env: JNIEnv<'a>, _class: JClass<'a>, dir: JByteArray<'a>,
) -> jint {
    int_call(|| {
        let dir = bytes(&env, &dir)?;
        let mut store = lock(&STORE);
        lock(&STAGED).clear();
        // Only the writer may remove it.
        if store.as_ref().is_some_and(|s| !s.writes()) {
            return Err(libc::EROFS);
        }
        *store = None;
        show(None);
        match std::fs::remove_dir_all(OsStr::from_bytes(&dir)) {
            Err(e) if e.kind() != std::io::ErrorKind::NotFound => Err(errno(e)),
            _ => Ok(0),
        }
    })
}

/// Brings the list of documents in line with the name index of `root`. 1 if it changed.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_documents_NativeDocs_sync<'a>(
    env: JNIEnv<'a>, _class: JClass<'a>, root: JByteArray<'a>, read: jboolean,
) -> jint {
    int_call(|| {
        let root = bytes(&env, &root)?;
        confine::check_root(&root)?;
        let index = current_index().ok_or(libc::ENOENT)?;
        let found: Vec<Found> = index.files_ending(DOCUMENT_ENDINGS).into_iter()
            .filter_map(|path| {
                let (size, mtime) = stated(&path)?;
                Some(Found { path, size, mtime })
            })
            .collect();
        let mut bin = HashSet::new();
        for name in [blitz_core::BIN_NAME, blitz_core::OLD_BIN_NAME] {
            binned(&Path::new(OsStr::from_bytes(&root)).join(name), &mut bin);
        }
        writing(|store| store.sync(found, &bin, read != 0).map(jint::from).map_err(errno))
    })
}

/// Up to `most` documents to read, newest first; each one's size and time go into `stats`.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_documents_NativeDocs_pending<'a>(
    env: JNIEnv<'a>, _class: JClass<'a>, most: jint, stats: JLongArray<'a>,
) -> JByteArray<'a> {
    packed_call(&env, || {
        let view = view().ok_or(EINVAL)?;
        let most = usize::try_from(most).map_err(|_| EINVAL)?;
        let pending = view.pending(most);
        let values: Vec<i64> =
            pending.iter().flat_map(|d| [d.size as i64, d.mtime]).collect();
        env.set_long_array_region(&stats, 0, &values).map_err(|_| EIO)?;
        Ok(packed::pack(pending.iter().map(|d| (d.path.as_slice(), 0))))
    })
}

/// Keeps what reading one document gave, its status and each page's text, for
/// [`commit`](Java_app_blitzfiles_documents_NativeDocs_commit) to write.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_documents_NativeDocs_add<'a>(
    mut env: JNIEnv<'a>, _class: JClass<'a>, path: JByteArray<'a>, size: jlong, mtime: jlong,
    status: jint, pages: JObjectArray<'a>,
) -> jint {
    let reading = (|| -> Result<Reading, i32> {
        let path = bytes(&env, &path)?;
        confine::check(&path)?;
        let count = env.get_array_length(&pages).map_err(|_| EIO)?;
        let mut texts = Vec::new();
        for i in 0..count {
            let page = env.get_object_array_element(&pages, i).map_err(|_| EIO)?;
            let page = JString::from(page);
            texts.push(env.get_string(&page).map(String::from).map_err(|_| EIO)?);
            env.delete_local_ref(page).map_err(|_| EIO)?;
        }
        Ok(Reading {
            path,
            size: size as u64,
            mtime,
            status: u8::try_from(status).map_err(|_| EINVAL)?,
            pages: texts,
        })
    })();
    int_call(|| {
        lock(&STAGED).push(reading?);
        Ok(0)
    })
}

/// Writes what has been kept. What can't be written is dropped, to be read again.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_documents_NativeDocs_commit<'a>(
    _env: JNIEnv<'a>, _class: JClass<'a>,
) -> jint {
    int_call(|| {
        let readings = std::mem::take(&mut *lock(&STAGED));
        if readings.is_empty() {
            return Ok(0);
        }
        writing(|store| store.add(readings).map(|_| 0).map_err(errno))
    })
}

/// (PDFs, those searchable, those to be read, documents, bytes on storage, generation).
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_documents_NativeDocs_stats<'a>(
    env: JNIEnv<'a>, _class: JClass<'a>, out: JLongArray<'a>,
) -> jint {
    int_call(|| {
        let view = view().ok_or(EINVAL)?;
        let s = view.stats();
        let values = [s.pdfs, s.ready, s.pending, s.documents, s.bytes].map(|n| n as i64);
        env.set_long_array_region(&out, 0, &values).map_err(|_| EIO)?;
        env.set_long_array_region(&out, 5, &[view.generation as i64]).map_err(|_| EIO)?;
        Ok(0)
    })
}

/// The documents that have the words, best first: an i32 length, a packed list of that length,
/// a page number for each entry, then the word found in each, separated by newlines. Empty if
/// cancelled. `sources`, `limits` and `order` are as `indexSearchFiltered` takes them.
#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_app_blitzfiles_documents_NativeDocs_search<'a>(
    env: JNIEnv<'a>, _class: JClass<'a>, query: JByteArray<'a>, limit: jint, ticket: jint,
    types: jint, sources: JByteArray<'a>, limits: JLongArray<'a>, order: jint,
) -> JByteArray<'a> {
    packed_call(&env, || {
        let query = bytes(&env, &query)?;
        let text = String::from_utf8_lossy(&query);
        let limit = usize::try_from(limit).map_err(|_| EINVAL)?;
        let sources = bytes(&env, &sources)?;
        let sources = source_paths(&sources)?;
        let limited = bounds(&env, &limits)?;
        let limited = (limited != blitz_core::index::Bounds::NONE)
            .then_some((limited.since, limited.until, limited.least, limited.most));
        let none = || 0i32.to_le_bytes().to_vec();
        let Some(view) = view() else { return Ok(none()) };
        cancellable_or(ticket, || 0i32.to_le_bytes().to_vec(), |index, cancel| {
            let query = Query {
                text: &text,
                order: order as u8,
                bounds: limited.map(|(a, b, c, d)| (a, b, c as u64, d as u64)),
                // Room for those that have gone or that the filter drops.
                limit: limit.saturating_mul(2),
            };
            let hits = search(&view, &query, cancel);
            let paths = packed::pack(hits.iter().map(|h| (h.doc.path.as_slice(), 0)));
            let filter = Filter { types: types as u32, sources: &sources, stated: None };
            let keep = index.passing(&paths, &filter);
            let kept: Vec<_> = hits.iter().zip(keep).filter(|(_, k)| *k).map(|(h, _)| h)
                .take(limit).collect();
            let list = packed::pack(kept.iter().map(|h| (h.doc.path.as_slice(), 0)));
            let mut out = (list.len() as i32).to_le_bytes().to_vec();
            out.extend_from_slice(&list);
            out.extend(kept.iter().map(|h| h.page));
            for hit in kept {
                out.extend_from_slice(&hit.term);
                out.push(b'\n');
            }
            out
        })
    })
}

/// The groups: i32 count; for each its key, its name, i32 members, and for each member its
/// path, i64 size and i64 time. Each text is an i32 length and UTF-8 or path bytes.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_documents_NativeDocs_groups<'a>(
    env: JNIEnv<'a>, _class: JClass<'a>, use_text: jboolean,
) -> JByteArray<'a> {
    packed_call(&env, || {
        let view = view().ok_or(EINVAL)?;
        let found = groups::find(&view, use_text != 0);
        let mut out = Vec::new();
        let text = |out: &mut Vec<u8>, text: &[u8]| {
            out.extend_from_slice(&(text.len() as i32).to_le_bytes());
            out.extend_from_slice(text);
        };
        out.extend_from_slice(&(found.len() as i32).to_le_bytes());
        for group in found {
            text(&mut out, group.key.as_bytes());
            text(&mut out, group.name.as_bytes());
            let members: Vec<_> = group.members.iter().filter_map(|&id| view.doc(id)).collect();
            out.extend_from_slice(&(members.len() as i32).to_le_bytes());
            for doc in members {
                text(&mut out, &doc.path);
                out.extend_from_slice(&(doc.size as i64).to_le_bytes());
                out.extend_from_slice(&doc.mtime.to_le_bytes());
            }
        }
        Ok(out)
    })
}
