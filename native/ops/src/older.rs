//! Carries a bin over from the name it used to have.

use crate::{sys, Ops};

/// The `Ops` for `root`, whose bin is the folder `name` there. A bin left under `older` takes
/// that name by one rename, the first time it is needed; nothing is ever copied, merged or
/// removed to do it. Where the storage refuses, `older` stays the bin. Where both are there,
/// both are shown and restored from, and `name` is the one put into.
pub fn open_adopting(root: &[u8], name: &[u8], older: &[u8]) -> Result<Ops, i32> {
    let path = |name: &[u8]| [root, b"/", name].concat();
    let found = Ops::new(root, path(name))?;
    let kind = |name: &[u8]| sys::stat_at(&found.root_fd, name).map(|s| sys::kind_of(&s));
    if kind(older) != Ok(libc::S_IFDIR) || kind(name) != Err(libc::ENOENT) {
        return found.with_older_bin(path(older));
    }
    // Opened under its old name first: what a killed process left there is cleared away while
    // the paths it wrote down still lead to it.
    let before = Ops::new(root, path(older))?;
    let renamed =
        sys::rename_noreplace(&before.root_fd, older, &before.root_fd, name, &before.log(&[]));
    match renamed {
        Ok(()) => {
            // So that the new name is the one there after a crash.
            let _ = sys::fsync(&before.root_fd);
            found.with_older_bin(path(older))
        }
        Err(_) => Ok(before),
    }
}
