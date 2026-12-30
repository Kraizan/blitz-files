//! Packed list: i32 count, i32 offset[count + 1], u8 type[count], u8 blob[]. Little-endian.
//! A negative count is -errno and nothing follows it.

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum EntryType {
    File = 0,
    Directory = 1,
    Symlink = 2,
    Other = 3,
}

/// Packs `count` items. `items` is iterated twice: once to size the buffer, once to fill it.
pub fn pack<'a, I>(items: I) -> Vec<u8>
where
    I: Iterator<Item = (&'a [u8], u8)> + Clone,
{
    let (mut count, mut bytes) = (0usize, 0usize);
    for (name, _) in items.clone() {
        count += 1;
        bytes += name.len();
    }
    let total = 4 + (count + 1) * 4 + count + bytes;
    if total > i32::MAX as usize {
        return error(libc::EOVERFLOW);
    }
    let mut out = Vec::with_capacity(total);
    out.extend_from_slice(&(count as i32).to_le_bytes());
    let mut offset = 0i32;
    out.extend_from_slice(&offset.to_le_bytes());
    for (name, _) in items.clone() {
        offset += name.len() as i32;
        out.extend_from_slice(&offset.to_le_bytes());
    }
    out.extend(items.clone().map(|(_, ty)| ty));
    for (name, _) in items {
        out.extend_from_slice(name);
    }
    out
}

pub fn empty() -> Vec<u8> {
    pack(std::iter::empty())
}

/// `errno` is the positive error number.
pub fn error(errno: i32) -> Vec<u8> {
    (-errno.abs().max(1)).to_le_bytes().to_vec()
}

/// Bounds-checked reader over untrusted bytes.
pub struct Reader<'a> {
    data: &'a [u8],
    count: usize,
}

impl<'a> Reader<'a> {
    pub fn new(data: &'a [u8]) -> Option<Self> {
        let count = i32::from_le_bytes(data.get(..4)?.try_into().ok()?);
        let count = usize::try_from(count).ok()?;
        let header = count.checked_mul(5)?.checked_add(8)?;
        (data.len() >= header).then_some(Reader { data, count })
    }

    pub fn count(&self) -> usize {
        self.count
    }

    fn offset(&self, i: usize) -> Option<usize> {
        let at = 4 + i * 4;
        let raw = i32::from_le_bytes(self.data.get(at..at + 4)?.try_into().ok()?);
        usize::try_from(raw).ok()
    }

    pub fn name(&self, i: usize) -> Option<&'a [u8]> {
        if i >= self.count {
            return None;
        }
        let blob = self.data.get(8 + self.count * 5..)?;
        blob.get(self.offset(i)?..self.offset(i + 1)?)
    }

    pub fn kind(&self, i: usize) -> Option<u8> {
        (i < self.count).then(|| self.data[8 + self.count * 4 + i])
    }
}
