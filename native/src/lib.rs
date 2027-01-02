//! JNI glue between `app.blitzfiles.NativeCore` and `blitz-core`.
//!
//! Every body runs inside `catch_unwind`. Failures become -EIO (or a more specific -errno), as a
//! packed error where the return type is a byte array. Nothing here unwraps.

mod archive;
mod cleanup;
mod confine;
mod docs;
mod ops;
mod similar;
mod text;
mod volumes;

use std::os::unix::ffi::OsStrExt;
use std::os::fd::IntoRawFd;
use blitz_core::index::{count_stated, search_stated, Bounds, Filter, Order, Part, Search, StatCache};
use blitz_core::{folder_totals, list_dir, packed, sort_listing, stat_entries, Index};
use jni::objects::{JByteArray, JClass, JLongArray};
use jni::sys::{jboolean, jint};
use jni::JNIEnv;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicBool, AtomicI32, Ordering};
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

/// The sizes and times read while searching, for each index they were read for.
static STATS: LazyLock<Mutex<Vec<(Weak<Index>, Arc<StatCache>)>>> = LazyLock::new(Default::default);
/// The latest [`folderSizes`] that is to stop.
static SIZES_CANCELLED: AtomicI32 = AtomicI32::new(0);
static SIZES: LazyLock<Mutex<Vec<(i32, Arc<AtomicBool>)>>> = LazyLock::new(Default::default);

fn stat_cache(index: &Arc<Index>) -> Arc<StatCache> {
    let mut held = lock(&STATS);
    // Those of indexes that have gone go with them.
    held.retain(|(of, _)| of.strong_count() > 0);
    let wanted = Arc::downgrade(index);
    if let Some((_, cache)) = held.iter().find(|(of, _)| of.ptr_eq(&wanted)) {
        return cache.clone();
    }
    let cache = Arc::new(StatCache::new(index));
    held.push((wanted, cache.clone()));
    cache
}

/// The phone's index and each card's and drive's, as `body` searches them.
fn with_parts<T>(index: &Arc<Index>, body: impl FnOnce(&[Part]) -> T) -> T {
    let cards = volumes::indexes();
    // The test build's pretend card lies inside internal storage.
    let roots: Vec<&[u8]> = cards.iter().map(|(root, _)| root.as_slice()).collect();
    let all = || std::iter::once(index).chain(cards.iter().map(|(_, index)| index));
    let caches: Vec<Arc<StatCache>> = all().map(stat_cache).collect();
    let parts: Vec<Part> = all()
        .zip(&caches)
        .enumerate()
        .map(|(n, (index, stats))| Part { index, stats, skip: if n == 0 { &roots } else { &[] } })
        .collect();
    body(&parts)
}

/// (since, until, least, most) as Java passes them; an empty array asks for nothing.
fn bounds(env: &JNIEnv, array: &JLongArray) -> Result<Bounds, i32> {
    if env.get_array_length(array).map_err(|_| EIO)? != 4 {
        return Ok(Bounds::NONE);
    }
    let mut values = [0i64; 4];
    env.get_long_array_region(array, 0, &mut values).map_err(|_| EIO)?;
    let [since, until, least, most] = values;
    Ok(Bounds { since, until, least, most })
}

