//! Folder listing, file index and search. No JNI and no writes outside the index cache file.
pub mod cleanup;
pub mod docs;
pub mod index;
mod list;
pub mod packed;
mod pool;
pub mod text;
mod sort;
mod totals;

/// The recycle bin's folder, directly under the storage root. The index leaves it out, so that
/// deleted files are never searched and never count towards a search's limit.
pub const BIN_NAME: &str = ".blitz-recycle-bin";
/// What the bin was called before. It takes the new name when the bin is first needed; where it
/// can't, or both are there, it is still a bin, and left out of listings and the index alike.
pub const OLD_BIN_NAME: &str = ".bolt-recycle-bin";

pub use index::Index;
pub use list::{list_dir, stat_entries};
pub use sort::{key_into, sort_listing, FOLDERS_FIRST, FOLDER_SIZES, UNSORTED};
pub use totals::folder_totals;
