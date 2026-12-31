//! JNI for `app.blitzfiles.NativeOps`: every file action, over `blitz-ops`.
//!
//! The one rule of this layer: never claim more than is known. An item that the library may have
//! touched when something panicked is "unconfirmed", never done and never failed. Every body runs
//! inside `catch_unwind`; a null result, too, means unconfirmed to the Java side.

use crate::{bytes, confine, lock, volumes};
use blitz_core::packed::Reader;
use blitz_ops::{open_adopting, Conflict, Kind, Ops, Outcome, Progress, Router, SkipReason, TrashItem, HOLDS_ANOTHER_SOURCE};
use jni::objects::{JByteArray, JClass, JLongArray};
use jni::sys::{jint, jlong};
use jni::JNIEnv;
use std::collections::HashMap;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicBool, AtomicI64, Ordering::SeqCst};
use std::sync::{Arc, LazyLock, Mutex, TryLockError};

/// How many items go to one library call where the library reports no progress of its own. Each
/// batch of `trash` writes its own record before anything of it moves.
const BATCH: usize = 100;
/// Smaller for delete forever, where an item can be a whole folder.
const DELETE_BATCH: usize = 10;

/// The one instance of the process, and the root it was made with.
static OPS: Mutex<Option<(Vec<u8>, Arc<Ops>)>> = Mutex::new(None);
/// Held by whatever is changing storage.
static BUSY: Mutex<()> = Mutex::new(());
static JOBS: LazyLock<Mutex<HashMap<i64, Arc<Job>>>> = LazyLock::new(Default::default);
static NEXT_JOB: AtomicI64 = AtomicI64::new(1);

/// What the Java side watches and can stop while a call runs.
#[derive(Default)]
pub(crate) struct Job {
    pub(crate) cancel: AtomicBool,
    /// bytes done, bytes total, files done, files total.
    progress: Mutex<[u64; 4]>,
}

impl Job {
    pub(crate) fn report(&self, p: Progress) {
        *lock(&self.progress) = [p.bytes_done, p.bytes_total, p.files_done, p.files_total];
    }

    fn count(&self, done: usize, total: usize) {
        *lock(&self.progress) = [0, 0, done as u64, total as u64];
    }
}

pub(crate) enum Answer {
    Known(Outcome),
    /// Something panicked: the item may or may not have been acted on.
    Unknown,
    /// Nothing was done: replacing would have taken away another of the items being moved.
    HoldsSource,
}

/// One library call for `count` items.
pub(crate) fn guarded(count: usize, run: impl FnOnce() -> Vec<Outcome>) -> Vec<Answer> {
    match catch_unwind(AssertUnwindSafe(run)) {
        Ok(outcomes) if outcomes.len() == count => outcomes.into_iter().map(Answer::Known).collect(),
        _ => (0..count).map(|_| Answer::Unknown).collect(),
    }
}

/// Feeds `items` to `run` a batch at a time, so that there is progress and cancel between them.
/// After a panic no further batch is started.
fn batched<T>(items: &[T], size: usize, job: &Job, mut run: impl FnMut(&[T]) -> Vec<Outcome>) -> Vec<Answer> {
    let mut answers = Vec::with_capacity(items.len());
    let mut broken = false;
    job.count(0, items.len());
    for batch in items.chunks(size) {
        if broken || job.cancel.load(SeqCst) {
            let skipped = || Answer::Known(Outcome::Skipped(SkipReason::Cancelled));
            answers.extend(batch.iter().map(|_| skipped()));
        } else {
            let done = guarded(batch.len(), || run(batch));
            broken = done.iter().any(|a| matches!(a, Answer::Unknown));
            answers.extend(done);
        }
        job.count(answers.len(), items.len());
    }
    answers
}

pub(crate) fn put_bytes(out: &mut Vec<u8>, data: &[u8]) {
    out.extend_from_slice(&(data.len() as u32).to_le_bytes());
    out.extend_from_slice(data);
}

