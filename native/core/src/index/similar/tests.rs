use super::*;
use crate::packed::EntryType;

/// An index of these paths, folders ending in '/', listed parents first.
fn made(paths: &[&str]) -> Index {
    let mut index = Index::new(b"/s");
    let mut folders: Vec<(String, u32)> = Vec::new();
    for path in paths {
        let trimmed = path.trim_end_matches('/');
        let (dir, name) = trimmed.rsplit_once('/').unwrap_or(("", trimmed));
        let parent = folders.iter().find(|f| f.0 == dir).map_or(ROOT, |f| f.1);
        let kind = if path.ends_with('/') { EntryType::Directory } else { EntryType::File };
        if path.ends_with('/') {
            folders.push((trimmed.to_string(), index.len() as u32));
        }
        index.push(name.as_bytes(), kind as u8, parent);
    }
    index
}

fn names(list: &[u8]) -> Vec<String> {
    let list = Reader::new(list).unwrap();
    (0..list.count())
        .map(|i| {
            let path = String::from_utf8_lossy(list.name(i).unwrap()).into_owned();
            path.rsplit('/').next().unwrap().to_string()
        })
        .collect()
}

/// (matches through extra words, similar names)
fn similar(index: &Index, query: &str, extras: &Extras) -> (Vec<String>, Vec<String>) {
    let live = AtomicBool::new(false);
    let exact = Reader::new(&index.search(query.as_bytes(), 200, &live)).unwrap().count();
    let found = index.similar(query.as_bytes(), 200, &Filter::default(), extras, exact, 10, &live);
    let mut first = names(&found.paths);
    let second = first.split_off(found.extra);
    (first, second)
}

fn finds(name: &str, query: &str) -> bool {
    similar(&made(&[name]), query, &Extras::default()).1 == [name]
}

fn packed(items: &[&str]) -> Vec<u8> {
    packed::pack(items.iter().map(|i| (i.as_bytes(), 0)))
}

#[test]
fn typos_by_length() {
    // Under four letters, none.
    assert!(!finds("car.txt", "cat"));
    // One from four: wrong, missing, extra and swapped letters.
    for query in ["bamk", "bnk", "baank", "abnk", "bakn"] {
        assert_eq!(finds("bank.txt", query), query.len() >= 4, "{query}");
    }
    assert!(!finds("bank.txt", "bxxk"));
    // Still one at seven, two from eight.
    assert!(!finds("invoice.txt", "imvoiec"));
    assert!(finds("insurance.txt", "insurnace"));
    assert!(finds("insurance.txt", "inshurence"));
    assert!(!finds("insurance.txt", "inshurenze"));
}

#[test]
fn separators_accents_and_every_word() {
    assert!(finds("Bank-Statement.pdf", "bankstatement"));
    assert!(finds("bank_state ment.pdf", "bankstatement"));
    assert!(finds("bankstatement.pdf", "bank-statement"));
    assert!(finds("aadhaar_card.pdf", "aadhar card"));
    assert!(!finds("aadhaar_card.pdf", "aadhar pass"));
    assert!(finds("Résumé final.doc", "resume"));
    // The same accent written on its own, as some systems store names.
    assert!(finds("Re\u{301}sume\u{301}.doc", "resume"));
    assert!(finds("resume.doc", "résumé"));
    assert!(finds("Zürich Łódź.jpg", "zurich lodz"));
    // Other scripts keep their marks, and a typo is one character, not one byte.
    assert!(finds("मेरा बैंक.pdf", "मेराबैंक"));
    assert!(finds("विवरणपत्र.pdf", "विवरनपत्र"));
}

#[test]
fn exact_matches_are_not_repeated_and_folders_count() {
    let index = made(&["Statements/", "Statements/hdfc_2024.pdf", "hdfc statement.pdf", "hbfc.pdf"]);
    let (extra, near) = similar(&index, "hdfc", &Extras::default());
    assert!(extra.is_empty());
    assert_eq!(near, ["hbfc.pdf"]);
    // A folder's name may hold a word, typo and all; one word has to be in the entry's own.
    let (_, near) = similar(&index, "statments hdfc", &Extras::default());
    // One typo in the folder's name beats two in the file's.
    assert_eq!(near, ["hdfc_2024.pdf", "hdfc statement.pdf"]);
    let (_, near) = similar(&index, "statments", &Extras::default());
    assert_eq!(near, ["Statements", "hdfc statement.pdf"]);
}

