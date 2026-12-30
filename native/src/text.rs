//! JNI glue between `app.blitzfiles.view.text.NativeText` and `blitz_core::text`. Every body
//! runs inside `catch_unwind`; nothing here unwraps.

use crate::confine;
use blitz_core::text::{Encoding, OpenError, Row, Shape, TextFile};
use jni::objects::{JByteArray, JClass, JLongArray};
use jni::sys::{jboolean, jint, jlong};
use jni::JNIEnv;
use std::collections::HashMap;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Arc, LazyLock, Mutex, PoisonError};

/// NativeText.kt's constants of the same names.
const NOT_TEXT: jlong = -10_000;
const SHAPE_CSV: jint = 1;
const SHAPE_TSV: jint = 2;
const INFO_FIELDS: usize = 7;

static FILES: LazyLock<Mutex<HashMap<jlong, Arc<TextFile>>>> = LazyLock::new(Default::default);
static LAST: AtomicI64 = AtomicI64::new(0);

fn files() -> std::sync::MutexGuard<'static, HashMap<jlong, Arc<TextFile>>> {
    FILES.lock().unwrap_or_else(PoisonError::into_inner)
}

/// The file behind `handle`. A call keeps it open even if it is closed meanwhile.
fn file(handle: jlong) -> Option<Arc<TextFile>> {
    files().get(&handle).cloned()
}

fn guarded<T>(failed: T, body: impl FnOnce() -> T) -> T {
    catch_unwind(AssertUnwindSafe(body)).unwrap_or(failed)
}

/// A handle above zero, or -errno, or NOT_TEXT.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_view_text_NativeText_open<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    path: JByteArray<'a>,
    shape: jint,
) -> jlong {
    let failed = -jlong::from(libc::EIO);
    guarded(failed, || {
        let Ok(path) = env.convert_byte_array(&path) else { return failed };
        if let Err(errno) = confine::check_read(&path) {
            return -jlong::from(errno);
        }
        let shape = match shape {
            SHAPE_CSV => Shape::Csv,
            SHAPE_TSV => Shape::Tsv,
            _ => Shape::Lines,
        };
        match TextFile::open(&path, shape) {
            Ok(text) => {
                let handle = LAST.fetch_add(1, Ordering::Relaxed) + 1;
                files().insert(handle, Arc::new(text));
                handle
            }
            Err(OpenError::NotText) => NOT_TEXT,
            Err(OpenError::Errno(errno)) => -jlong::from(errno),
        }
    })
}

/// True when the whole file is counted, or the handle is gone.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_view_text_NativeText_indexStep<'a>(
    _env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
) -> jboolean {
    guarded(1, || jboolean::from(file(handle).is_none_or(|f| f.index_step())))
}

/// Fills `out` as NativeText.kt's INFO_ constants say.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_view_text_NativeText_info<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
    out: JLongArray<'a>,
) {
    guarded((), || {
        let Some(info) = file(handle).map(|f| f.info()) else { return };
        let encoding = match info.encoding {
            Encoding::Utf8 => 0,
            Encoding::Utf16Le => 1,
            Encoding::Utf16Be => 2,
            Encoding::Windows1252 => 3,
        };
        let values: [jlong; INFO_FIELDS] = [
            encoding,
            info.separator.map_or(0, jlong::from),
            info.rows as jlong,
            info.lines as jlong,
            info.indexed as jlong,
            info.length as jlong,
            jlong::from(info.done),
        ];
        let _ = env.set_long_array_region(&out, 0, &values);
    })
}

/// Little-endian: i32 count, then per row i64 offset, i64 line, u8 continued, i32 cells, and per
/// cell i32 length and UTF-8.
fn pack(rows: &[Row]) -> Vec<u8> {
    let mut out = (rows.len() as i32).to_le_bytes().to_vec();
    for row in rows {
        out.extend_from_slice(&row.offset.to_le_bytes());
        out.extend_from_slice(&row.line.to_le_bytes());
        out.push(u8::from(row.continued));
        out.extend_from_slice(&(row.cells.len() as i32).to_le_bytes());
        for cell in &row.cells {
            out.extend_from_slice(&(cell.len() as i32).to_le_bytes());
            out.extend_from_slice(cell.as_bytes());
        }
    }
    out
}

/// The packed rows, or null if they can't be had.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_view_text_NativeText_rows<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
    first: jlong,
    count: jint,
) -> JByteArray<'a> {
    let result = guarded(None, || {
        let text = file(handle)?;
        let rows = text.rows(u64::try_from(first).ok()?, usize::try_from(count).ok()?);
        env.byte_array_from_slice(&pack(&rows)).ok()
    });
    result.unwrap_or_else(|| {
        // No Java exception may be left pending.
        guarded((), || drop(env.exception_clear()));
        JByteArray::default()
    })
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_view_text_NativeText_rowAt<'a>(
    _env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
    offset: jlong,
) -> jlong {
    guarded(0, || {
        let offset = u64::try_from(offset).unwrap_or(0);
        file(handle).map_or(0, |f| f.row_at(offset) as jlong)
    })
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_view_text_NativeText_close<'a>(
    _env: JNIEnv<'a>,
    _class: JClass<'a>,
    handle: jlong,
) {
    guarded((), || {
        let closed = files().remove(&handle);
        // Closed here, after the lock is released.
        drop(closed);
    })
}
