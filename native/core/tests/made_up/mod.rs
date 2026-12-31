//! Made-up documents whose right groups are known, in English, Hindi and Spanish. Every name,
//! company and person is invented. Two worlds with different names and words: the group rules
//! were tuned on the first and are reported on the second.

#![allow(dead_code)]

use blitz_core::docs::{Found, Reading, Store, EMPTY, LOCKED, READ};
use std::collections::HashSet;

pub struct Made {
    pub name: String,
    pub size: u64,
    pub mtime: i64,
    pub pages: Vec<String>,
    pub status: u8,
    /// The groups this file rightly belongs to, the narrowest first. Empty for a one-off.
    pub kinds: Vec<String>,
}

pub struct Random(u64);

impl Random {
    pub fn new(seed: u64) -> Random {
        Random(seed.wrapping_mul(0x2545_F491_4F6C_DD1D) | 1)
    }

    pub fn below(&mut self, n: usize) -> usize {
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 7;
        self.0 ^= self.0 << 17;
        ((self.0 >> 33) as usize) % n.max(1)
    }

    fn pick<'a>(&mut self, from: &[&'a str]) -> &'a str {
        from[self.below(from.len())]
    }
}

/// A pronounceable word that belongs to no language, in Latin or Devanagari letters.
pub fn word(random: &mut Random, hindi: bool) -> String {
    let (consonants, vowels): (&[&str], &[&str]) = if hindi {
        (&["क", "ख", "ग", "च", "ज", "ट", "ड", "त", "द", "न", "प", "ब", "म", "य", "र", "ल", "व", "स", "ह"],
            &["ा", "ि", "ी", "ु", "े", "ो", "", "्र"])
    } else {
        (&["b", "c", "d", "f", "g", "k", "l", "m", "n", "p", "r", "s", "t", "v", "tr", "pl", "st"],
            &["a", "e", "i", "o", "u", "ai", "or", "en"])
    };
    let mut out = String::new();
    for _ in 0..2 + random.below(3) {
        out.push_str(random.pick(consonants));
        out.push_str(random.pick(vowels));
    }
    out
}

#[derive(Clone, Copy, PartialEq)]
pub enum Language {
    English,
    Hindi,
    Spanish,
}
use Language::*;

/// The words of a language that any document may have, the commonest first.
struct General {
    glue: Vec<&'static str>,
    others: Vec<String>,
}

impl General {
    fn new(language: Language, random: &mut Random) -> General {
        let glue = match language {
            English => "the of and to in for is on your with this that by from as be are or at date please total number name address page details",
            Spanish => "de la el en y que los del las por con para una su es al como más fecha total número nombre dirección página datos",
            Hindi => "और के का की है में से को पर यह कि लिए एक नहीं कृपया तिथि कुल संख्या नाम पता पृष्ठ विवरण",
        };
        General {
            glue: glue.split(' ').collect(),
            others: (0..1200).map(|_| word(random, language == Hindi)).collect(),
        }
    }

    /// `count` words as text has them: a few very common, a long tail of rare ones.
    fn say(&self, out: &mut String, random: &mut Random, count: usize) {
        for _ in 0..count {
            if random.below(10) < 4 {
                out.push_str(random.pick(&self.glue));
            } else {
                // Two draws, the smaller: the early words come more often.
                let at = random.below(self.others.len()).min(random.below(self.others.len()));
                out.push_str(&self.others[at]);
            }
            out.push(' ');
        }
    }
}

/// What files of one kind share: its words, most of which each file has.
struct Template {
    own: Vec<String>,
    language: Language,
}

struct World {
    random: Random,
    general: [General; 3],
    docs: Vec<Made>,
    owner: [String; 2],
}

impl World {
    fn template(&mut self, language: Language, shared: &str, made_up: usize) -> Template {
        let mut own: Vec<String> = shared.split_whitespace().map(str::to_string).collect();
        own.extend((0..made_up).map(|_| word(&mut self.random, language == Hindi)));
        Template { own, language }
    }