fn reason_code(reason: SkipReason) -> u8 {
    match reason {
        SkipReason::Exists => 0,
        SkipReason::SameItem => 1,
        SkipReason::Symlink => 2,
        SkipReason::Special => 3,
        SkipReason::NoRecord => 4,
        SkipReason::Cancelled => 5,
        // 6 is HOLDS_SOURCE_CODE.
        SkipReason::Kept => 7,
        SkipReason::Unsafe => 8,
        SkipReason::Damaged => 9,
        SkipReason::Unsupported => 10,
        SkipReason::Failed(_) => 11,
        SkipReason::Changed => 12,
    }
}

/// The Java side's reason for a Replace that the library refused: not one of [`SkipReason`].
const HOLDS_SOURCE_CODE: i32 = 6;

// An item's tag. NativeOps.kt has the same, and a test holds them equal.
const TAG_DONE: u8 = 0;
const TAG_PARTIAL: u8 = 1;
const TAG_UNCONFIRMED: u8 = 2;
const TAG_SKIPPED: u8 = 3;
const TAG_FAILED: u8 = 4;

/// tag, code, path, skipped entries.
type Item<'a> = (u8, i32, &'a [u8], &'a [(Vec<u8>, SkipReason)]);

/// i32 0, u32 count, then per item: u8 tag, i32 code, path, u32 count of skipped entries, and for
/// each its path, u8 reason and, for a failed entry only, i32 errno.
fn encode(answers: &[Answer]) -> Vec<u8> {
    let mut out = 0i32.to_le_bytes().to_vec();
    out.extend_from_slice(&(answers.len() as u32).to_le_bytes());
    for answer in answers {
        let (tag, code, path, skipped): Item = match answer {
            Answer::Known(Outcome::Done(path)) => (TAG_DONE, 0, path, &[]),
            Answer::Known(Outcome::Partial { path, skipped }) => (TAG_PARTIAL, 0, path, skipped),
            Answer::Known(Outcome::Unconfirmed { path, skipped, error }) => {
                (TAG_UNCONFIRMED, *error, path, skipped)
            }
            Answer::Unknown => (TAG_UNCONFIRMED, 0, &[], &[]),
            Answer::HoldsSource => (TAG_SKIPPED, HOLDS_SOURCE_CODE, &[], &[]),
            Answer::Known(Outcome::Skipped(reason)) => (TAG_SKIPPED, reason_code(*reason).into(), &[], &[]),
            Answer::Known(Outcome::Failed(error)) => (TAG_FAILED, *error, &[], &[]),
        };
        out.push(tag);
        out.extend_from_slice(&code.to_le_bytes());
        put_bytes(&mut out, path);
        out.extend_from_slice(&(skipped.len() as u32).to_le_bytes());
        for (path, reason) in skipped {
            put_bytes(&mut out, path);
            out.push(reason_code(*reason));
            if let SkipReason::Failed(error) = reason {
                out.extend_from_slice(&error.to_le_bytes());
            }
        }
    }
    out
}

/// A negative errno in place of 0: nothing was started.
fn refused(errno: i32) -> Vec<u8> {
    (-errno).to_le_bytes().to_vec()
}

/// i32 0, u32 count, then per item: id, u8 has-path, path, i64 deleted at or -1, i32 record error
/// or 0, u8 kind, u8 incomplete.
fn encode_trash(items: &[TrashItem]) -> Vec<u8> {
    let mut out = 0i32.to_le_bytes().to_vec();
    out.extend_from_slice(&(items.len() as u32).to_le_bytes());
    for item in items {
        put_bytes(&mut out, &item.id);
        out.push(item.original_path.is_some().into());
        put_bytes(&mut out, item.original_path.as_deref().unwrap_or_default());
        let at = item.deleted_at.and_then(|at| i64::try_from(at).ok()).unwrap_or(-1);
        out.extend_from_slice(&at.to_le_bytes());
        out.extend_from_slice(&item.record_error.unwrap_or(0).to_le_bytes());
        out.push(match item.kind {
            Kind::File => 0,
            Kind::Folder => 1,
            Kind::Symlink => 2,
            Kind::Other => 3,
        });
        out.push(item.incomplete.into());
        put_bytes(&mut out, &item.stored_at);
    }
    out
}

