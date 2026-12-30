//! JNI glue between `app.blitzfiles.NativeCore` and `blitz-core`.
//!
//! Every body runs inside `catch_unwind`. Failures become -EIO (or a more specific -errno), as a
//! packed error where the return type is a byte array. Nothing here unwraps.

mod archive;
mod cleanup;
mod confine;
mod ops;
mod similar;
mod text;
mod volumes;

use std::os::unix::ffi::OsStrExt;
use std::os::fd::IntoRawFd;
use blitz_core::index::Filter;
use blitz_core::{list_dir, packed, sort_listing, stat_entries, Index};
use jni::objects::{JByteArray, JClass, JLongArray};
use jni::sys::{jboolean, jint, jlong};
use jni::JNIEnv;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, LazyLock, Mutex, MutexGuard, PoisonError, RwLock, Weak};

const EIO: i32 = 5;
const EINVAL: i32 = 22;
const BUILD_THREADS: usize = 8;
/// NativeCore.kt's flag of the same name.
const FLAG_SHOW_HIDDEN: jint = 1;

/// What `indexRefresh` builds and where it saves it.
#[derive(Clone)]
struct Config {
    root: Vec<u8>,
    cache: Vec<u8>,
}

#[derive(Default)]
struct Tickets {
    running: Vec<(i32, Arc<AtomicBool>)>,
    /// Every ticket up to and including this one is cancelled.
    cancelled_up_to: Option<i32>,
}

static INDEX: LazyLock<RwLock<Option<Arc<Index>>>> = LazyLock::new(Default::default);
static CONFIG: LazyLock<Mutex<Option<Config>>> = LazyLock::new(Default::default);
static TICKETS: LazyLock<Mutex<Tickets>> = LazyLock::new(Default::default);
/// One refresh at a time, so two saves never share the temporary file.
static REFRESH: LazyLock<Mutex<()>> = LazyLock::new(Default::default);

/// The files that have a time, for searches filtered by it or listing the newest.
struct Dated {
    key: i64,
    /// A packed list of full paths, newest first.
    paths: Arc<Vec<u8>>,
    /// Where those are in an index, kept until there is a newer index.
    found: Option<(Weak<Index>, Arc<Vec<u32>>)>,
}

static DATED: LazyLock<Mutex<Option<Dated>>> = LazyLock::new(Default::default);

/// The entries of `index` for the list stored under `key`, or None if that isn't the stored one.
fn dated(index: &Arc<Index>, key: i64) -> Option<Arc<Vec<u32>>> {
    let paths = {
        let slot = lock(&DATED);
        let dated = slot.as_ref().filter(|d| d.key == key)?;
        if let Some((for_index, ids)) = &dated.found {
            if for_index.ptr_eq(&Arc::downgrade(index)) {
                return Some(ids.clone());
            }
        }
        dated.paths.clone()
    };
    // Not under the lock: the main thread may be dropping or replacing the list.
    let ids = Arc::new(index.locate(&paths));
    if let Some(dated) = lock(&DATED).as_mut().filter(|d| Arc::ptr_eq(&d.paths, &paths)) {
        dated.found = Some((Arc::downgrade(index), ids.clone()));
    }
    Some(ids)
}

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}

fn current_index() -> Option<Arc<Index>> {
    INDEX.read().unwrap_or_else(PoisonError::into_inner).clone()
}

fn set_index(index: Index) {
    let old = INDEX
        .write()
        .unwrap_or_else(PoisonError::into_inner)
        .replace(Arc::new(index));
    // Freed here, after the lock is released.
    drop(old);
}

fn bytes(env: &JNIEnv, array: &JByteArray) -> Result<Vec<u8>, i32> {
    env.convert_byte_array(array).map_err(|_| EIO)
}

/// Runs `body` and returns its packed list to Java. Returns null only if Java can't allocate.
fn packed_call<'a>(
    env: &JNIEnv<'a>,
    body: impl FnOnce() -> Result<Vec<u8>, i32>,
) -> JByteArray<'a> {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let list = body().unwrap_or_else(packed::error);
        env.byte_array_from_slice(&list).ok()
    }));
    if let Ok(Some(array)) = result {
        return array;
    }
    catch_unwind(AssertUnwindSafe(|| {
        // No further JNI allocation is allowed while an exception is pending.
        let _ = env.exception_clear();
        env.byte_array_from_slice(&packed::error(EIO)).ok()
    }))
    .ok()
    .flatten()
    .unwrap_or_default()
}

