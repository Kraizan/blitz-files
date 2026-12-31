//! JNI for `app.blitzfiles.search.NativeSearch`: the second look, after the exact search, for
//! names with typos and for where a download came from.

use crate::{bounds, bytes, cancellable, confine, current_index, int_call, lock, packed_call};
use crate::{source_paths, stat_cache, volumes, STATS};
use blitz_core::index::{explains, ranges, Bounds, ExtraSource, Extras, Filter};
use jni::objects::{JByteArray, JClass, JIntArray, JLongArray};
use jni::sys::jint;
use jni::JNIEnv;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::{Arc, LazyLock, Mutex};

/// Where downloads came from, as words of their entries.
static EXTRAS: LazyLock<Mutex<Arc<ExtraSource>>> = LazyLock::new(Default::default);

/// Keeps `words`, a packed list, as extra words of the files in `paths`, a packed list of full
/// paths in the same order.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_search_NativeSearch_setExtras<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    paths: JByteArray<'a>,
    words: JByteArray<'a>,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        let (Ok(paths), Ok(words)) = (bytes(&env, &paths), bytes(&env, &words)) else { return };
        if confine::check_entries(b"", &paths).is_err() {
            return;
        }
        let next = Arc::new(ExtraSource::new(paths, words));
        // Worked out here, so that the first search doesn't have to.
        if let Some(index) = current_index() {
            next.of(&index);
        }
        *lock(&EXTRAS) = next;
    }));
}

/// The arguments of `indexSearchFiltered`, then how many it found and how many fill a screen.
/// `split[0]` is set to the number of entries ahead of the similar names.
#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_app_blitzfiles_search_NativeSearch_similar<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    query: JByteArray<'a>,
    limit: jint,
    ticket: jint,
    types: jint,
    sources: JByteArray<'a>,
    limits: JLongArray<'a>,
    exact: jint,
    screenful: jint,
    split: JIntArray<'a>,
) -> JByteArray<'a> {
    let mut extra = 0;
    let found = packed_call(&env, || {
        let query = bytes(&env, &query)?;
        let count = |n: jint| usize::try_from(n).map_err(|_| crate::EIO);
        let (limit, exact, screenful) = (count(limit)?, count(exact)?, count(screenful)?);
        let sources = bytes(&env, &sources)?;
        let sources = source_paths(&sources)?;
        let bounds = bounds(&env, &limits)?;
        let extras = lock(&EXTRAS).clone();
        cancellable(ticket, |index, cancel| {
            let types = types as u32;
            let stats = (bounds != Bounds::NONE).then(|| stat_cache(index));
            let stated = stats.as_deref().map(|stats| (&bounds, stats));
            let filter = Filter { types, sources: &sources, stated };
            let extras = extras.of(index);
            let found =
                index.similar(&query, limit, &filter, &extras, exact, screenful, cancel);
            extra = found.extra as jint;
            // Cards and drives have no origins.
            volumes::also_similar(found.paths, limit, |volume, more| {
                let none = Extras::default();
                let stats = (bounds != Bounds::NONE).then(|| stat_cache(volume));
                let stated = stats.as_deref().map(|stats| (&bounds, stats));
                let filter = Filter { types, sources: &sources, stated };
                volume.similar(&query, limit, &filter, &none, exact + more, screenful, cancel).paths
            })
        })
    });
    // Left at zero if it can't be written.
    let _ = env.set_int_array_region(&split, 0, &[extra]);
    found
}

/// Drops the sizes and times read while searching: storage may have changed since.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_search_NativeSearch_forgetFiles<'a>(
    _env: JNIEnv<'a>,
    _class: JClass<'a>,
) {
    let _ = catch_unwind(|| lock(&STATS).clear());
}

/// The letters of `name` to mark for `query`, as (from, to) pairs of the Java string.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_search_NativeSearch_ranges<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    name: JByteArray<'a>,
    query: JByteArray<'a>,
) -> JIntArray<'a> {
    catch_unwind(AssertUnwindSafe(|| {
        let name = bytes(&env, &name).ok()?;
        let query = bytes(&env, &query).ok()?;
        let found: Vec<jint> = ranges(&String::from_utf8_lossy(&name), &query)
            .into_iter()
            .map(|at| at as jint)
            .collect();
        let out = env.new_int_array(found.len() as jint).ok()?;
        env.set_int_array_region(&out, 0, &found).ok()?;
        Some(out)
    }))
    .ok()
    .flatten()
    .unwrap_or_default()
}

/// Which line of `told` accounts for a word that `name` lacks, or -1.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_search_NativeSearch_explains<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    name: JByteArray<'a>,
    told: JByteArray<'a>,
    query: JByteArray<'a>,
) -> jint {
    let line = int_call(|| {
        let text = |array: &JByteArray| {
            bytes(&env, array).map(|b| String::from_utf8_lossy(&b).into_owned())
        };
        let query = bytes(&env, &query)?;
        let line = explains(&text(&name)?, &text(&told)?, &query);
        Ok(line.map_or(-1, |line| line as i32))
    });
    line.max(-1)
}