/// The instance for `root`, made on first use. Another root than the first is refused.
fn instance(root: &[u8]) -> Result<Vec<u8>, i32> {
    confine::check_root(root)?;
    let mut slot = lock(&OPS);
    if slot.is_none() {
        let (bin, older) = (blitz_core::BIN_NAME, blitz_core::OLD_BIN_NAME);
        let ops = open_adopting(root, bin.as_bytes(), older.as_bytes())?;
        *slot = Some((root.to_vec(), Arc::new(ops)));
    }
    slot.as_ref().map(|(root, _)| root.clone()).ok_or(libc::ENODEV)
}

/// Internal storage with the cards and drives that are there now.
fn current() -> Result<Router, i32> {
    let ops = lock(&OPS).as_ref().map(|(_, ops)| ops.clone()).ok_or(libc::ENODEV)?;
    Ok(Router::new(ops, volumes::current(), blitz_core::BIN_NAME))
}

pub(crate) fn job(id: jlong) -> Result<Arc<Job>, i32> {
    lock(&JOBS).get(&id).cloned().ok_or(libc::EINVAL)
}

/// Runs a change to storage, one at a time, and returns its encoded answers.
pub(crate) fn change<'a>(
    env: &JNIEnv<'a>,
    body: impl FnOnce(&Router) -> Result<Vec<Answer>, i32>,
) -> JByteArray<'a> {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let answers = (|| {
            let ops = current()?;
            let _one = match BUSY.try_lock() {
                Ok(held) => held,
                Err(TryLockError::Poisoned(held)) => held.into_inner(),
                Err(TryLockError::WouldBlock) => return Err(libc::EBUSY),
            };
            body(&ops)
        })();
        let out = answers.map_or_else(refused, |a| encode(&a));
        env.byte_array_from_slice(&out).ok()
    }));
    answer(env, result.ok().flatten())
}

/// The array, or null, which the Java side takes as unconfirmed.
pub(crate) fn answer<'a>(env: &JNIEnv<'a>, array: Option<JByteArray<'a>>) -> JByteArray<'a> {
    array.unwrap_or_else(|| {
        let _ = catch_unwind(AssertUnwindSafe(|| env.exception_clear()));
        JByteArray::default()
    })
}

/// The paths or names in a packed list.
pub(crate) fn entries(env: &JNIEnv, list: &JByteArray) -> Result<Vec<Vec<u8>>, i32> {
    let data = bytes(env, list)?;
    let list = Reader::new(&data).ok_or(libc::EINVAL)?;
    (0..list.count()).map(|i| list.name(i).map(<[u8]>::to_vec).ok_or(libc::EINVAL)).collect()
}

/// Paths, each of which a test build must be allowed to touch.
pub(crate) fn paths(env: &JNIEnv, list: &JByteArray) -> Result<Vec<Vec<u8>>, i32> {
    let paths = entries(env, list)?;
    for path in &paths {
        confine::check(path)?;
    }
    Ok(paths)
}

pub(crate) fn path(env: &JNIEnv, array: &JByteArray) -> Result<Vec<u8>, i32> {
    let path = bytes(env, array)?;
    confine::check(&path)?;
    Ok(path)
}

fn conflict(code: jint) -> Result<Conflict, i32> {
    match code {
        0 => Ok(Conflict::Skip),
        1 => Ok(Conflict::KeepBoth),
        2 => Ok(Conflict::Replace),
        3 => Ok(Conflict::MergeSkip),
        4 => Ok(Conflict::MergeKeepBoth),
        5 => Ok(Conflict::MergeReplace),
        _ => Err(libc::EINVAL),
    }
}

