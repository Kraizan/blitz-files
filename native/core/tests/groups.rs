//! How good the groups are, on made-up documents. Run with `--nocapture` for the table.

mod made_up;

use blitz_core::docs::groups::{find, Group};
use blitz_core::docs::View;
use made_up::{Made, ROOT};
use std::collections::{BTreeSet, HashMap};

#[derive(Default)]
struct Score {
    truth: usize,
    found: usize,
    groups: usize,
    wrong: usize,
    misfiled: usize,
}

/// A group is right if four files in five belong to one known group; the others in it are
/// misfiled. A known narrow group is found if a right group has most of its files.
fn score(docs: &[Made], view: &View, groups: &[Group], verbose: bool) -> Score {
    let kinds: HashMap<Vec<u8>, &Made> =
        docs.iter().map(|d| (format!("{ROOT}/{}", d.name).into_bytes(), d)).collect();
    let narrow: BTreeSet<&str> =
        docs.iter().filter_map(|d| d.kinds.first().map(String::as_str)).collect();
    let mut found = BTreeSet::new();
    let mut score = Score { truth: narrow.len(), groups: groups.len(), ..Score::default() };
    for group in groups {
        let members: Vec<&Made> =
            group.members.iter().map(|&id| kinds[&view.doc(id).unwrap().path]).collect();
        let mut labels: HashMap<&str, usize> = HashMap::new();
        for doc in &members {
            doc.kinds.iter().for_each(|k| *labels.entry(k).or_default() += 1);
        }
        let best = labels.iter().max_by_key(|(k, &n)| (n, std::cmp::Reverse(k.len())));
        let right = best.filter(|(_, &n)| n * 5 >= members.len() * 4);
        if verbose {
            println!("  {:<24} {:>3} files  {:.2}  {}", group.name, members.len(), group.strength,
                right.map_or("WRONG", |(k, _)| k));
            if right.is_none() {
                members.iter().for_each(|m| println!("      {}", m.name));
            }
        }
        match right {
            Some((label, &n)) => {
                score.misfiled += members.len() - n;
                for &k in &narrow {
                    let all = docs.iter().filter(|d| d.kinds.first().is_some_and(|f| f == k)).count();
                    let here = members.iter().filter(|d| d.kinds.first().is_some_and(|f| f == k)).count();
                    // Right for its own group, or a wider one that holds the narrow one.
                    let holds = *label == k || members.iter().any(|d| {
                        d.kinds.first().is_some_and(|f| f == k) && d.kinds.iter().any(|x| x == label)
                    });
                    if holds && here * 10 >= all * 6 {
                        found.insert(k);
                    }
                }
            }
            None => score.wrong += 1,
        }
    }
    if verbose {
        let missed: Vec<_> = narrow.difference(&found).collect();
        println!("  not found: {missed:?}");
    }
    score.found = found.len();
    score
}

#[test]
fn finds_the_known_groups_and_few_others() {
    let mut table = String::from(
        "set              docs  known found  groups wrong misfiled\n");
    let mut reported = Vec::new();
    for (name, which, seed, text) in [
        ("tuning", 0, 7, true), ("report", 1, 1234, true), ("report seed 2", 1, 99, true),
        ("report seed 3", 1, 5150, true), ("report seed 4", 0, 31337, true),
        ("report no text", 1, 1234, false),
    ] {
        let docs = made_up::world(which, seed);
        let dir = made_up::temporary(&format!("groups-{seed}-{text}"));
        let store = made_up::store(&dir, &docs, 40);
        let view = store.view();
        let groups = find(&view, text);
        println!("{name}:");
        let s = score(&docs, &view, &groups, true);
        table += &format!("{name:<16} {:>4} {:>6} {:>5} {:>7} {:>5} {:>8}\n",
            docs.len(), s.truth, s.found, s.groups, s.wrong, s.misfiled);
        reported.push((name, text, s));
        std::fs::remove_dir_all(dir).unwrap();
    }
    println!("{table}");
    for (name, text, s) in reported {
        assert_eq!(s.wrong, 0, "{name}");
        if text {
            assert!(s.found * 10 >= s.truth * 8, "{name}: {} of {}", s.found, s.truth);
            assert!(s.misfiled <= 3, "{name}: {}", s.misfiled);
        }
    }
}

fn found_among(docs: &[Made], name: &str) -> Vec<(String, usize, usize)> {
    let dir = made_up::temporary(name);
    let store = made_up::store(&dir, docs, 40);
    let view = store.view();
    let out = find(&view, true)
        .into_iter()
        .map(|g| {
            let named = g.members.iter()
                .filter(|&&id| {
                    let path = String::from_utf8_lossy(&view.doc(id).unwrap().path).into_owned();
                    path.to_lowercase().rsplit('/').next().unwrap().contains(&g.name.to_lowercase())
                })
                .count();
            (g.name, g.members.len(), named)
        })
        .collect();
    std::fs::remove_dir_all(dir).unwrap();
    out
}

/// A person's name over some files is no name for others that merely use the same words.
#[test]
fn a_name_does_not_stand_for_files_that_lack_it() {
    for words in [25, 40, 80, 200] {
        for seed in [3, 17, 40] {
            let docs = made_up::alike(8, 17, words, seed);
            let groups = found_among(&docs, &format!("alike-{words}-{seed}"));
            println!("{words} words, seed {seed}: {groups:?}");
            for (name, members, named) in &groups {
                if ["Asha", "Verma"].contains(&name.as_str()) {
                    assert!(named * 2 > *members, "{name}: {named} of {members}");
                }
            }
        }
    }
}

/// One person's name in many names, over files that are nothing alike, names no group.
#[test]
fn a_person_in_many_names_is_no_group() {
    for seed in [3, 17, 40] {
        let docs: Vec<Made> = made_up::alike(12, 0, 60, seed)
            .into_iter()
            .skip(12)
            .enumerate()
            .map(|(i, mut d)| {
                if i < 14 {
                    d.name = format!("Asha Verma {i}{}", d.name);
                }
                d
            })
            .collect();
        let groups = found_among(&docs, &format!("person-{seed}"));
        assert!(groups.is_empty(), "{groups:?}");
    }
}