#[test]
fn similar_only_when_exact_are_few() {
    let index = made(&["bank.txt", "banc.txt"]);
    let live = AtomicBool::new(false);
    let all = Filter::default();
    let none = Extras::default();
    let ask = |exact, screenful| {
        names(&index.similar(b"bank", 200, &all, &none, exact, screenful, &live).paths)
    };
    assert_eq!(ask(1, 2), ["banc.txt"]);
    assert!(ask(2, 2).is_empty());
    live.store(true, Ordering::Relaxed);
    assert!(ask(1, 2).is_empty());
}

#[test]
fn filters_apply() {
    let index = made(&["banc.pdf", "banc.jpg"]);
    let live = AtomicBool::new(false);
    let filter = Filter { types: super::super::TYPE_IMAGE, ..Default::default() };
    let found = index.similar(b"bank", 200, &filter, &Extras::default(), 0, 10, &live);
    assert_eq!(names(&found.paths), ["banc.jpg"]);
}

#[test]
fn extra_words_count() {
    let index = made(&["Download/", "Download/document(3).pdf", "Download/hdfc.txt", "Download/a.pdf"]);
    let extras = index.extras(
        &packed(&["/s/Download/document(3).pdf", "/s/Download/hdfc.txt", "/s/gone.pdf"]),
        &packed(&["HDFCBank.com\nChrome", "hdfcbank.com", "hdfcbank.com"]),
    );
    // hdfc.txt matches by name, so it is the exact search's.
    let (extra, near) = similar(&index, "hdfc", &extras);
    assert_eq!(extra, ["document(3).pdf"]);
    assert!(near.is_empty());
    let (extra, _) = similar(&index, "chrome document", &extras);
    assert_eq!(extra, ["document(3).pdf"]);
    let (extra, near) = similar(&index, "hdfcbnak", &extras);
    assert!(extra.is_empty());
    assert_eq!(near, ["hdfc.txt", "document(3).pdf"]);
    // Extra words are not carried across lines.
    assert_eq!(similar(&index, "comchrome", &extras).0, Vec::<String>::new());
}

#[test]
fn marks_the_letters_that_matched() {
    assert_eq!(ranges("Bank-Statement.pdf", b"bankstatement"), [0, 14]);
    assert_eq!(ranges("aadhaar_card.pdf", b"aadhar card"), [0, 7, 8, 12]);
    assert_eq!(ranges("my statement", b"statmeent"), [3, 12]);
    assert_eq!(ranges("Re\u{301}sume.doc", b"resume"), [0, 7]);
    assert_eq!(ranges("\u{1f600} Résumé", b"resume"), [3, 9]);
    assert_eq!(ranges("xbank bank", b"bank"), [6, 10]);
    assert!(ranges("abc", b"zzzz").is_empty());
    assert!(ranges("", b"bank").is_empty());
}

#[test]
fn says_which_extra_words_explain() {
    let told = "hdfcbank.com\ncdn.example.net\nChrome";
    assert_eq!(explains("document(3).pdf", told, b"hdfc"), Some(0));
    assert_eq!(explains("document(3).pdf", told, b"chrome document"), Some(2));
    assert_eq!(explains("document(3).pdf", told, b"exmaple"), Some(1));
    assert_eq!(explains("hdfc.pdf", told, b"hdfc"), None);
    assert_eq!(explains("hdfc.pdf", told, b"zzzz"), None);
}

/// The bit-parallel matcher against the plain table that marks letters.
#[test]
fn matcher_agrees_with_the_table() {
    let mut state = 0x2545_F491_4F6C_DD1Du64;
    let mut next = |n: u64| {
        state ^= state << 13;
        state ^= state >> 7;
        state ^= state << 17;
        (state >> 33) % n
    };
    let mut text = |len: u64| -> String {
        (0..len).map(|_| ['a', 'b', 'c', 'd', 'é', 'क'][next(6) as usize]).collect()
    };
    for round in 0..20_000 {
        let word = text(1 + round % 12);
        let name = text(round % 23);
        let mut loose = Vec::new();
        loosen(name.as_bytes(), &mut loose);
        let word = Word::new(word.as_bytes()).unwrap();
        let chars: Vec<u32> = with_chars(&loose, |c| c.collect());
        let slow = (0..=word.allowed).find(|&typos| {
            let mut within = Word::new(&word.folded).unwrap();
            within.allowed = typos;
            place(&within, &chars, |_| false).is_some()
        });
        assert_eq!(word.distance(&loose, kinds(&loose)), slow.unwrap_or(NONE),
            "{} in {name}", String::from_utf8_lossy(&word.folded));
    }
}