/// The root that file actions act under, after making the instance if there is none. Empty if it
/// can't be made. Nothing may be changed unless this equals the root the caller expects.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeOps_root<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    root: JByteArray<'a>,
) -> JByteArray<'a> {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let root = bytes(&env, &root).and_then(|root| instance(&root)).unwrap_or_default();
        env.byte_array_from_slice(&root).ok()
    }));
    answer(&env, result.ok().flatten())
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeOps_jobStart<'a>(
    _env: JNIEnv<'a>,
    _class: JClass<'a>,
) -> jlong {
    catch_unwind(|| {
        let id = NEXT_JOB.fetch_add(1, SeqCst);
        lock(&JOBS).insert(id, Arc::default());
        id
    })
    .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeOps_jobCancel<'a>(
    _env: JNIEnv<'a>,
    _class: JClass<'a>,
    id: jlong,
) {
    let _ = catch_unwind(|| job(id).map(|job| job.cancel.store(true, SeqCst)));
}

/// Fills `out` with bytes done, bytes total, files done and files total.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeOps_jobProgress<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    id: jlong,
    out: JLongArray<'a>,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        let Ok(job) = job(id) else { return };
        let values = lock(&job.progress).map(|v| v as i64);
        let _ = env.set_long_array_region(&out, 0, &values);
    }));
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeOps_jobEnd<'a>(
    _env: JNIEnv<'a>,
    _class: JClass<'a>,
    id: jlong,
) {
    let _ = catch_unwind(|| lock(&JOBS).remove(&id));
}

fn single(result: impl FnOnce() -> Result<Vec<u8>, i32>) -> Vec<Answer> {
    guarded(1, || vec![result().map_or_else(Outcome::Failed, Outcome::Done)])
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeOps_rename<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    item: JByteArray<'a>,
    new_name: JByteArray<'a>,
) -> JByteArray<'a> {
    change(&env, |ops| {
        let (item, name) = (path(&env, &item)?, bytes(&env, &new_name)?);
        Ok(single(|| ops.rename(&item, &name)))
    })
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeOps_createDir<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    parent: JByteArray<'a>,
    name: JByteArray<'a>,
) -> JByteArray<'a> {
    change(&env, |ops| {
        let (parent, name) = (path(&env, &parent)?, bytes(&env, &name)?);
        Ok(single(|| ops.create_dir(&parent, &name)))
    })
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeOps_copy<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    id: jlong,
    sources: JByteArray<'a>,
    dest: JByteArray<'a>,
    on_conflict: jint,
) -> JByteArray<'a> {
    change(&env, |ops| {
        let (job, sources) = (job(id)?, paths(&env, &sources)?);
        let (dest, on_conflict) = (path(&env, &dest)?, conflict(on_conflict)?);
        Ok(guarded(sources.len(), || {
            ops.copy(&sources, &dest, on_conflict, |p| job.report(p), &job.cancel)
        }))
    })
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeOps_moveTo<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    id: jlong,
    sources: JByteArray<'a>,
    dest: JByteArray<'a>,
    on_conflict: jint,
) -> JByteArray<'a> {
    change(&env, |ops| {
        let (job, sources) = (job(id)?, paths(&env, &sources)?);
        let (dest, on_conflict) = (path(&env, &dest)?, conflict(on_conflict)?);
        let answers = guarded(sources.len(), || {
            ops.move_to(&sources, &dest, on_conflict, |p| job.report(p), &job.cancel)
        });
        // Its errno means something else everywhere but here.
        Ok(answers
            .into_iter()
            .map(|answer| match answer {
                Answer::Known(Outcome::Failed(HOLDS_ANOTHER_SOURCE)) => Answer::HoldsSource,
                other => other,
            })
            .collect())
    })
}