    /// A document of `parts`, each a template and the chance per cent of each of its words,
    /// among general words.
    fn add(&mut self, name: String, parts: &[(&Template, usize)], general: usize, kinds: &[&str]) {
        let language = parts.first().map_or(English, |p| p.0.language);
        let mut pages = Vec::new();
        let page_count = 1 + self.random.below(3);
        for page in 0..page_count {
            let mut text = String::new();
            for (template, chance) in parts {
                for w in &template.own {
                    if self.random.below(100) < *chance {
                        text.push_str(w);
                        text.push(' ');
                    }
                }
            }
            let at = language as usize;
            self.general[at].say(&mut text, &mut self.random, general / page_count);
            for _ in 0..12 {
                text.push_str(&format!("{} ", self.random.below(1_000_000)));
            }
            // The owner's name stands in most of their papers.
            if page == 0 && self.random.below(100) < 70 {
                text.push_str(&format!("{} {} ", self.owner[0], self.owner[1]));
            }
            pages.push(text);
        }
        let size = 20_000 + self.random.below(3_000_000) as u64;
        let mtime = 1_700_000_000 + self.random.below(40_000_000) as i64;
        self.docs.push(Made {
            name, size, mtime, pages, status: READ,
            kinds: kinds.iter().map(|k| k.to_string()).collect(),
        });
    }

    fn unread(&mut self, name: String, status: u8, kinds: &[&str]) {
        let size = 20_000 + self.random.below(3_000_000) as u64;
        self.docs.push(Made {
            name, size, mtime: 1_700_000_000 + self.random.below(40_000_000) as i64,
            pages: Vec::new(), status, kinds: kinds.iter().map(|k| k.to_string()).collect(),
        });
    }

    fn copy(&mut self, at: usize) {
        let original = &self.docs[at];
        let name = original.name.replace(".pdf", " (1).pdf");
        let made = Made {
            name, pages: original.pages.clone(), kinds: original.kinds.clone(), size: original.size,
            mtime: original.mtime + 60, status: original.status,
        };
        self.docs.push(made);
    }
}

const MONTHS: [&str; 12] =
    ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];
const MESES: [&str; 12] = ["enero", "febrero", "marzo", "abril", "mayo", "junio", "julio",
    "agosto", "septiembre", "octubre", "noviembre", "diciembre"];
const MAHINE: [&str; 12] = ["जनवरी", "फरवरी", "मार्च", "अप्रैल", "मई", "जून", "जुलाई", "अगस्त",
    "सितंबर", "अक्टूबर", "नवंबर", "दिसंबर"];

