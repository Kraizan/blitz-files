//! Where tests may write. Shared with the unit tests and the bench through `#[path]`.

use std::ffi::OsString;
use std::path::{Path, PathBuf};

/// The one folder that may be used on a phone.
const PHONE: &str = "/sdcard/BlitzBench/ops-test";

/// The folder that all temporary folders are created in; panics rather than use another.
pub fn test_dir() -> PathBuf {
    check(std::env::var_os("BLITZ_TEST_DIR"), cfg!(target_os = "android"))
        .unwrap_or_else(|why| panic!("refusing to run: {why}"))
}

/// `BLITZ_TEST_DIR` must resolve to an existing folder named `ops-test` directly inside one named
/// `BlitzBench`, and on a phone to the one in shared storage. Only off a phone may it be unset:
/// the system's temporary folder is used then.
pub fn check(dir: Option<OsString>, phone: bool) -> Result<PathBuf, String> {
    let Some(dir) = dir else {
        if phone {
            return Err(format!("set BLITZ_TEST_DIR to {PHONE}"));
        }
        return std::env::temp_dir().canonicalize().map_err(|e| e.to_string());
    };
    let dir = PathBuf::from(dir);
    if !dir.is_absolute() {
        return Err(format!("BLITZ_TEST_DIR {dir:?} is not absolute"));
    }
    // Resolves every symlink and "..", so the names checked are the real ones.
    let real = dir.canonicalize().map_err(|e| format!("BLITZ_TEST_DIR {dir:?}: {e}"))?;
    let is_named = |path: Option<&Path>, name: &str| {
        path.and_then(Path::file_name).is_some_and(|n| n == name)
    };
    let named = real.is_dir()
        && is_named(Some(&real), "ops-test")
        && is_named(real.parent(), "BlitzBench");
    let allowed = !phone || Path::new(PHONE).canonicalize().is_ok_and(|p| p == real);
    if named && allowed {
        Ok(real)
    } else {
        Err(format!("BLITZ_TEST_DIR resolves to {real:?}, which is not {PHONE}"))
    }
}

/// `full` rounds on a computer, a tenth of that on a phone, where each file operation is far
/// slower. `BLITZ_TEST_SHRINK` sets another divisor.
#[allow(dead_code)] // The bench includes this file too.
pub fn shrink() -> u64 {
    let usual = if cfg!(target_os = "android") { 10 } else { 1 };
    let set = std::env::var("BLITZ_TEST_SHRINK").ok();
    set.map_or(usual, |n| n.parse().expect("BLITZ_TEST_SHRINK is not a number")).max(1)
}

/// Says once per process whether `dir` has the exclusive rename, by trying it on dummy files.
pub fn report_rename(dir: &Path) {
    static ONCE: std::sync::Once = std::sync::Once::new();
    ONCE.call_once(|| {
        let how = if cfg!(feature = "force-fallback") {
            "fallback in use (forced by the feature)".to_string()
        } else {
            match try_exclusive_rename(dir) {
                Ok(()) => "exclusive rename works on this storage".to_string(),
                Err(e) => format!("fallback in use: exclusive rename fails here ({e})"),
            }
        };
        println!("RENAME: {how}");
    });
}

fn try_exclusive_rename(dir: &Path) -> std::io::Result<()> {
    use std::os::unix::ffi::OsStrExt;
    let nanos = std::time::UNIX_EPOCH.elapsed().map_or(0, |d| d.as_nanos());
    let own = dir.join(format!("blitz-probe-{}-{nanos}", std::process::id()));
    std::fs::create_dir(&own)?;
    let (from, to) = (own.join("a"), own.join("b"));
    let c = |p: &Path| std::ffi::CString::new(p.as_os_str().as_bytes()).unwrap();
    let result = std::fs::write(&from, b"probe").and_then(|()| {
        let (a, b) = (c(&from), c(&to));
        // SAFETY: two valid C strings.
        #[cfg(target_os = "macos")]
        let r = unsafe { libc::renamex_np(a.as_ptr(), b.as_ptr(), libc::RENAME_EXCL) };
        // SAFETY: two valid C strings; 1 is RENAME_NOREPLACE.
        #[cfg(not(target_os = "macos"))]
        let r = unsafe {
            let cwd = libc::AT_FDCWD;
            libc::syscall(libc::SYS_renameat2, cwd, a.as_ptr(), cwd, b.as_ptr(), 1u32)
        };
        if r == 0 {
            Ok(())
        } else {
            Err(std::io::Error::last_os_error())
        }
    });
    let _ = std::fs::remove_file(&from);
    let _ = std::fs::remove_file(&to);
    let _ = std::fs::remove_dir(&own);
    result
}