/// i32 0, u32 count, then each item's stamp, empty where it can't be looked at. Changes nothing.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeOps_stamps<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    items: JByteArray<'a>,
) -> JByteArray<'a> {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let found = current().and_then(|ops| Ok((ops, paths(&env, &items)?)));
        let out = found.map_or_else(refused, |(ops, items)| {
            let mut out = 0i32.to_le_bytes().to_vec();
            out.extend_from_slice(&(items.len() as u32).to_le_bytes());
            items.iter().for_each(|item| put_bytes(&mut out, &ops.stamp(item)));
            out
        });
        env.byte_array_from_slice(&out).ok()
    }));
    answer(&env, result.ok().flatten())
}

/// Puts each of `items` back where it was, `places`, if it still has its stamp.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeOps_putBack<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    id: jlong,
    items: JByteArray<'a>,
    stamps: JByteArray<'a>,
    places: JByteArray<'a>,
) -> JByteArray<'a> {
    change(&env, |ops| {
        let (job, items) = (job(id)?, paths(&env, &items)?);
        let (stamps, places) = (entries(&env, &stamps)?, paths(&env, &places)?);
        if stamps.len() != items.len() || places.len() != items.len() {
            return Err(libc::EINVAL);
        }
        let all: Vec<usize> = (0..items.len()).collect();
        Ok(batched(&all, BATCH, &job, |batch| {
            batch.iter().map(|&i| ops.put_back(&items[i], &stamps[i], &places[i])).collect()
        }))
    })
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeOps_trash<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    id: jlong,
    items: JByteArray<'a>,
) -> JByteArray<'a> {
    change(&env, |ops| {
        let (job, items) = (job(id)?, paths(&env, &items)?);
        Ok(batched(&items, BATCH, &job, |batch| ops.trash(batch)))
    })
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeOps_restore<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    id: jlong,
    ids: JByteArray<'a>,
    on_conflict: jint,
) -> JByteArray<'a> {
    change(&env, |ops| {
        let (job, ids) = (job(id)?, entries(&env, &ids)?);
        let on_conflict = conflict(on_conflict)?;
        Ok(batched(&ids, BATCH, &job, |batch| ops.restore(batch, on_conflict)))
    })
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeOps_restoreTo<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    id: jlong,
    ids: JByteArray<'a>,
    dest: JByteArray<'a>,
    on_conflict: jint,
) -> JByteArray<'a> {
    change(&env, |ops| {
        let (job, ids) = (job(id)?, entries(&env, &ids)?);
        let (dest, on_conflict) = (path(&env, &dest)?, conflict(on_conflict)?);
        Ok(batched(&ids, BATCH, &job, |batch| ops.restore_to(batch, &dest, on_conflict)))
    })
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeOps_deleteForever<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    id: jlong,
    ids: JByteArray<'a>,
) -> JByteArray<'a> {
    change(&env, |ops| {
        let (job, ids) = (job(id)?, entries(&env, &ids)?);
        Ok(batched(&ids, DELETE_BATCH, &job, |batch| ops.delete_forever(batch)))
    })
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeOps_listTrash<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
) -> JByteArray<'a> {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let out = current()
            .and_then(|ops| ops.list_trash())
            .map_or_else(refused, |items| encode_trash(&items));
        env.byte_array_from_slice(&out).ok()
    }));
    answer(&env, result.ok().flatten())
}

