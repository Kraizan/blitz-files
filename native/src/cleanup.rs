//! JNI for `app.blitzfiles.NativeCleanup`, over `blitz_core::cleanup`. A scan is a handle: the
//! survey first, then the duplicates among what it found, either stopped by `cancel`.

use crate::{bytes, confine, lock};
use blitz_core::cleanup::{self, Candidate, Found, Limits};
use blitz_core::packed;
use jni::objects::{JByteArray, JClass};
use jni::sys::jlong;
use jni::JNIEnv;
use std::collections::HashMap;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use std::sync::{Arc, LazyLock, Mutex};

#[derive(Default)]
struct Scan {
    cancel: AtomicBool,
    candidates: Mutex<Vec<Candidate>>,
    photos: Mutex<Vec<Found>>,
}

static SCANS: LazyLock<Mutex<HashMap<i64, Arc<Scan>>>> = LazyLock::new(Default::default);
static NEXT: AtomicI64 = AtomicI64::new(1);

fn scan(handle: jlong) -> Option<Arc<Scan>> {
    lock(&SCANS).get(&handle).cloned()
}

/// u32 length, a packed list of full paths, then for each i64 size, i64 time and i32 set.
fn section<'a>(out: &mut Vec<u8>, files: impl Iterator<Item = (&'a Found, u32)> + Clone) {
    let list = packed::pack(files.clone().map(|(f, _)| (f.path.as_slice(), 0u8)));
    out.extend_from_slice(&(list.len() as u32).to_le_bytes());
    out.extend_from_slice(&list);
    for (found, set) in files {
        out.extend_from_slice(&(found.size as i64).to_le_bytes());
        out.extend_from_slice(&found.time.to_le_bytes());
        out.extend_from_slice(&set.to_le_bytes());
    }
}

/// Null if cancelled, refused or failed.
fn answer<'a>(env: &JNIEnv<'a>, body: impl FnOnce() -> Option<Vec<u8>>) -> JByteArray<'a> {
    catch_unwind(AssertUnwindSafe(|| env.byte_array_from_slice(&body()?).ok()))
        .ok()
        .flatten()
        .unwrap_or_else(|| {
            let _ = catch_unwind(AssertUnwindSafe(|| env.exception_clear()));
            JByteArray::default()
        })
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeCleanup_start<'a>(
    _env: JNIEnv<'a>,
    _class: JClass<'a>,
) -> jlong {
    catch_unwind(|| {
        let handle = NEXT.fetch_add(1, Ordering::Relaxed);
        lock(&SCANS).insert(handle, Arc::default());
        handle
    })
    .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeCleanup_cancel<'a>(
    _env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
) {
    let _ = catch_unwind(|| {
        if let Some(scan) = lock(&SCANS).remove(&handle) {
            scan.cancel.store(true, Ordering::Relaxed);
        }
    });
}

/// Four sections: large files, old downloads, app installers, other old files.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeCleanup_survey<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
    root: JByteArray<'a>,
    downloads: JByteArray<'a>,
    large: jlong,
    old_before: jlong,
    unused_before: jlong,
    least_duplicate: jlong,
) -> JByteArray<'a> {
    answer(&env, || {
        let scan = scan(handle)?;
        let root = bytes(&env, &root).ok()?;
        let downloads = bytes(&env, &downloads).ok()?;
        // Internal storage, a card or a drive.
        confine::check(&root).ok()?;
        let limits = Limits {
            large: large.max(0) as u64,
            old_before,
            unused_before,
            least_duplicate: least_duplicate.max(1) as u64,
        };
        let found = cleanup::survey(&root, &downloads, &limits, &scan.cancel)?;
        let mut out = Vec::new();
        for list in [&found.large, &found.old, &found.apks, &found.unused] {
            section(&mut out, list.iter().map(|f| (f, 0)));
        }
        // Every volume surveyed adds to them.
        lock(&scan.candidates).extend(found.candidates);
        lock(&scan.photos).extend(found.photos);
        Some(out)
    })
}

/// Stands for the files the duplicates would be looked for among, or 0.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeCleanup_duplicatesKey<'a>(
    _env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
) -> jlong {
    catch_unwind(|| {
        scan(handle).map(|scan| cleanup::candidates_key(&lock(&scan.candidates)) as i64)
    })
    .ok()
    .flatten()
    .unwrap_or(0)
}

/// One section: the identical files, each with its set's number.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeCleanup_duplicates<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
) -> JByteArray<'a> {
    answer(&env, || {
        let scan = scan(handle)?;
        let candidates = std::mem::take(&mut *lock(&scan.candidates));
        let found = cleanup::duplicates(&candidates, &scan.cancel)?;
        let mut out = Vec::new();
        section(&mut out, found.iter().map(|(f, set)| (f, *set)));
        Some(out)
    })
}

/// One section: the photos of what was surveyed, handed over once.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeCleanup_photos<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
) -> JByteArray<'a> {
    answer(&env, || {
        let scan = scan(handle)?;
        let found = std::mem::take(&mut *lock(&scan.photos));
        let mut out = Vec::new();
        section(&mut out, found.iter().map(|f| (f, 0)));
        Some(out)
    })
}

/// The bytes in the bin, or -1.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeCleanup_binBytes<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    root: JByteArray<'a>,
) -> jlong {
    catch_unwind(AssertUnwindSafe(|| {
        let root = bytes(&env, &root).ok()?;
        confine::check(&root).ok()?;
        cleanup::bin_bytes(&root, &AtomicBool::new(false)).map(|b| b as i64)
    }))
    .ok()
    .flatten()
    .unwrap_or(-1)
}
