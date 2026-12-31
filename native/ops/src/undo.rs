//! Taking back a move or a rename. What is put back is only what was moved, told by its
//! identity and not just its name, and nothing is ever replaced for it.

use crate::sys::{self, Res};
use crate::{Conflict, Ops, Outcome, Placed, SkipReason, Source};

/// What tells one item from another: its identity and kind, and for anything but a folder its
/// length and time, so that a new file that got an old one's inode is not taken for it.
fn mark(st: &libc::stat) -> Vec<u8> {
    let (device, inode) = sys::id_of(st);
    let folder = sys::kind_of(st) == libc::S_IFDIR;
    let (seconds, nanos) = if folder { (0, 0) } else { sys::mtime_of(st) };
    let size = if folder { 0 } else { st.st_size as u64 };
    #[allow(clippy::unnecessary_cast)]
    let kind = sys::kind_of(st) as u64;
    [device, inode, kind, size, seconds as u64, nanos as u64]
        .into_iter()
        .flat_map(u64::to_le_bytes)
        .collect()
}

impl Ops {
    /// Taken before a move or rename, for [`Ops::put_back`] after it; empty if the item can't
    /// be looked at, which nothing then matches.
    pub fn stamp(&self, path: &[u8]) -> Vec<u8> {
        let look = || -> Res<Vec<u8>> {
            let comps = self.parse(path)?;
            Ok(mark(&self.item(&self.guard()?, &comps)?.1))
        };
        look().unwrap_or_default()
    }

    /// Gives the item at `now` the path `was` again, if it is still the one `stamp` was taken
    /// of. A taken name is left alone (`Exists`), and a folder that has gone is not made again.
    pub fn put_back(&self, now: &[u8], stamp: &[u8], was: &[u8]) -> Outcome {
        let run = || -> Res<Outcome> {
            let from = self.parse(now)?;
            let mut to = self.parse(was)?;
            let guard = self.guard()?;
            let (parent, st) = self.item(&guard, &from)?;
            if mark(&st) != stamp {
                return Ok(Outcome::Skipped(SkipReason::Changed));
            }
            let name = to.pop().ok_or(libc::EPERM)?;
            let (old, above) = from.split_last().ok_or(libc::EPERM)?;
            // In the same folder it is a rename, which also changes letter case alone.
            if above == to {
                return match self.rename(now, &name) {
                    Ok(path) => Ok(Outcome::Done(path)),
                    Err(libc::EEXIST) => Ok(Outcome::Skipped(SkipReason::Exists)),
                    Err(e) => Err(e),
                };
            }
            let dest = self.open(&guard, &to)?;
            let id = sys::id_of(&st);
            if dest.chain.contains(&id) {
                return Err(libc::EINVAL);
            }
            let source = Source { id, parents: &parent.chain };
            let placed = self.place(
                &guard, &parent.fd, above, old, &dest, &to, &name, Conflict::Skip, Some(&source),
            )?;
            Ok(match placed {
                Placed::At(name) => {
                    to.push(name);
                    Outcome::Done(self.full_path(&to))
                }
                Placed::Stranded(path) => {
                    Outcome::Unconfirmed { path, skipped: Vec::new(), error: libc::ESTALE }
                }
                Placed::Skip(reason) => Outcome::Skipped(reason),
            })
        };
        run().unwrap_or_else(Outcome::Failed)
    }
}
