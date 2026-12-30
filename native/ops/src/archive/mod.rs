//! ZIP files: listing from the central directory, extracting and compressing. An archive is other
//! people's data and may be built to do harm, so nothing in it is believed.

mod compress;
mod crypto;
mod extract;
mod names;
mod read;
#[cfg(test)]
mod tests;

use crate::SkipReason;
pub use extract::extract_to_file;

// What went wrong, beyond the errno values. NativeArchive.kt has the same, and a test holds them
// equal.
pub const E_DAMAGED: i32 = 1001;
pub const E_PASSWORD: i32 = 1002;
pub const E_WRONG_PASSWORD: i32 = 1003;
pub const E_UNSUPPORTED: i32 = 1004;
pub const E_TOO_MANY: i32 = 1005;
pub const E_UNSAFE: i32 = 1006;

/// The CRC-32 that a ZIP keeps of each file.
struct Crc(u32);

impl Crc {
    fn new() -> Crc {
        Crc(0)
    }

    fn update(&mut self, data: &[u8]) {
        // Chunks are at most the copy buffer, far below what a uInt holds.
        // SAFETY: the pointer and length are those of `data`, which zlib only reads.
        let sum = unsafe { libz_sys::crc32(self.0.into(), data.as_ptr(), data.len() as libz_sys::uInt) };
        self.0 = sum as u32;
    }

    fn sum(&self) -> u32 {
        self.0
    }
}

fn damaged() -> i32 {
    E_DAMAGED
}

/// Why an entry is left out.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum Why {
    Unsafe,
    Link,
    Special,
    Damaged,
    Unsupported,
}

impl Why {
    fn reason(self) -> SkipReason {
        match self {
            Why::Unsafe => SkipReason::Unsafe,
            Why::Link => SkipReason::Symlink,
            Why::Special => SkipReason::Special,
            Why::Damaged => SkipReason::Damaged,
            Why::Unsupported => SkipReason::Unsupported,
        }
    }
}

/// One thing in a folder of an archive.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Child {
    pub name: Vec<u8>,
    pub folder: bool,
    pub size: u64,
    /// Seconds since 1970, or 0. A folder has its newest file's.
    pub mtime: i64,
    /// A password is needed to read it, or something under it.
    pub locked: bool,
}

/// What the folder `inner` ("" for the top) of the archive at `zip` holds, in no order. Reads the
/// central directory only.
pub fn list(zip: &[u8], inner: &[u8]) -> Result<Vec<Child>, i32> {
    let archive = read::Archive::open(zip)?;
    let tree = &archive.tree;
    let folder = tree.find(inner).filter(|&n| tree.nodes[n].folder).ok_or(libc::ENOENT)?;
    Ok(tree.nodes[folder]
        .children
        .iter()
        .map(|&i| {
            let node = &tree.nodes[i];
            let mut child = Child {
                name: node.name.clone(),
                folder: node.folder,
                size: 0,
                mtime: 0,
                locked: false,
            };
            let mut todo = vec![i];
            while let Some(at) = todo.pop() {
                let node = &tree.nodes[at];
                todo.extend(&node.children);
                if let Some(entry) = node.entry.map(|e| &archive.entries[e]) {
                    child.mtime = child.mtime.max(entry.mtime);
                    child.locked |= !node.folder && entry.lock != read::Lock::None;
                    if !child.folder {
                        child.size = entry.size;
                    }
                }
            }
            child
        })
        .collect())
}
