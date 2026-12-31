//! ZIP files: listing from the central directory, extracting and compressing. RAR and 7z files:
//! listing and extracting. An archive is other people's data and may be built to do harm, so
//! nothing in it is believed.

mod compress;
mod crypto;
mod extract;
mod names;
mod packed;
mod rar;
mod read;
mod sevenz;
#[cfg(test)]
mod tests;
#[cfg(test)]
mod tests_packed;

use crate::SkipReason;
use std::fs::File;
use std::panic::catch_unwind;
pub use extract::extract_to_file;

// What went wrong, beyond the errno values. NativeArchive.kt has the same, and a test holds them
// equal.
pub const E_DAMAGED: i32 = 1001;
pub const E_PASSWORD: i32 = 1002;
pub const E_WRONG_PASSWORD: i32 = 1003;
pub const E_UNSUPPORTED: i32 = 1004;
pub const E_TOO_MANY: i32 = 1005;
pub const E_UNSAFE: i32 = 1006;
pub const E_VOLUME: i32 = 1007;
pub const E_MEMORY: i32 = 1008;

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

/// An open archive of any kind.
enum Opened {
    Zip(Box<read::Archive>),
    Packed(Box<packed::Archive>),
}

impl Opened {
    /// `path` is where `file` was opened: a RAR's other volumes lie beside it. A password is
    /// needed here only where the list itself is encrypted.
    fn read(file: File, path: &[u8], password: Option<&[u8]>) -> Result<Opened, i32> {
        let is_file = file.metadata().is_ok_and(|m| m.is_file());
        if is_file && packed::is_packed(&file, path) {
            packed::Archive::open(file, path, password).map(|a| Opened::Packed(Box::new(a)))
        } else {
            read::Archive::read(file).map(|a| Opened::Zip(Box::new(a)))
        }
    }

    fn open(path: &[u8], password: Option<&[u8]>) -> Result<Opened, i32> {
        Opened::read(read::open_file(path)?, path, password)
    }

    fn tree(&self) -> &names::Tree {
        match self {
            Opened::Zip(zip) => &zip.tree,
            Opened::Packed(packed) => &packed.index.tree,
        }
    }

    fn rejected(&self) -> &[(usize, Why)] {
        match self {
            Opened::Zip(zip) => &zip.rejected,
            Opened::Packed(packed) => &packed.index.rejected,
        }
    }

    fn name(&self, i: usize) -> &[u8] {
        match self {
            Opened::Zip(zip) => &zip.entries[i].name,
            Opened::Packed(packed) => &packed.index.entries[i].name,
        }
    }

    fn size(&self, i: usize) -> u64 {
        match self {
            Opened::Zip(zip) => zip.entries[i].size,
            Opened::Packed(packed) => packed.index.entries[i].size,
        }
    }

    fn mtime(&self, i: usize) -> i64 {
        match self {
            Opened::Zip(zip) => zip.entries[i].mtime,
            Opened::Packed(packed) => packed.index.entries[i].mtime,
        }
    }

    fn locked(&self, i: usize) -> bool {
        match self {
            Opened::Zip(zip) => zip.entries[i].lock != read::Lock::None,
            Opened::Packed(packed) => packed.index.entries[i].locked,
        }
    }
}

/// The name of the volume that a split RAR at `path` is missing, if that is why it can't open.
pub fn missing_part(path: &[u8], password: Option<&[u8]>) -> Option<Vec<u8>> {
    rar::missing_part(path, password)
}

/// What the folder `inner` ("" for the top) of the archive at `path` holds, in no order. Reads no
/// file's data. `password` is for an archive whose list is encrypted.
pub fn list(path: &[u8], inner: &[u8], password: Option<&[u8]>) -> Result<Vec<Child>, i32> {
    // A reader's own bug must not end the app.
    catch_unwind(|| {
        let archive = Opened::open(path, password)?;
        let tree = archive.tree();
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
                    if let Some(entry) = node.entry {
                        child.mtime = child.mtime.max(archive.mtime(entry));
                        child.locked |= !node.folder && archive.locked(entry);
                        if !child.folder {
                            child.size = archive.size(entry);
                        }
                    }
                }
                child
            })
            .collect())
    })
    .unwrap_or(Err(E_DAMAGED))
}
