//! What "Free up space" shows: large files, old downloads, app installers, the bin's size, and
//! files that are identical byte for byte. Reads only; nothing here changes storage.

use crate::list::{scan_dir, SCAN_BUFFER};
use crate::packed::EntryType;
use std::collections::hash_map::DefaultHasher;
use std::collections::{HashMap, HashSet};
use std::ffi::OsStr;
use std::fs::{File, Metadata};
use std::hash::Hasher;
use std::os::unix::ffi::OsStrExt;
use std::os::unix::fs::{FileExt, MetadataExt};
use std::sync::atomic::{AtomicBool, Ordering};

/// How much of each end of a file is compared before all of it is.
const PART: u64 = 4 * 1024;
const CHUNK: usize = 128 * 1024;
/// Files of one group kept open at once; a larger group opens each for every chunk.
const MOST_OPEN: usize = 64;
const APK_ENDING: &[u8] = b".apk";
/// Photos that are looked at for ones like them. Never GIFs.
const PHOTO_ENDINGS: [&[u8]; 6] = [b".jpg", b".jpeg", b".png", b".webp", b".heic", b".heif"];
/// Left out of the old files, as photos and videos are not offered for their age.
const VIDEO_AND_PICTURE_ENDINGS: [&[u8]; 14] = [
    b".jpg", b".jpeg", b".png", b".webp", b".heic", b".heif", b".gif", b".bmp", b".dng", b".mp4",
    b".mkv", b".webm", b".mov", b".avi",
];
const MORE_VIDEO_ENDINGS: [&[u8]; 2] = [b".3gp", b".m4v"];
/// The old files are kept to the biggest of them, so that no list or file of them grows without end.
const MOST_UNUSED: usize = 5_000;
/// A smaller file is too little of a photo to compare.
const LEAST_PHOTO: u64 = 4 * 1024;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Found {
    pub path: Vec<u8>,
    pub size: u64,
    /// When last written, seconds.
    pub time: i64,
}

pub struct Candidate {
    pub found: Found,
    device: u64,
    inode: u64,
}

pub struct Limits {
    /// A file this large or larger is a large file.
    pub large: u64,
    /// A download that arrived before this, in seconds, is old.
    pub old_before: i64,
    /// Any file not written or moved since this is an old one.
    pub unused_before: i64,
    /// Smaller files aren't looked at for duplicates.
    pub least_duplicate: u64,
}

#[derive(Default)]
pub struct Survey {
    /// Biggest first, as are the next two.
    pub large: Vec<Found>,
    pub old: Vec<Found>,
    pub apks: Vec<Found>,
    /// Old files that none of the lists above has, biggest first; no photo or video, and nothing
    /// under `Android`, which is other apps'.
    pub unused: Vec<Found>,
    /// Newest first, so that shots of one burst are looked at together.
    pub photos: Vec<Found>,
    /// Files that may have a twin.
    pub candidates: Vec<Candidate>,
}

fn ends_with(name: &[u8], ending: &[u8]) -> bool {
    name.len() > ending.len() && name[name.len() - ending.len()..].eq_ignore_ascii_case(ending)
}

fn metadata(path: &[u8]) -> Option<Metadata> {
    std::fs::symlink_metadata(OsStr::from_bytes(path)).ok()
}

fn join(dir: &[u8], name: &[u8]) -> Vec<u8> {
    [dir, b"/", name].concat()
}

/// Calls `each` for every ordinary file under `dir`, never following a link. `skip` says which
/// entries, folders and files alike, to leave out. False if cancelled.
fn walk(
    dir: &[u8], cancel: &AtomicBool, skip: impl Fn(&[u8], &[u8]) -> bool,
    mut each: impl FnMut(Vec<u8>, &Metadata),
) -> bool {
    let mut buffer = vec![0u8; SCAN_BUFFER];
    let mut left = vec![dir.to_vec()];
    while let Some(folder) = left.pop() {
        let mut files = Vec::new();
        // A folder that can't be read holds nothing to offer.
        let _ = scan_dir(&folder, &mut buffer, |name, kind| {
            if skip(&folder, name) {
                return;
            }
            match kind {
                EntryType::Directory => left.push(join(&folder, name)),
                EntryType::File => files.push(join(&folder, name)),
                _ => {}
            }
        });
        for path in files {
            if cancel.load(Ordering::Relaxed) {
                return false;
            }
            if let Some(meta) = metadata(&path).filter(Metadata::is_file) {
                each(path, &meta);
            }
        }
        if cancel.load(Ordering::Relaxed) {
            return false;
        }
    }
    true
}

