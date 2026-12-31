//! JNI for `app.blitzfiles.archive.NativeArchive`: ZIP, RAR and 7z files, over
//! `blitz_ops::archive`. Like `ops`, every body runs inside `catch_unwind` and never claims more than is known.

use crate::ops::{self, Answer};
use crate::{bytes, confine};
use blitz_ops::archive::{self, Child};
use jni::objects::{JByteArray, JClass};
use jni::sys::{jint, jlong};
use jni::JNIEnv;
use std::panic::{catch_unwind, AssertUnwindSafe};

/// i32 0, u32 count, then per child: name, u8 folder, u8 locked, i64 size, i64 mtime. Or a
/// negative code in place of the 0, followed by the name of the missing volume if that is why.
fn encode(found: Result<Vec<Child>, i32>) -> Vec<u8> {
    let children = match found {
        Ok(mut children) => {
            // The order folders are listed in: folders first, then natural order.
            children.sort_by_cached_key(|c| {
                let (mut folded, mut key) = (Vec::new(), Vec::new());
                blitz_core::key_into((!c.folder) as u8, &c.name, &mut folded, &mut key);
                key
            });
            children
        }
        Err(code) => return (-code).to_le_bytes().to_vec(),
    };
    let mut out = 0i32.to_le_bytes().to_vec();
    out.extend_from_slice(&(children.len() as u32).to_le_bytes());
    for child in children {
        ops::put_bytes(&mut out, &child.name);
        out.push(child.folder.into());
        out.push(child.locked.into());
        out.extend_from_slice(&i64::try_from(child.size).unwrap_or(i64::MAX).to_le_bytes());
        out.extend_from_slice(&child.mtime.to_le_bytes());
    }
    out
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_archive_NativeArchive_list<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    zip: JByteArray<'a>,
    inner: JByteArray<'a>,
    secret: JByteArray<'a>,
) -> JByteArray<'a> {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let found = ops::path(&env, &zip).and_then(|zip| {
            let secret = password(&env, &secret)?;
            Ok((archive::list(&zip, &bytes(&env, &inner)?, secret.as_deref()), zip, secret))
        });
        let out = match found {
            Ok((Err(archive::E_VOLUME), zip, secret)) => {
                let mut out = encode(Err(archive::E_VOLUME));
                out.extend(archive::missing_part(&zip, secret.as_deref()).unwrap_or_default());
                out
            }
            Ok((found, ..)) => encode(found),
            Err(code) => encode(Err(code)),
        };
        env.byte_array_from_slice(&out).ok()
    }));
    ops::answer(&env, result.ok().flatten())
}

/// An empty password means none.
fn password(env: &JNIEnv, array: &JByteArray) -> Result<Option<Vec<u8>>, i32> {
    Ok(Some(bytes(env, array)?).filter(|p| !p.is_empty()))
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_archive_NativeArchive_extract<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    id: jlong,
    zip: JByteArray<'a>,
    chosen: JByteArray<'a>,
    dest: JByteArray<'a>,
    secret: JByteArray<'a>,
) -> JByteArray<'a> {
    ops::change(&env, |all| {
        let (job, zip) = (ops::job(id)?, ops::path(&env, &zip)?);
        let (chosen, dest) = (ops::entries(&env, &chosen)?, ops::path(&env, &dest)?);
        let secret = password(&env, &secret)?;
        Ok(ops::guarded(1, || {
            let report = |p| job.report(p);
            vec![all.extract(&zip, &chosen, &dest, secret.as_deref(), report, &job.cancel)]
        }))
    })
}

#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_archive_NativeArchive_compress<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    id: jlong,
    sources: JByteArray<'a>,
    dest: JByteArray<'a>,
    name: JByteArray<'a>,
) -> JByteArray<'a> {
    ops::change(&env, |all| {
        let (job, sources) = (ops::job(id)?, ops::paths(&env, &sources)?);
        let (dest, name) = (ops::path(&env, &dest)?, bytes(&env, &name)?);
        let answers: Vec<Answer> = ops::guarded(sources.len(), || {
            all.compress(&sources, &dest, &name, |p| job.report(p), &job.cancel)
        });
        Ok(answers)
    })
}

/// One file of an archive into the app's cache. 0, or what went wrong.
#[no_mangle]
pub extern "system" fn Java_app_blitzfiles_archive_NativeArchive_extractToFile<'a>(
    env: JNIEnv<'a>,
    _class: JClass<'a>,
    id: jlong,
    zip: JByteArray<'a>,
    inner: JByteArray<'a>,
    out: JByteArray<'a>,
    secret: JByteArray<'a>,
) -> jint {
    catch_unwind(AssertUnwindSafe(|| {
        let done = (|| {
            let (job, zip) = (ops::job(id)?, ops::path(&env, &zip)?);
            let (inner, out) = (bytes(&env, &inner)?, bytes(&env, &out)?);
            confine::check_private(&out)?;
            let secret = password(&env, &secret)?;
            archive::extract_to_file(&zip, &inner, &out, secret.as_deref(), |p| job.report(p), &job.cancel)
        })();
        done.err().unwrap_or(0)
    }))
    .unwrap_or(libc::EIO)
}