/// Folder paths, each ended by a zero byte.
fn source_paths(sources: &[u8]) -> Result<Vec<&[u8]>, i32> {
    let sources: Vec<&[u8]> = sources.split(|&b| b == 0).filter(|s| !s.is_empty()).collect();
    for source in &sources {
        confine::check(source)?;
    }
    Ok(sources)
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

/// What a refresh returns when the walk found what is indexed: nothing was written. The engine's
/// callers know it as `NativeCore.UNCHANGED`; no errno is as large.
pub(crate) const UNCHANGED: jint = jint::MIN;

/// Whether a walk that found `next` has nothing to do: `current` holds it, and so does `cache`.
pub(crate) fn unchanged(current: &Index, next: &Index, cache: &[u8]) -> bool {
    current.same(next) && std::path::Path::new(std::ffi::OsStr::from_bytes(cache)).exists()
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
        if current_index().is_some_and(|current| unchanged(&current, &index, &config.cache)) {
            // What was read of the entries may still have changed: it is read again when asked.
            lock(&STATS).clear();
            return Ok(UNCHANGED);
        }
        set_index(index);
        if let Err(error) = current_index().ok_or(EIO)?.save(&config.cache) {
            // Without the old file, the next walk can't find nothing to do.
            let _ = std::fs::remove_file(std::ffi::OsStr::from_bytes(&config.cache));
            return Err(error);
        }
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
    cancellable_or(ticket, packed::empty, search)
}

/// [`cancellable`] for any answer; `none` is it without an index, or if already cancelled.
fn cancellable_or<T>(
    ticket: jint,
    none: fn() -> T,
    search: impl FnOnce(&Arc<Index>, &AtomicBool) -> T,
) -> Result<T, i32> {
    let cancel = Arc::new(AtomicBool::new(false));
    {
        // Checked and registered under one lock, so no cancel can fall between the two.
        let mut tickets = lock(&TICKETS);
        if tickets.cancelled_up_to.is_some_and(|max| ticket <= max) {
            return Ok(none());
        }
        tickets.running.push((ticket, cancel.clone()));
    }
    let index = current_index();
    let result = catch_unwind(AssertUnwindSafe(|| match index {
        Some(index) => search(&index, &cancel),
        None => none(),
    }));
    lock(&TICKETS).running.retain(|(_, flag)| !Arc::ptr_eq(flag, &cancel));
    result.map_err(|_| EIO)
}

/// `sources` is folder paths, each ended by a zero byte. `bounds` is empty, or (since, until,
/// least, most) for times and sizes, which are read from storage. `order` is 0 for best match, 1
/// for newest and 2 for largest. Without words it lists what passes, newest first, and
/// without `hidden` leaves hidden files out of that.
#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_app_blitzfiles_NativeCore_indexSearchFiltered<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    query: JByteArray<'a>,
    limit: jint,
    ticket: jint,
    types: jint,
    sources: JByteArray<'a>,
    limits: JLongArray<'a>,
    order: jint,
    hidden: jboolean,
) -> JByteArray<'a> {
    packed_call(&env, || {
        let query = bytes(&env, &query)?;
        let limit = usize::try_from(limit).map_err(|_| EIO)?;
        let sources = bytes(&env, &sources)?;
        let sources = source_paths(&sources)?;
        let bounds = bounds(&env, &limits)?;
        let order = match order {
            1 => Order::Newest,
            2 => Order::Largest,
            _ => Order::Best,
        };
        let types = types as u32;
        let words = query.iter().any(|&b| !b.is_ascii_whitespace() && b != b'/');
        cancellable(ticket, |index, cancel| {
            // Nothing to read: ranked as ever.
            if words && order == Order::Best && bounds == Bounds::NONE {
                let filter = Filter { types, sources: &sources, stated: None };
                return volumes::search(index, &query, limit, |index| {
                    index.search_filtered(&query, limit, &filter, cancel)
                });
            }
            let search = Search {
                query: &query,
                limit,
                types,
                sources: &sources,
                bounds,
                order,
                hidden: hidden != 0,
            };
            with_parts(index, |parts| search_stated(parts, &search, cancel))
        })
    })
}

/// How many entries the search of `indexSearchFiltered` would list with no limit, or -1 if it
/// was cancelled or has no index.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeCore_indexCount<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    query: JByteArray<'a>,
    ticket: jint,
    types: jint,
    sources: JByteArray<'a>,
    hidden: jboolean,
) -> jint {
    int_call(|| {
        let query = bytes(&env, &query)?;
        let sources = bytes(&env, &sources)?;
        let sources = source_paths(&sources)?;
        cancellable_or(ticket, || -1, |index, cancel| {
            let search = Search {
                query: &query,
                limit: usize::MAX,
                types: types as u32,
                sources: &sources,
                bounds: Bounds::NONE,
                order: Order::Best,
                hidden: hidden != 0,
            };
            with_parts(index, |parts| count_stated(parts, &search, cancel))
                .and_then(|count| i32::try_from(count).ok())
                .unwrap_or(-1)
        })
    })
}