/// One pass over `root`, leaving out what is hidden (the bins too) and other apps' own data.
/// `downloads` is the downloads folder's name under the root. None if cancelled.
pub fn survey(root: &[u8], downloads: &[u8], limits: &Limits, cancel: &AtomicBool) -> Option<Survey> {
    let android = join(root, b"Android");
    let downloads = [&join(root, downloads)[..], b"/"].concat();
    let others = [&android[..], b"/"].concat();
    let skip = |folder: &[u8], name: &[u8]| {
        name.first() == Some(&b'.')
            // Storage ignores letter case.
            || name.eq_ignore_ascii_case(crate::BIN_NAME.as_bytes())
            || folder.eq_ignore_ascii_case(&android)
                && (name.eq_ignore_ascii_case(b"data") || name.eq_ignore_ascii_case(b"obb"))
    };
    let mut survey = Survey::default();
    let done = walk(root, cancel, skip, |path, meta| {
        let found = Found { path, size: meta.len(), time: meta.mtime() };
        let large = found.size >= limits.large;
        if large {
            survey.large.push(found.clone());
        }
        // A file moved or copied there keeps its old time of writing; its change time is when it
        // arrived, or later.
        let changed = meta.mtime().max(meta.ctime());
        let old = found.path.starts_with(&downloads) && changed < limits.old_before;
        if old {
            survey.old.push(found.clone());
        }
        let apk = ends_with(&found.path, APK_ENDING);
        if apk {
            survey.apks.push(found.clone());
        }
        if !large
            && !old
            && !apk
            && changed < limits.unused_before
            && !found.path.get(..others.len()).is_some_and(|p| p.eq_ignore_ascii_case(&others))
            && !VIDEO_AND_PICTURE_ENDINGS.iter().chain(&MORE_VIDEO_ENDINGS)
                .any(|e| ends_with(&found.path, e))
        {
            survey.unused.push(found.clone());
        }
        if found.size >= LEAST_PHOTO && PHOTO_ENDINGS.iter().any(|e| ends_with(&found.path, e)) {
            survey.photos.push(found.clone());
        }
        if found.size >= limits.least_duplicate {
            survey.candidates.push(Candidate { found, device: meta.dev(), inode: meta.ino() });
        }
    });
    if !done {
        return None;
    }
    for list in [&mut survey.large, &mut survey.old, &mut survey.apks, &mut survey.unused] {
        list.sort_by(|a, b| b.size.cmp(&a.size).then_with(|| a.path.cmp(&b.path)));
    }
    survey.unused.truncate(MOST_UNUSED);
    survey.photos.sort_by(|a, b| b.time.cmp(&a.time).then_with(|| a.path.cmp(&b.path)));
    Some(survey)
}

/// The bytes of the files in the bins of `root`. None if cancelled.
pub fn bin_bytes(root: &[u8], cancel: &AtomicBool) -> Option<u64> {
    let mut bytes = 0;
    for bin in [crate::BIN_NAME, crate::OLD_BIN_NAME] {
        let files = join(&join(root, bin.as_bytes()), b"files");
        if !walk(&files, cancel, |_, _| false, |_, meta| bytes += meta.len()) {
            return None;
        }
    }
    Some(bytes)
}

/// A hash of both ends, to tell files apart cheaply. Equality is never decided by it.
fn part_hash(found: &Found) -> Option<u64> {
    let file = File::open(OsStr::from_bytes(&found.path)).ok()?;
    let mut hasher = DefaultHasher::new();
    let mut buffer = [0u8; PART as usize];
    let head = PART.min(found.size);
    file.read_exact_at(&mut buffer[..head as usize], 0).ok()?;
    hasher.write(&buffer[..head as usize]);
    if found.size > PART {
        file.read_exact_at(&mut buffer[..head as usize], found.size - head).ok()?;
        hasher.write(&buffer[..head as usize]);
    }
    Some(hasher.finish())
}

struct Member<'a> {
    found: &'a Found,
    file: Option<File>,
}