/// Runs `body` and returns its value, or -errno.
fn int_call(body: impl FnOnce() -> Result<i32, i32>) -> jint {
    match catch_unwind(AssertUnwindSafe(body)) {
        Ok(Ok(value)) => value,
        Ok(Err(errno)) => -errno,
        Err(_) => -EIO,
    }
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeCore_listDir<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    path: JByteArray<'a>,
    flags: jint,
) -> JByteArray<'a> {
    packed_call(&env, || {
        let path = bytes(&env, &path)?;
        confine::check(&path)?;
        Ok(list_dir(&path, flags & FLAG_SHOW_HIDDEN != 0))
    })
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeCore_statEntries<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    dir: JByteArray<'a>,
    listing: JByteArray<'a>,
    from: jint,
    count: jint,
    out: JLongArray<'a>,
) -> jint {
    int_call(|| {
        let from = usize::try_from(from).map_err(|_| EIO)?;
        let count = usize::try_from(count).map_err(|_| EIO)?;
        let out_len = usize::try_from(env.get_array_length(&out).map_err(|_| EIO)?).map_err(|_| EIO)?;
        let dir = bytes(&env, &dir)?;
        let listing = bytes(&env, &listing)?;
        confine::check(&dir)?;
        confine::check_entries(&dir, &listing)?;
        let mut values = vec![0i64; out_len.min(count.saturating_mul(2))];
        let written = stat_entries(&dir, &listing, from, count, &mut values);
        if written > 0 {
            let filled = values.get(..written as usize * 2).ok_or(EIO)?;
            env.set_long_array_region(&out, 0, filled).map_err(|_| EIO)?;
        }
        Ok(written)
    })
}