/// i32 0, u32 count, then each path.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_NativeOps_listLeftovers<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
) -> JByteArray<'a> {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let out = current().and_then(|ops| ops.list_leftovers()).map_or_else(refused, |found| {
            let mut out = 0i32.to_le_bytes().to_vec();
            out.extend_from_slice(&(found.len() as u32).to_le_bytes());
            found.iter().for_each(|path| put_bytes(&mut out, path));
            out
        });
        env.byte_array_from_slice(&out).ok()
    }));
    answer(&env, result.ok().flatten())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn done(batch: &[usize]) -> Vec<Outcome> {
        batch.iter().map(|_| Outcome::Done(vec![b'x'])).collect()
    }

    fn tags(answers: &[Answer]) -> Vec<&'static str> {
        answers
            .iter()
            .map(|a| match a {
                Answer::Known(Outcome::Done(_)) => "done",
                Answer::Known(Outcome::Skipped(SkipReason::Cancelled)) => "cancelled",
                Answer::Unknown => "unknown",
                _ => "other",
            })
            .collect()
    }

    #[test]
    fn a_panic_is_unconfirmed_never_done_or_failed() {
        let answers = guarded(3, || panic!("inside the library"));
        assert_eq!(tags(&answers), ["unknown"; 3]);
        // As is a library that loses an item.
        assert_eq!(tags(&guarded(2, Vec::new)), ["unknown"; 2]);
        let out = encode(&answers);
        assert_eq!(out[8], 2);
    }

    #[test]
    fn after_a_panic_no_further_batch_starts() {
        let items: Vec<usize> = (0..BATCH * 3).collect();
        let mut calls = 0;
        let answers = batched(&items, BATCH, &Job::default(), |batch| {
            calls += 1;
            assert!(batch[0] != BATCH, "second batch");
            done(batch)
        });
        assert_eq!(calls, 2);
        let tags = tags(&answers);
        assert!(tags[..BATCH].iter().all(|&t| t == "done"));
        assert!(tags[BATCH..BATCH * 2].iter().all(|&t| t == "unknown"));
        assert!(tags[BATCH * 2..].iter().all(|&t| t == "cancelled"));
    }

    #[test]
    fn cancel_stops_between_batches_and_progress_counts_items() {
        let items: Vec<usize> = (0..BATCH * 2 + 5).collect();
        let job = Job::default();
        let answers = batched(&items, BATCH, &job, |batch| {
            job.cancel.store(true, SeqCst);
            done(batch)
        });
        assert_eq!(answers.len(), items.len());
        assert_eq!(tags(&answers).iter().filter(|&&t| t == "done").count(), BATCH);
        assert_eq!(*lock(&job.progress), [0, 0, items.len() as u64, items.len() as u64]);
    }

    /// Batches of trash are separate library calls: each has its own record, and every item of
    /// every batch can be restored.
    #[test]
    fn batched_trash_keeps_a_record_for_each_batch() {
        let root = std::env::temp_dir().join(format!("blitz-jni-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
        std::fs::create_dir_all(&root).unwrap();
        let root_bytes = root.to_str().unwrap().as_bytes().to_vec();
        let ops = Ops::new(&root_bytes, root.join(".blitz-recycle-bin").to_str().unwrap()).unwrap();
        let items: Vec<Vec<u8>> = (0..BATCH * 2 + 1)
            .map(|i| {
                let file = root.join(format!("f{i}"));
                std::fs::write(&file, "x").unwrap();
                file.to_str().unwrap().as_bytes().to_vec()
            })
            .collect();
        let answers = batched(&items, BATCH, &Job::default(), |batch| ops.trash(batch));
        assert!(tags(&answers).iter().all(|&t| t == "done"));
        let records = std::fs::read_dir(root.join(".blitz-recycle-bin/records")).unwrap().count();
        assert_eq!(records, 3);
        let listed = ops.list_trash().unwrap();
        assert!(listed.iter().all(|item| item.original_path.is_some()));
        let ids: Vec<Vec<u8>> = listed.into_iter().map(|item| item.id).collect();
        let answers = batched(&ids, BATCH, &Job::default(), |batch| ops.restore(batch, Conflict::Skip));
        assert!(tags(&answers).iter().all(|&t| t == "done"));
        assert!(items.iter().all(|p| std::path::Path::new(std::str::from_utf8(p).unwrap()).exists()));
        std::fs::remove_dir_all(&root).unwrap();
    }
}