impl Member<'_> {
    fn read(&mut self, at: u64, into: &mut [u8], keep: bool) -> std::io::Result<()> {
        if let Some(file) = &self.file {
            return file.read_exact_at(into, at);
        }
        let file = File::open(OsStr::from_bytes(&self.found.path))?;
        file.read_exact_at(into, at)?;
        if keep {
            self.file = Some(file);
        }
        Ok(())
    }

    /// Whether the file is still the one that was surveyed.
    fn unchanged(&self) -> bool {
        metadata(&self.found.path)
            .is_some_and(|m| m.len() == self.found.size && m.mtime() == self.found.time)
    }
}

/// The sets of identical files among `members`, all of one size: every member is read once, a
/// chunk at a time, side by side with the others it has matched so far. A file that has no twin
/// left is read no further. None if cancelled.
fn identical<'a>(members: Vec<Member<'a>>, size: u64, cancel: &AtomicBool) -> Option<Vec<Vec<Member<'a>>>> {
    let keep = members.len() <= MOST_OPEN;
    let mut groups = vec![members];
    let mut chunk = vec![0u8; CHUNK];
    let mut at = 0;
    while at < size && !groups.is_empty() {
        let length = (size - at).min(CHUNK as u64) as usize;
        let mut next = Vec::new();
        for group in groups {
            let mut split: Vec<(Vec<u8>, Vec<Member>)> = Vec::new();
            for mut member in group {
                if cancel.load(Ordering::Relaxed) {
                    return None;
                }
                if member.read(at, &mut chunk[..length], keep).is_err() {
                    continue;
                }
                match split.iter_mut().find(|(bytes, _)| bytes[..] == chunk[..length]) {
                    Some((_, same)) => same.push(member),
                    None => split.push((chunk[..length].to_vec(), vec![member])),
                }
            }
            next.extend(split.into_iter().map(|(_, same)| same).filter(|same| same.len() > 1));
        }
        groups = next;
        at += length as u64;
    }
    Some(groups)
}

/// Stands for the files that could be duplicates, by path, size and time: the same number, the
/// same duplicates, and no need to read them again. Never 0.
pub fn candidates_key(candidates: &[Candidate]) -> u64 {
    let mut sizes: HashMap<u64, u32> = HashMap::new();
    for c in candidates {
        *sizes.entry(c.found.size).or_default() += 1;
    }
    let mut twins: Vec<&Found> =
        candidates.iter().map(|c| &c.found).filter(|f| sizes[&f.size] > 1).collect();
    twins.sort_by(|a, b| a.path.cmp(&b.path));
    let mut hasher = DefaultHasher::new();
    for found in twins {
        hasher.write_usize(found.path.len());
        hasher.write(&found.path);
        hasher.write_u64(found.size);
        hasher.write_i64(found.time);
    }
    hasher.finish().max(1)
}

/// The files that are identical to another, set by set: the set that would free the most first,
/// and in each the newest first. Each comes with its set's number. None if cancelled.
pub fn duplicates(candidates: &[Candidate], cancel: &AtomicBool) -> Option<Vec<(Found, u32)>> {
    let mut seen = HashSet::new();
    let mut sizes: HashMap<u64, Vec<&Found>> = HashMap::new();
    for c in candidates {
        // Two names of one file are not two copies.
        if seen.insert((c.device, c.inode)) {
            sizes.entry(c.found.size).or_default().push(&c.found);
        }
    }
    let mut sets: Vec<Vec<Found>> = Vec::new();
    for (size, files) in sizes.into_iter().filter(|(_, files)| files.len() > 1) {
        let mut parts: HashMap<u64, Vec<Member>> = HashMap::new();
        for found in files {
            if cancel.load(Ordering::Relaxed) {
                return None;
            }
            if let Some(hash) = part_hash(found) {
                parts.entry(hash).or_default().push(Member { found, file: None });
            }
        }
        for members in parts.into_values().filter(|m| m.len() > 1) {
            for same in identical(members, size, cancel)? {
                let mut set: Vec<Found> =
                    same.iter().filter(|m| m.unchanged()).map(|m| m.found.clone()).collect();
                if set.len() > 1 {
                    set.sort_by(|a, b| b.time.cmp(&a.time).then_with(|| a.path.cmp(&b.path)));
                    sets.push(set);
                }
            }
        }
    }
    let spare = |set: &[Found]| set[0].size * (set.len() as u64 - 1);
    sets.sort_by(|a, b| spare(b).cmp(&spare(a)).then_with(|| a[0].path.cmp(&b[0].path)));
    Some(
        sets.into_iter()
            .zip(0u32..)
            .flat_map(|(set, group)| set.into_iter().map(move |found| (found, group)))
            .collect(),
    )
}