/// The bytes each folder of `listing` holds, into `out`, one for each entry: -1 for what isn't a
/// folder, and for a folder that `folderSizesCancel` cut short.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeCore_folderSizes<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    dir: JByteArray<'a>,
    listing: JByteArray<'a>,
    hidden: jboolean,
    job: jint,
    out: JLongArray<'a>,
) -> jint {
    int_call(|| {
        let dir = bytes(&env, &dir)?;
        let listing = bytes(&env, &listing)?;
        confine::check(&dir)?;
        confine::check_entries(&dir, &listing)?;
        let entries = packed::Reader::new(&listing).ok_or(EINVAL)?;
        let folders: Vec<(usize, &[u8])> = (0..entries.count())
            .filter(|&i| entries.kind(i) == Some(packed::EntryType::Directory as u8))
            .filter_map(|i| Some((i, entries.name(i)?)))
            .collect();
        let mut values = vec![-1i64; entries.count()];
        let cancel = Arc::new(AtomicBool::new(false));
        {
            // Checked and registered under one lock, so no cancel can fall between the two.
            let mut running = lock(&SIZES);
            if job > SIZES_CANCELLED.load(Ordering::Relaxed) {
                running.push((job, cancel.clone()));
            } else {
                cancel.store(true, Ordering::Relaxed);
            }
        }
        let names: Vec<&[u8]> = folders.iter().map(|&(_, name)| name).collect();
        let totals = folder_totals(&dir, &names, hidden != 0, &cancel);
        lock(&SIZES).retain(|(_, flag)| !Arc::ptr_eq(flag, &cancel));
        for (&(i, _), total) in folders.iter().zip(totals) {
            values[i] = total;
        }
        env.set_long_array_region(&out, 0, &values).map_err(|_| EIO)?;
        Ok(0)
    })
}

/// Stops every `folderSizes` whose job is less than or equal to `job`.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeCore_folderSizesCancel<'a>(
    _env: JNIEnv<'a>,
    _class: JClass<'a>,
    job: jint,
) {
    let _ = catch_unwind(|| {
        let running = lock(&SIZES);
        SIZES_CANCELLED.fetch_max(job, Ordering::Relaxed);
        for (of, flag) in running.iter() {
            if *of <= job {
                flag.store(true, Ordering::Relaxed);
            }
        }
    });
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeCore_sortListing<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    listing: JByteArray<'a>,
    by: jint,
    descending: jboolean,
    flags: jint,
    stats: JLongArray<'a>,
) -> JByteArray<'a> {
    packed_call(&env, || {
        let listing = bytes(&env, &listing)?;
        let len = usize::try_from(env.get_array_length(&stats).map_err(|_| EIO)?).map_err(|_| EIO)?;
        let mut values = vec![0i64; len];
        env.get_long_array_region(&stats, 0, &mut values).map_err(|_| EIO)?;
        let sorted = sort_listing(&listing, by, descending != 0, flags, &mut values);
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

/// How many entries the index has in the folder at `path`, or -1 where it can't say.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeCore_indexCountIn(
    env: JNIEnv,
    _class: JClass,
    path: JByteArray,
    flags: jint,
) -> jint {
    int_call(|| {
        let path = bytes(&env, &path)?;
        confine::check(&path)?;
        current_index()
            .and_then(|index| index.count_in(&path, flags & FLAG_SHOW_HIDDEN != 0))
            .map(|count| count.min(jint::MAX as usize) as jint)
            .ok_or(libc::ENOENT)
    })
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
