//! Keeps a test build inside its test folder, whatever the Java side asks for. The folder is
//! compiled in from `BLITZ_TEST_ROOT`; without it, as in every release, everything here passes.

use blitz_core::packed::Reader;

const TEST_ROOT: Option<&str> = option_env!("BLITZ_TEST_ROOT");

// A test root anywhere else doesn't compile. Only the compiler reads this text.
const _: () = {
    if let Some(root) = TEST_ROOT {
        assert!(
            proper(root.as_bytes(), b"/storage/emulated/0/BlitzBench/ops-test/"),
            "BLITZ_TEST_ROOT must be a folder below /storage/emulated/0/BlitzBench/ops-test"
        );
    }
};

/// Whether `root` lies below `prefix`, with no empty, hidden or dot component.
const fn proper(root: &[u8], prefix: &[u8]) -> bool {
    if root.len() <= prefix.len() || root[root.len() - 1] == b'/' {
        return false;
    }
    let mut i = 0;
    while i < root.len() {
        if i < prefix.len() && root[i] != prefix[i] {
            return false;
        }
        if i > 0 && root[i - 1] == b'/' && (root[i] == b'/' || root[i] == b'.') {
            return false;
        }
        i += 1;
    }
    true
}

/// Whether `path` is `root` or lies inside it, byte for byte, with nothing that could lead out.
fn inside(root: &[u8], path: &[u8]) -> bool {
    match path.strip_prefix(root) {
        Some([]) => true,
        Some([b'/', rest @ ..]) => {
            rest.split(|&b| b == b'/').all(|part| !matches!(part, b"" | b"." | b".."))
        }
        _ => false,
    }
}

fn allows(root: Option<&str>, path: &[u8]) -> bool {
    root.is_none_or(|root| inside(root.as_bytes(), path))
}

/// EPERM for a path that a test build may not touch.
pub fn check(path: &[u8]) -> Result<(), i32> {
    if allows(TEST_ROOT, path) { Ok(()) } else { Err(libc::EPERM) }
}

/// EPERM unless `root` may be the storage root: in a test build, only the test folder itself.
pub fn check_root(root: &[u8]) -> Result<(), i32> {
    if TEST_ROOT.is_none_or(|test| test.as_bytes() == root) { Ok(()) } else { Err(libc::EPERM) }
}

/// [`check`] for every entry of a packed list, as full paths or as names in `dir`.
pub fn check_entries(dir: &[u8], listing: &[u8]) -> Result<(), i32> {
    if TEST_ROOT.is_none() {
        return Ok(());
    }
    let list = Reader::new(listing).ok_or(libc::EINVAL)?;
    for i in 0..list.count() {
        let name = list.name(i).ok_or(libc::EINVAL)?;
        if name.first() == Some(&b'/') {
            check(name)?;
        } else {
            check(&[dir, b"/", name].concat())?;
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn nothing_outside_the_root_passes() {
        let root = Some("/s/0/T/ui");
        for path in ["/s/0/T/ui", "/s/0/T/ui/a", "/s/0/T/ui/a/..b", "/s/0/T/ui/.hidden"] {
            assert!(allows(root, path.as_bytes()), "{path}");
        }
        for path in [
            "", "/", "/s/0", "/s/0/T", "/s/0/T/ui2", "/s/0/T/ui/..", "/s/0/T/ui/../x",
            "/s/0/T/ui/a/../../x", "/s/0/T/ui//a", "/s/0/T/ui/./a", "/s/0/t/ui/a", "a",
        ] {
            assert!(!allows(root, path.as_bytes()), "{path}");
        }
        assert!(allows(None, b"/anything"));
    }

    #[test]
    fn only_a_folder_below_the_prefix_is_a_test_root() {
        let prefix = b"/p/ops-test/";
        assert!(proper(b"/p/ops-test/ui", prefix));
        for root in ["/p/ops-test", "/p/ops-test/", "/p/ops-test/ui/", "/p/ops-test/..",
            "/p/ops-test/ui/../..", "/p/ops-test//ui", "/p/other/ui", "/p"] {
            assert!(!proper(root.as_bytes(), prefix), "{root}");
        }
    }
}