/// World 0 is for tuning, world 1 for reporting.
pub fn world(which: usize, seed: u64) -> Vec<Made> {
    let mut random = Random::new(seed);
    let general = [English, Hindi, Spanish].map(|l| General::new(l, &mut random));
    // General is indexed by Language, in the order it is declared.
    let owner = [["priya", "raman"], ["devan", "kulkarni"]][which].map(str::to_string);
    let mut w = World { random, general, docs: Vec::new(), owner };
    let banks = [["Norvik", "Halcyon", "Banco Solmar"], ["Kestrel", "Meridian", "Banco Ribera"]][which];
    let owner_title = ["Priya Raman", "Devan Kulkarni"][which];

    let statement = w.template(English,
        "account statement balance opening closing transaction debit credit interest branch period withdrawal deposit", 30);
    let extracto = w.template(Spanish,
        "cuenta extracto saldo inicial final movimientos cargo abono interés sucursal periodo retiro depósito", 30);
    for (b, bank) in banks.iter().enumerate() {
        let spanish = b == 2;
        let house = w.template(if spanish { Spanish } else { English }, &bank.to_lowercase(), 30);
        let count = [11, 7, 6][b];
        let label = format!("statements-{b}");
        let all = if spanish { "extractos" } else { "statements" };
        for m in 0..count {
            let name = if spanish {
                format!("Extracto {bank} {} 2024.pdf", MESES[m])
            } else if b == 1 && m % 3 == 0 {
                format!("{bank}_Statements_{}_2024.pdf", MONTHS[m])
            } else {
                format!("{bank}_Statement_{}_2024.pdf", MONTHS[m])
            };
            let template = if spanish { &extracto } else { &statement };
            // Two of the first bank's arrive by chat, under names that say nothing.
            let name = if b == 0 && m >= 9 {
                format!("DOC-2024{:02}15-WA00{:02}.pdf", m + 1, m)
            } else {
                name
            };
            w.add(name, &[(template, 92), (&house, 90)], [110, 60, 25][b], &[&label, all]);
        }
    }
    let payslips = w.template(English,
        "payslip salary basic allowance deduction earnings employee designation netpay provident gross", 50);
    for m in 0..6 {
        w.add(format!("DOC-2024{:02}01-WA01{:02}.pdf", m + 1, m), &[(&payslips, 92)], 30, &["payslips"]);
    }

    // Tickets of different companies: little in common but what every ticket says.
    let travel = w.template(English, "ticket passenger departure arrival seat booking journey fare class gate boarding", 8);
    let places = ["Valmora", "Tessin", "Orvieto", "Kalpa", "Brenner", "Ostia"];
    let carriers = [["SkyHopper", "RailNova", "BlueCoach", "AeroLynx", "FerryLine", "MetroJet"],
        ["CloudWing", "IronRoad", "GreenBus", "PolarAir", "BayCruise", "SwiftJet"]][which];
    for (i, carrier) in carriers.iter().enumerate() {
        let house = w.template(English, &carrier.to_lowercase(), 40);
        let name = match i % 3 {
            0 => format!("{carrier} ticket {}.pdf", places[i]),
            1 => format!("Ticket_{}_{carrier}.pdf", places[i]),
            _ => format!("{} ticket.pdf", places[i]),
        };
        w.add(name, &[(&travel, 85), (&house, 95)], 70, &["tickets"]);
    }

    let vendors = [["Quillworks", "Brightpan"], ["Lumenforge", "Cedarbox"]][which];
    let invoice = w.template(English, "invoice amount due tax subtotal quantity unit price billed payment terms", 12);
    for (v, vendor) in vendors.iter().enumerate() {
        let house = w.template(English, &vendor.to_lowercase(), 25);
        let label = format!("invoices-{v}");
        for n in 0..[8, 5][v] {
            let plural = if n == 0 { "Invoices" } else { "Invoice" };
            w.add(format!("{plural}_{vendor}_{}.pdf", 1040 + n * 7), &[(&invoice, 90), (&house, 90)], 80,
                &[&label, "invoices"]);
        }
    }

    let course = [["Thermodynamics", "entropy enthalpy isothermal adiabatic carnot reversible heat"],
        ["Macroeconomics", "inflation demand supply fiscal monetary output equilibrium"]][which];
    let subject = format!("{} {}", course[0].to_lowercase(), course[1]);
    let lectures = w.template(English, &subject, 60);
    for n in 1..=9 {
        let name = match n {
            8 => "tutorial sheet final.pdf".to_string(),
            9 => format!("DOC-20240310-WA{n:04}.pdf"),
            _ => format!("{} lecture {n}.pdf", course[0]),
        };
        w.add(name, &[(&lectures, 65)], 130, &["course"]);
    }

    let bijli = w.template(Hindi, "बिजली बिल उपभोक्ता मीटर यूनिट खपत भुगतान राशि देय विद्युत", 30);
    for m in 0..6 {
        let spelled = if m == 4 { "विद्युत" } else { "बिजली" };
        w.add(format!("{spelled} बिल {}.pdf", MAHINE[m]), &[(&bijli, 90)], 70, &["hindi-electricity"]);
    }
    let fees = w.template(Hindi, "विद्यालय शुल्क रसीद छात्र कक्षा अभिभावक जमा सत्र", 30);
    for m in 0..4 {
        w.add(format!("शुल्क रसीद {}.pdf", MAHINE[m + 6]), &[(&fees, 90)], 60, &["hindi-fees"]);
    }
    let luz = w.template(Spanish, "factura electricidad suministro consumo potencia contador importe lectura", 30);
    for m in 0..6 {
        let plural = if m == 2 { "Facturas" } else { "Factura" };
        w.add(format!("{plural} luz {}.pdf", MESES[m]), &[(&luz, 90)], 70, &["spanish-power"]);
    }

    // One-offs. Several share a word of the name with nothing else in common.
    let ones = [
        "new form.pdf", "Application form.pdf", "Admission form 2024.pdf", "new rent agreement.pdf",
        "new offer.pdf", "Claim form final.pdf", "Letter to landlord.pdf", "Cover letter.pdf",
        "recommendation letter.pdf", "final report.pdf", "annual report.pdf", "medical report.pdf",
        "warranty card.pdf", "user manual.pdf", "city map.pdf", "recipe book.pdf",
        "statement of purpose.pdf", "project plan final.pdf", "meeting notes new.pdf",
        "insurance policy.pdf", "vehicle registration.pdf", "marksheet.pdf",
        "carta de recomendación.pdf", "contrato nuevo.pdf", "नया फॉर्म.pdf", "आवेदन फॉर्म.pdf",
    ];
    for (i, name) in ones.iter().enumerate() {
        let language = match i { 22 | 23 => Spanish, 24 | 25 => Hindi, _ => English };
        let own = w.template(language, "", 40);
        w.add(name.to_string(), &[(&own, 80)], 150, &[]);
    }
    // The owner's name heads many different things.
    for what in ["resume", "passport", "certificate", "new photo id", "address proof",
        "degree", "licence"] {
        let own = w.template(English, "", 35);
        w.add(format!("{owner_title} {what}.pdf"), &[(&own, 80)], 110, &[]);
    }
    for n in 0..14 {
        let own = w.template(English, "", 40);
        w.add(format!("DOC-2024{:02}{:02}-WA{:04}.pdf", 1 + n % 12, 1 + n, 200 + n), &[(&own, 80)], 130, &[]);
    }
    for n in 0..10 {
        w.unread(format!("Scan_2024-{:02}-{:02}.pdf", 1 + n % 12, 3 + n), EMPTY, &[]);
    }
    w.unread("new form scan.pdf".into(), EMPTY, &[]);
    for n in 0..3 {
        w.unread(format!("{}_Statement_locked_{n}.pdf", banks[1]), LOCKED, &["statements-1", "statements"]);
    }
    for n in 0..2 {
        w.unread(format!("secret {n}.pdf"), LOCKED, &[]);
    }
    for at in [0, 3, 12, 40, 41] {
        w.copy(at);
    }
    w.docs
}

