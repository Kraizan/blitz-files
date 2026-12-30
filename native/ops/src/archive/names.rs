//! The names inside a ZIP, made safe: what may become a file name, and the one tree that both the
//! list on screen and extraction are read from, so that what is shown is what comes out.

use std::collections::HashMap;

/// Folders inside folders that a name may have.
const MAX_DEPTH: usize = 100;
const MAX_NAME: usize = 255;
/// Files and folders, whatever the archive claims.
pub(crate) const MAX_NODES: usize = 500_000;

/// The upper half of code page 437, which a ZIP's names are in unless they say otherwise.
const CP437: &str = "ÇüéâäàåçêëèïîìÄÅÉæÆôöòûùÿÖÜ¢£¥₧ƒáíóúñÑªº¿⌐¬½¼¡«»░▒▓│┤╡╢╖╕╣║╗╝╜╛┐└┴┬├─┼╞╟╚╔╩╦╠═╬╧╨╤╥╙╘╒╓╫╪┘┌█▄▌▐▀αßΓπΣσµτΦΘΩδ∞φε∩≡±≥≤⌠⌡÷≈°∙·√ⁿ²■\u{a0}";

/// A name as UTF-8. Many tools write UTF-8 without saying so, so that is tried first.
pub(crate) fn decode(raw: &[u8]) -> Vec<u8> {
    if std::str::from_utf8(raw).is_ok() {
        return raw.to_vec();
    }
    let high: Vec<char> = CP437.chars().collect();
    let text: String = raw
        .iter()
        .map(|&b| if b < 128 { b as char } else { high[usize::from(b - 128)] })
        .collect();
    text.into_bytes()
}

/// The components of an entry's name, or None if it could lead outside the folder it is put in,
/// or can't be a path at all. "." and empty parts are dropped.
pub(crate) fn components(name: &[u8]) -> Option<Vec<&[u8]>> {
    if name.first() == Some(&b'/') || name.contains(&0) {
        return None;
    }
    let mut parts = Vec::new();
    for part in name.split(|&b| b == b'/') {
        match part {
            b"" | b"." => {}
            b".." => return None,
            _ if part.len() > MAX_NAME => return None,
            _ => parts.push(part),
        }
    }
    (parts.len() <= MAX_DEPTH).then_some(parts)
}

pub(crate) struct Node {
    /// Unique within its folder.
    pub(crate) name: Vec<u8>,
    pub(crate) folder: bool,
    /// The entry this is, if the archive has one for it.
    pub(crate) entry: Option<usize>,
    pub(crate) children: Vec<usize>,
}

/// Node 0 is the archive's top.
pub(crate) struct Tree {
    pub(crate) nodes: Vec<Node>,
    /// (folder, name shown) to node.
    shown: HashMap<(usize, Vec<u8>), usize>,
    /// (folder, name in the archive) to the folder node made for it.
    folders: HashMap<(usize, Vec<u8>), usize>,
    /// The number to try next for a name already used, so that a thousand of one name stay quick.
    next: HashMap<(usize, Vec<u8>), u32>,
}

impl Tree {
    pub(crate) fn new() -> Tree {
        let top = Node { name: Vec::new(), folder: true, entry: None, children: Vec::new() };
        let (shown, folders, next) = Default::default();
        Tree { nodes: vec![top], shown, folders, next }
    }

    fn add(&mut self, parent: usize, name: &[u8], folder: bool, entry: Option<usize>) -> Option<usize> {
        if self.nodes.len() > MAX_NODES {
            return None;
        }
        // A second file of one name, or a file and a folder of one name, both stay.
        let mut shown = name.to_vec();
        if self.shown.contains_key(&(parent, shown.clone())) {
            let n = self.next.entry((parent, shown.clone())).or_insert(1);
            loop {
                shown = crate::numbered(name, *n, folder);
                *n += 1;
                if !self.shown.contains_key(&(parent, shown.clone())) {
                    break;
                }
            }
        }
        let at = self.nodes.len();
        self.shown.insert((parent, shown.clone()), at);
        self.nodes.push(Node { name: shown, folder, entry, children: Vec::new() });
        self.nodes[parent].children.push(at);
        Some(at)
    }

    fn folder(&mut self, parent: usize, name: &[u8]) -> Option<usize> {
        let key = (parent, name.to_vec());
        if let Some(&at) = self.folders.get(&key) {
            return Some(at);
        }
        let at = self.add(parent, name, true, None)?;
        self.folders.insert(key, at);
        Some(at)
    }

    /// False if the archive has more than can be handled.
    pub(crate) fn insert(&mut self, parts: &[&[u8]], folder: bool, entry: usize) -> bool {
        let Some((last, parents)) = parts.split_last() else { return true };
        let mut at = 0;
        for part in parents {
            let Some(next) = self.folder(at, part) else { return false };
            at = next;
        }
        if folder {
            let Some(made) = self.folder(at, last) else { return false };
            self.nodes[made].entry = Some(entry);
            true
        } else {
            self.add(at, last, false, Some(entry)).is_some()
        }
    }

    /// The node at a path of shown names below the top; "" is the top.
    pub(crate) fn find(&self, path: &[u8]) -> Option<usize> {
        path.split(|&b| b == b'/')
            .filter(|p| !p.is_empty())
            .try_fold(0, |at, part| self.shown.get(&(at, part.to_vec())).copied())
    }
}