/// A read-only descriptor of an ordinary file, for the caller to close, or -errno. Java opens
/// by String only, which not every name is.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeCore_openRead<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    path: JByteArray<'a>,
) -> jint {
    int_call(|| {
        let path = bytes(&env, &path)?;
        confine::check_read(&path)?;
        let path = std::path::Path::new(std::ffi::OsStr::from_bytes(&path));
        let errno = |e: std::io::Error| e.raw_os_error().unwrap_or(EIO);
        // Opening a pipe would wait for ever.
        if !std::fs::metadata(path).map_err(errno)?.is_file() {
            return Err(EIO);
        }
        Ok(std::fs::File::open(path).map_err(errno)?.into_raw_fd())
    })
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeCore_indexOpen<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    cache_file: JByteArray<'a>,
    root: JByteArray<'a>,
) -> jint {
    int_call(|| {
        let cache = bytes(&env, &cache_file)?;
        let root = bytes(&env, &root)?;
        confine::check_root(&root)?;
        // Stored first: a missing or bad cache must still leave `indexRefresh` able to build.
        *lock(&CONFIG) = Some(Config { root: root.clone(), cache: cache.clone() });
        match Index::load(&cache, &root) {
            Ok(index) => {
                let count = index.len() as i32;
                set_index(index);
                Ok(count)
            }
            Err(_) => Ok(0),
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeCore_indexRefresh<'a>(
    _env: JNIEnv<'a>,
    _class: JClass<'a>,
) -> jint {
    int_call(|| {
        let _one_at_a_time = lock(&REFRESH);
        let config = lock(&CONFIG).clone().ok_or(EINVAL)?;
        let index = Index::build(&config.root, BUILD_THREADS)?;
        let count = i32::try_from(index.len()).map_err(|_| EIO)?;
        set_index(index);
        current_index().ok_or(EIO)?.save(&config.cache)?;
        Ok(count)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeCore_indexSearch<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    query: JByteArray<'a>,
    limit: jint,
    ticket: jint,
) -> JByteArray<'a> {
    packed_call(&env, || {
        let query = bytes(&env, &query)?;
        let limit = usize::try_from(limit).map_err(|_| EIO)?;
        cancellable(ticket, |index, cancel| {
            volumes::search(index, &query, limit, |index| index.search(&query, limit, cancel))
        })
    })
}

/// Runs a search of the current index that `indexCancel` can stop.
fn cancellable(
    ticket: jint,
    search: impl FnOnce(&Arc<Index>, &AtomicBool) -> Vec<u8>,
) -> Result<Vec<u8>, i32> {
    let cancel = Arc::new(AtomicBool::new(false));
    {
        // Checked and registered under one lock, so no cancel can fall between the two.
        let mut tickets = lock(&TICKETS);
        if tickets.cancelled_up_to.is_some_and(|max| ticket <= max) {
            return Ok(packed::empty());
        }
        tickets.running.push((ticket, cancel.clone()));
    }
    let index = current_index();
    let result = catch_unwind(AssertUnwindSafe(|| match index {
        Some(index) => search(&index, &cancel),
        None => packed::empty(),
    }));
    lock(&TICKETS).running.retain(|(_, flag)| !Arc::ptr_eq(flag, &cancel));
    result.map_err(|_| EIO)
}

/// `sources` is folder paths, each ended by a zero byte. `dates` names the list given to
/// `indexDates`, or is negative for a search that needs no times.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeCore_indexSearchFiltered<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    query: JByteArray<'a>,
    limit: jint,
    ticket: jint,
    types: jint,
    sources: JByteArray<'a>,
    dates: jlong,
) -> JByteArray<'a> {
    packed_call(&env, || {
        let query = bytes(&env, &query)?;
        let limit = usize::try_from(limit).map_err(|_| EIO)?;
        let sources = bytes(&env, &sources)?;
        let sources: Vec<&[u8]> = sources.split(|&b| b == 0).filter(|s| !s.is_empty()).collect();
        for source in &sources {
            confine::check(source)?;
        }
        cancellable(ticket, |index, cancel| {
            let ids = if dates < 0 { None } else { dated(index, dates) };
            if dates >= 0 && ids.is_none() {
                return packed::empty();
            }
            let filter = Filter {
                types: types as u32,
                sources: &sources,
                dated: ids.as_deref().map(Vec::as_slice),
            };
            // Cards and drives have no source folders, and no file times to filter by.
            if !sources.is_empty() || dates >= 0 {
                return index.search_filtered(&query, limit, &filter, cancel);
            }
            volumes::search(index, &query, limit, |index| {
                index.search_filtered(&query, limit, &filter, cancel)
            })
        })
    })
}

/// Keeps `paths`, a packed list of full paths newest first, under `key`. An empty array drops it.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeCore_indexDates<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    key: jlong,
    paths: JByteArray<'a>,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        let Ok(paths) = bytes(&env, &paths) else { return };
        if !paths.is_empty() && confine::check_entries(b"", &paths).is_err() {
            return;
        }
        let next = (!paths.is_empty()).then(|| Dated { key, paths: Arc::new(paths), found: None });
        *lock(&DATED) = next;
    }));
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeCore_sortListing<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    listing: JByteArray<'a>,
    by: jint,
    descending: jboolean,
    stats: JLongArray<'a>,
) -> JByteArray<'a> {
    packed_call(&env, || {
        let listing = bytes(&env, &listing)?;
        let len = usize::try_from(env.get_array_length(&stats).map_err(|_| EIO)?).map_err(|_| EIO)?;
        let mut values = vec![0i64; len];
        env.get_long_array_region(&stats, 0, &mut values).map_err(|_| EIO)?;
        let sorted = sort_listing(&listing, by, descending != 0, &mut values);
        env.set_long_array_region(&stats, 0, &values).map_err(|_| EIO)?;
        Ok(sorted)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeCore_indexCancel<'a>(
    _env: JNIEnv<'a>,
    _class: JClass<'a>,
    ticket: jint,
) {
    let _ = catch_unwind(|| {
        let mut tickets = lock(&TICKETS);
        tickets.cancelled_up_to = tickets.cancelled_up_to.max(Some(ticket));
        for (running, flag) in &tickets.running {
            if *running <= ticket {
                flag.store(true, Ordering::Relaxed);
            }
        }
    });
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeCore_indexList<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    path: JByteArray<'a>,
    flags: jint,
) -> JByteArray<'a> {
    packed_call(&env, || {
        let path = bytes(&env, &path)?;
        confine::check(&path)?;
        current_index()
            .and_then(|index| index.list(&path, flags & FLAG_SHOW_HIDDEN != 0))
            .ok_or(libc::ENOENT)
    })
}