/// `count` more one-offs and series, for timing large collections.
pub fn many(count: usize, seed: u64) -> Vec<Made> {
    let mut random = Random::new(seed);
    let general = [English, Hindi, Spanish].map(|l| General::new(l, &mut random));
    let mut w = World { random, general, docs: Vec::new(), owner: ["ana".into(), "vela".into()] };
    let series: Vec<(String, Template)> = (0..count / 100 + 1)
        .map(|_| {
            let name = word(&mut w.random, false);
            let template = w.template(English, &name.clone(), 20);
            (name, template)
        })
        .collect();
    while w.docs.len() < count {
        let n = w.docs.len();
        if n % 3 == 0 {
            let (name, template) = &series[w.random.below(series.len())];
            w.add(format!("{name}_report_{n}.pdf"), &[(template, 90)], 450, &[]);
        } else {
            let own = w.template(English, "", 80);
            let name = word(&mut w.random, false);
            w.add(format!("{name} {n}.pdf"), &[(&own, 85)], 500, &[]);
        }
    }
    w.docs
}

pub const ROOT: &str = "/storage/emulated/0/Documents";

/// An index of `docs` in `dir`, added in batches as reading does.
pub fn store(dir: &std::path::Path, docs: &[Made], batch: usize) -> Store {
    let _ = std::fs::remove_dir_all(dir);
    let mut store = Store::open(dir.as_os_str().as_encoded_bytes());
    store.sync(docs.iter().map(found).collect(), &HashSet::new(), true).unwrap();
    for part in docs.chunks(batch) {
        store.add(part.iter().map(reading).collect()).unwrap();
    }
    store
}

pub fn found(d: &Made) -> Found {
    Found { path: format!("{ROOT}/{}", d.name).into_bytes(), size: d.size, mtime: d.mtime }
}

pub fn reading(d: &Made) -> Reading {
    Reading {
        path: format!("{ROOT}/{}", d.name).into_bytes(), size: d.size, mtime: d.mtime,
        status: d.status, pages: d.pages.clone(), title: Some(String::new()),
    }
}

pub fn temporary(name: &str) -> std::path::PathBuf {
    std::env::temp_dir().join(format!("blitz-docs-{name}-{}", std::process::id()))
}

/// One person's name over `letters` one-off letters, among `others` files without it, all written
/// from one small list of words, so that they are unnaturally alike; and unrelated papers.
pub fn alike(letters: usize, others: usize, words: usize, seed: u64) -> Vec<Made> {
    let mut random = Random::new(seed);
    let general = [English, Hindi, Spanish].map(|l| General::new(l, &mut random));
    let mut w = World { random, general, docs: Vec::new(), owner: ["ana".into(), "vela".into()] };
    let list: Vec<String> = (0..54).map(|_| word(&mut w.random, false)).collect();
    let text = |w: &mut World| {
        (0..words).map(|_| list[w.random.below(list.len())].clone()).collect::<Vec<_>>().join(" ")
    };
    let topics = ["leave", "rent", "notice", "request", "thanks", "refund", "visit", "change",
        "enquiry", "consent", "joining", "apology"];
    for i in 0..letters + others {
        let name = if i < letters {
            format!("Asha Verma {}.pdf", topics[i % topics.len()])
        } else {
            format!("{} {}.pdf", word(&mut w.random, false), i)
        };
        let pages = vec![text(&mut w)];
        w.docs.push(Made {
            name, size: 20_000 + i as u64, mtime: 1_700_000_000 + i as i64, pages, status: READ,
            kinds: Vec::new(),
        });
    }
    for n in 0..30 {
        let own = w.template(English, "", 40);
        let name = word(&mut w.random, false);
        w.add(format!("{name} {n}.pdf"), &[(&own, 80)], 130, &[]);
    }
    w.docs
}
