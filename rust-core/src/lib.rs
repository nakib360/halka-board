//! HalkaBoard Rust core: Avro-style Bangla phonetic transliteration
//! and lightweight English word suggestions. Hot paths avoid heap
//! allocation beyond the returned string (stack buffers, bounded
//! top-N selection, borrowed dictionary words); designed for 2 GB
//! RAM devices. Kotlin calls in through the JNI entry points below.

use std::borrow::Cow;

fn common_word(w: &str) -> Option<&'static str> {
    Some(match w {
        "ami" => "আমি",
        "amar" => "আমার",
        "amra" => "আমরা",
        "apni" => "আপনি",
        "tumi" => "তুমি",
        "tomar" => "তোমার",
        "tara" => "তারা",
        "se" => "সে",
        "kemon" => "কেমন",
        "acho" => "আছো",
        "achen" => "আছেন",
        "achi" => "আছি",
        "ache" => "আছে",
        "bangla" => "বাংলা",
        "bangladesh" => "বাংলাদেশ",
        "bhalo" => "ভালো",
        "valo" => "ভালো",
        "dhonnobad" => "ধন্যবাদ",
        "ekhon" => "এখন",
        "tokhon" => "তখন",
        "kokhon" => "কখন",
        "ki" => "কি",
        "keno" => "কেন",
        "kothay" => "কোথায়",
        "kivabe" => "কীভাবে",
        "na" => "না",
        "ha" => "হ্যাঁ",
        "hya" => "হ্যাঁ",
        "hobe" => "হবে",
        "korbo" => "করব",
        "korchi" => "করছি",
        "kore" => "করে",
        "kora" => "করা",
        "jabo" => "যাব",
        "jabe" => "যাবে",
        "asbo" => "আসব",
        "asho" => "আসো",
        "onek" => "অনেক",
        "khub" => "খুব",
        "aj" => "আজ",
        "kal" => "কাল",
        "bhai" => "ভাই",
        "bon" => "বোন",
        "ma" => "মা",
        "baba" => "বাবা",
        "bondhu" => "বন্ধু",
        "manush" => "মানুষ",
        "desh" => "দেশ",
        "basa" => "বাসা",
        "bari" => "বাড়ি",
        "school" => "স্কুল",
        "porashona" => "পড়াশোনা",
        "boi" => "বই",
        "khabar" => "খাবার",
        "pani" => "পানি",
        "bhat" => "ভাত",
        "sundor" => "সুন্দর",
        "boro" => "বড়",
        "choto" => "ছোট",
        "notun" => "নতুন",
        "purano" => "পুরানো",
        "prothom" => "প্রথম",
        "ses" => "শেষ",
        "shuru" => "শুরু",
        "majhe" => "মাঝে",
        "upore" => "উপরে",
        "niche" => "নিচে",
        "samne" => "সামনে",
        "pichone" => "পিছনে",
        "bhitore" => "ভিতরে",
        "baire" => "বাইরে",
        "sokal" => "সকাল",
        "bikal" => "বিকাল",
        "rat" => "রাত",
        "din" => "দিন",
        "soptaho" => "সপ্তাহ",
        "mas" => "মাস",
        "bochor" => "বছর",
        "taka" => "টাকা",
        "kaj" => "কাজ",
        "somoy" => "সময়",
        "bhalobasa" => "ভালোবাসা",
        "bhalobashi" => "ভালোবাসি",
        "shubho" => "শুভ",
        "shuvo" => "শুভ",
        "jonmodin" => "জন্মদিন",
        "allah" => "আল্লাহ",
        "inshallah" => "ইনশাআল্লাহ",
        "assalamu" => "আসসালামু",
        "alaikum" => "আলাইকুম",
        "phone" => "ফোন",
        "mobile" => "মোবাইল",
        "computer" => "কম্পিউটার",
        "internet" => "ইন্টারনেট",
        "facebook" => "ফেসবুক",
        "chattogram" => "চট্টগ্রাম",
        "dhaka" => "ঢাকা",
        "halishahar" => "হালিশহর",
        "nakib" => "নাকিব",
        "muse" => "মিউজ",
        "cholo" => "চলো",
        "chai" => "চাই",
        "koro" => "করো",
        "bolo" => "বলো",
        "meye" => "মেয়ে",
        "chele" => "ছেলে",
        "samia" => "সামিয়া",
        "yahoo" => "ইয়াহু",
        _ => return None,
    })
}

#[rustfmt::skip] // generated table
mod avro_data;
use avro_data::{MatchType, Scope, CASE_SENSITIVE, CONSONANTS, PATTERNS, VOWELS};

#[rustfmt::skip] // generated dictionary
mod bangla_dict;
use bangla_dict::{BANGLA_RANK, BANGLA_WORDS};

mod personal;
mod clip;
mod emoji;
mod emoji_names;
mod undo;

fn is_vowel(c: char) -> bool {
    VOWELS.contains(c.to_ascii_lowercase())
}
fn is_consonant(c: char) -> bool {
    CONSONANTS.contains(c.to_ascii_lowercase())
}
fn is_punctuation(c: char) -> bool {
    !(is_vowel(c) || is_consonant(c))
}
fn is_exact(needle: &str, hay: &[char], start: isize, end: isize, negative: bool) -> bool {
    // Faithful to jsAvroPhonetic, including its strict `end < length` check.
    // Compares in place: no Vec<char> for the needle.
    let ok = start >= 0
        && (end as usize) < hay.len()
        && hay[start as usize..end as usize]
            .iter()
            .copied()
            .eq(needle.chars());
    ok ^ negative
}

/// The Avro Phonetic pattern engine, ported faithfully from
/// jsAvroPhonetic (OmicronLab, MPL-1.1): patterns are tried in table
/// order, first match wins, contextual rules (prefix/suffix vowel,
/// consonant, punctuation, exact) decide the replacement.
pub fn avro_parse(input: &str) -> String {
    // fixString: keep case only for case-sensitive letters. Composing
    // words are short, so the fixed chars live in a stack buffer; only
    // inputs over 32 chars spill to the heap.
    let mut stack = ['\0'; 32];
    let mut heap: Vec<char> = Vec::new();
    let mut n = 0usize;
    for c in input.chars() {
        let c = if CASE_SENSITIVE.contains(c.to_ascii_lowercase()) {
            c
        } else {
            c.to_ascii_lowercase()
        };
        if n < stack.len() {
            stack[n] = c;
        } else {
            if heap.is_empty() {
                heap.extend_from_slice(&stack);
            }
            heap.push(c);
        }
        n += 1;
    }
    let fixed: &[char] = if heap.is_empty() { &stack[..n] } else { &heap };
    let mut out = String::with_capacity(input.len() * 2);
    let mut cur: isize = 0;
    while (cur as usize) < fixed.len() {
        let start = cur;
        let mut matched = false;
        for pattern in PATTERNS {
            // Compare in place; collecting pattern.find into a Vec<char>
            // per attempt was hundreds of allocations per keypress.
            let end = cur + pattern.find.chars().count() as isize;
            if end as usize <= fixed.len()
                && fixed[start as usize..end as usize]
                    .iter()
                    .copied()
                    .eq(pattern.find.chars())
            {
                let prev = start - 1;
                for rule in pattern.rules {
                    let mut replace = true;
                    for m in rule.matches {
                        let chk = if m.mtype == MatchType::Suffix {
                            end
                        } else {
                            prev
                        };
                        let cond = match m.scope {
                            Scope::Punctuation => {
                                (chk < 0 && m.mtype == MatchType::Prefix)
                                    || (chk as usize >= fixed.len() && m.mtype == MatchType::Suffix)
                                    || (chk >= 0
                                        && (chk as usize) < fixed.len()
                                        && is_punctuation(fixed[chk as usize]))
                            }
                            Scope::Vowel => {
                                ((chk >= 0 && m.mtype == MatchType::Prefix)
                                    || ((chk as usize) < fixed.len()
                                        && m.mtype == MatchType::Suffix))
                                    && chk >= 0
                                    && (chk as usize) < fixed.len()
                                    && is_vowel(fixed[chk as usize])
                            }
                            Scope::Consonant => {
                                ((chk >= 0 && m.mtype == MatchType::Prefix)
                                    || ((chk as usize) < fixed.len()
                                        && m.mtype == MatchType::Suffix))
                                    && chk >= 0
                                    && (chk as usize) < fixed.len()
                                    && is_consonant(fixed[chk as usize])
                            }
                            Scope::Exact => {
                                let needle_len = m.value.chars().count() as isize;
                                let (s, e) = if m.mtype == MatchType::Suffix {
                                    (end, end + needle_len)
                                } else {
                                    (start - needle_len, start)
                                };
                                // is_exact already applies the negative flag
                                if !is_exact(m.value, fixed, s, e, m.negative) {
                                    replace = false;
                                }
                                // handled above; skip generic check
                                true
                            }
                        };
                        if m.scope != Scope::Exact && !(cond ^ m.negative) {
                            replace = false;
                            break;
                        }
                        if !replace {
                            break;
                        }
                    }
                    if replace {
                        out.push_str(rule.replace);
                        cur = end - 1;
                        matched = true;
                        break;
                    }
                }
                if matched {
                    break;
                }
                out.push_str(pattern.replace);
                cur = end - 1;
                matched = true;
                break;
            }
        }
        if !matched {
            out.push(fixed[cur as usize]);
        }
        cur += 1;
    }
    out
}

/// Transliterate one roman word: common-word overrides (exact lowercase
/// only, so capitals keep their Avro meaning) on top of the faithful
/// Avro pattern engine. Overrides fix everyday words whose spelling
/// the pure phonetic scheme renders differently than people expect
/// (acho -> আছো not আছ, dhaka -> ঢাকা not ধাকা, bhalo -> ভালো).
pub fn transliterate_word(input: &str) -> String {
    if input.is_empty() {
        return String::new();
    }
    if input.chars().all(|c| !c.is_ascii_uppercase()) {
        if let Some(w) = common_word(input) {
            return w.to_string();
        }
    }
    avro_parse(input)
}

/// Hard cap on core input: the IME caps composing at 64 chars, so
/// anything longer is a caller bug; truncating keeps transient
/// allocation bounded no matter what crosses the JNI boundary.
fn cap_input(input: &str) -> &str {
    const MAX: usize = 128;
    if input.len() <= MAX {
        return input;
    }
    let mut end = MAX;
    while !input.is_char_boundary(end) {
        end -= 1;
    }
    &input[..end]
}

/// Transliterate a full string, word by word, preserving separators.
/// Words are sliced out of `input` in place, not rebuilt char by char.
pub fn transliterate(input: &str) -> String {
    let input = cap_input(input);
    let mut out = String::with_capacity(input.len() * 2);
    let mut word_start: Option<usize> = None;
    for (i, ch) in input.char_indices() {
        if ch.is_ascii_alphanumeric() || matches!(ch, ',' | '`' | ':' | '^' | '$' | '.') {
            if word_start.is_none() {
                word_start = Some(i);
            }
        } else {
            if let Some(s) = word_start.take() {
                out.push_str(&transliterate_word(&input[s..i]));
            }
            out.push(ch);
        }
    }
    if let Some(s) = word_start {
        out.push_str(&transliterate_word(&input[s..]));
    }
    out
}

const WORDS: &str = include_str!("words.txt");

/// Top-3 English suggestions for a prefix (case-insensitive), as
/// borrowed words: no per-word String allocation on the JNI path.
fn suggest_refs(prefix: &str) -> ([&'static str; 3], usize) {
    let prefix = cap_input(prefix);
    // Borrow when to_lowercase would be the identity (the usual case:
    // the IME passes the composing word as typed, mostly lowercase).
    let p: Cow<'_, str> = if prefix.chars().all(|c| {
        let mut lower = c.to_lowercase();
        lower.next() == Some(c) && lower.next().is_none()
    }) {
        Cow::Borrowed(prefix)
    } else {
        Cow::Owned(prefix.to_lowercase())
    };
    let mut out = [""; 3];
    let mut n = 0;
    if !p.is_empty() {
        for w in WORDS.lines() {
            if w.len() >= p.len() && w.starts_with(&*p) {
                out[n] = w;
                n += 1;
                if n == 3 {
                    break;
                }
            }
        }
    }
    (out, n)
}

/// Top-3 English suggestions for a prefix (case-insensitive).
pub fn suggest(prefix: &str) -> Vec<String> {
    let (words, n) = suggest_refs(prefix);
    words[..n].iter().map(|w| w.to_string()).collect()
}

/// Join borrowed words with '\n' into one string (the JNI wire format)
/// without allocating a String per word first.
fn join_lines(words: &[&str]) -> String {
    let cap: usize = words.iter().map(|w| w.len() + 1).sum();
    let mut out = String::with_capacity(cap);
    for (i, w) in words.iter().enumerate() {
        if i > 0 {
            out.push('\n');
        }
        out.push_str(w);
    }
    out
}

// ---------- Bangla suggestions ----------

/// The Avro engine emits precomposed য়/ড়/ঢ়; the dictionary (like the
/// common-word overrides) stores them decomposed. Normalize before
/// matching so prefixes compare equal.
fn normalize_bn(s: &str) -> Cow<'_, str> {
    if !s.contains(['\u{9df}', '\u{9dc}', '\u{9dd}']) {
        return Cow::Borrowed(s);
    }
    let mut out = String::with_capacity(s.len() + 3);
    for c in s.chars() {
        match c {
            '\u{9df}' => out.push_str("য\u{9bc}"),
            '\u{9dc}' => out.push_str("ড\u{9bc}"),
            '\u{9dd}' => out.push_str("ঢ\u{9bc}"),
            c => out.push(c),
        }
    }
    Cow::Owned(out)
}

/// Up to 4 borrowed suggestion words on the stack (no Vec).
struct Top4 {
    items: [&'static str; 4],
    len: usize,
}

impl Top4 {
    fn new() -> Self {
        Top4 {
            items: [""; 4],
            len: 0,
        }
    }
    fn is_empty(&self) -> bool {
        self.len == 0
    }
    fn contains(&self, w: &str) -> bool {
        self.items[..self.len].contains(&w)
    }
    fn push(&mut self, w: &'static str) {
        debug_assert!(self.len < 4);
        if self.len < 4 {
            self.items[self.len] = w;
            self.len += 1;
        }
    }
    fn as_slice(&self) -> &[&'static str] {
        &self.items[..self.len]
    }
}

/// Bounded best-by-rank selection: keeps only the `cap` lowest-rank
/// candidates seen so far, in rank order, instead of collecting a
/// whole dictionary range and sorting it to show at most 4 words.
/// Insertion is stable (a candidate goes after equal ranks), matching
/// the old collect + stable sort + take exactly, ties included.
struct Best {
    items: [(u16, &'static str); 4],
    len: usize,
    cap: usize,
}

impl Best {
    fn new(cap: usize) -> Self {
        Best {
            items: [(0, ""); 4],
            len: 0,
            cap: cap.min(4),
        }
    }
    fn consider(&mut self, rank: u16, word: &'static str) {
        if self.cap == 0 {
            return;
        }
        // Insertion point: after every rank <= this one (stable).
        let mut pos = self.len;
        while pos > 0 && self.items[pos - 1].0 > rank {
            pos -= 1;
        }
        if self.len == self.cap {
            if pos == self.len {
                return; // does not make the cut
            }
            // Shift right, dropping the current worst.
            let mut i = self.cap - 1;
            while i > pos {
                self.items[i] = self.items[i - 1];
                i -= 1;
            }
        } else {
            let mut i = self.len;
            while i > pos {
                self.items[i] = self.items[i - 1];
                i -= 1;
            }
            self.len += 1;
        }
        self.items[pos] = (rank, word);
    }
    fn drain_into(self, out: &mut Top4) {
        for item in &self.items[..self.len] {
            out.push(item.1);
        }
    }
}

const KAR: &[char] = &['া', 'ি', 'ী', 'ু', 'ূ', 'ৃ', 'ে', 'ৈ', 'ো', 'ৌ'];

/// Append dictionary words starting with `prefix` to `out` (best
/// frequency rank first, at most 4 total), skipping `bn` itself: the
/// exact transliteration already sits in the center slot, so side
/// suggestions are completions or alternatives, never a repeat.
/// In trimmed mode (prefix = bn minus its final vowel sign) a candidate
/// must continue with a consonant: a different vowel sign on the same
/// consonant would contradict the vowel the user typed (আমি -> আমরা is
/// offered, আমার is not).
fn collect_prefix(prefix: &str, bn: &str, trimmed: bool, out: &mut Top4) {
    let start = BANGLA_WORDS.partition_point(|w| *w < prefix);
    let end = start + BANGLA_WORDS[start..].partition_point(|w| w.starts_with(prefix));
    let prefix_chars = prefix.chars().count();
    // Only the slots still free in `out` can be filled; keep just the
    // best few by rank while scanning the range, never all of it.
    let mut best = Best::new(4 - out.len);
    for i in start..end {
        let w = BANGLA_WORDS[i];
        if w == bn || out.contains(w) {
            continue;
        }
        if trimmed {
            if w.chars().count() <= prefix_chars {
                continue;
            }
            match w[prefix.len()..].chars().next() {
                Some(c) if KAR.contains(&c) || matches!(c, '্' | '়' | 'ং' | 'ঃ' | 'ঁ') =>
                {
                    continue;
                }
                _ => {}
            }
        }
        best.consider(BANGLA_RANK[i], w);
    }
    best.drain_into(out);
}

/// Consonant skeleton of a Bangla word: vowel signs and independent
/// vowels dropped, aspirated/retroflex/sibilant variants folded to one
/// representative, so phonetic misspellings still match (শুন্দর and
/// সুন্দর share the skeleton সন্দর; করচ and করছি share করচ).
fn skeleton_char(c: char) -> Option<char> {
    skeleton_code(c as u32).and_then(char::from_u32)
}

/// skeleton_char on a codepoint, so the candidate scan can work on
/// raw UTF-8 bytes (see skeleton_matches) without decoding chars.
fn skeleton_code(cp: u32) -> Option<u32> {
    Some(match cp {
        // vowel signs, hasanta, nukta, anusvara/visarga/chandrabindu
        0x9be | 0x9bf | 0x9c0 | 0x9c1 | 0x9c2 | 0x9c3 | 0x9c7 | 0x9c8 | 0x9cb | 0x9cc | 0x9cd
        | 0x9bc | 0x982 | 0x983 | 0x981 => return None,
        // independent vowels are kept (folded): dropping them would let
        // এদিকে match দাকা on skeleton দক
        0x985 => 0x986,                 // অ -> আ
        0x988 => 0x987,                 // ঈ -> ই
        0x98a => 0x989,                 // ঊ -> উ
        0x990 => 0x98f,                 // ঐ -> এ
        0x994 => 0x993,                 // ঔ -> ও
        0x996 => 0x995,                 // খ -> ক
        0x998 => 0x997,                 // ঘ -> গ
        0x99b => 0x99a,                 // ছ -> চ
        0x99c | 0x99d => 0x9af,         // জ, ঝ -> য
        0x99f | 0x9a0 | 0x9a5 => 0x9a4, // ট, ঠ, থ -> ত
        0x9a1 | 0x9a2 | 0x9a7 => 0x9a6, // ড, ঢ, ধ -> দ
        0x9ab => 0x9aa,                 // ফ -> প
        0x9ad => 0x9ac,                 // ভ -> ব
        0x9b6 | 0x9b7 => 0x9b8,         // শ, ষ -> স
        0x9a3 | 0x99e => 0x9a8,         // ণ, ঞ -> ন
        cp => cp,
    })
}

/// True if `w`'s skeleton starts with `skel` and is at most one
/// consonant longer, so completions stay close to what was typed.
/// Fast path on raw bytes: every Bengali char is 3-byte UTF-8
/// (E0 A6/A7 xx), so the codepoint is two masks and a shift, no
/// char decoding. The scan stays on char boundaries (it only ever
/// advances 3 bytes past a Bengali char), so a non-Bengali char
/// fails the byte pattern at its first byte and the whole word
/// falls back to the exact char path.
fn skeleton_matches(w: &str, skel: &[char]) -> bool {
    let bytes = w.as_bytes();
    let mut n = 0usize;
    let mut i = 0usize;
    while i < bytes.len() {
        if i + 2 >= bytes.len() || bytes[i] != 0xe0 || !(0xa6..=0xa7).contains(&bytes[i + 1]) {
            return skeleton_matches_chars(w, skel);
        }
        let cp = 0x800 | ((bytes[i + 1] as u32 & 0x3f) << 6) | (bytes[i + 2] as u32 & 0x3f);
        i += 3;
        if let Some(s) = skeleton_code(cp) {
            if n < skel.len() && s != skel[n] as u32 {
                return false;
            }
            n += 1;
            if n > skel.len() + 1 {
                return false;
            }
        }
    }
    n >= skel.len()
}

fn skeleton_matches_chars(w: &str, skel: &[char]) -> bool {
    let mut n = 0usize;
    for c in w.chars().filter_map(skeleton_char) {
        if n < skel.len() && c != skel[n] {
            return false;
        }
        n += 1;
        if n > skel.len() + 1 {
            return false;
        }
    }
    n >= skel.len()
}

fn collect_skeleton(bn: &str, out: &mut Top4) {
    let skel: Vec<char> = bn.chars().filter_map(skeleton_char).collect();
    if skel.len() < 2 {
        return;
    }
    let mut best = Best::new(4 - out.len);
    // Scan only the dictionary ranges that can possibly match. A
    // candidate's first skeleton char must equal skel[0], so its first
    // char either folds to skel[0] or is dropped by skeleton_char
    // (then the next char decides). BANGLA_WORDS is sorted by
    // codepoint, so each run of such first chars is one contiguous
    // range found by binary search: typically ~250-730 of the 4,874
    // entries instead of all of them, with zero extra index memory.
    // Ranges are visited in ascending order, i.e. exactly the old
    // full-scan order restricted to possible matches, so ranking and
    // tie-breaking are unchanged (proven by
    // skeleton_range_scan_matches_full_scan in the tests). Words
    // starting outside the Bengali block cannot match: skeleton_char
    // is the identity there, and skel[0] is a Bengali char whenever
    // bn is (the only caller checks); if it ever were not, fall back
    // to the full scan rather than guess.
    let first = skel[0];
    if ('\u{980}'..='\u{9ff}').contains(&first) {
        // Every codepoint in 0x980..=0xA00 is a valid char.
        let possible = |code: u32| match char::from_u32(code).and_then(skeleton_char) {
            None => true, // dropped first char: next char decides
            Some(s) => s == first,
        };
        let mut code = 0x980u32;
        while code <= 0x9ff {
            if !possible(code) {
                code += 1;
                continue;
            }
            let run_start = char::from_u32(code).unwrap_or('\u{980}');
            while code <= 0x9ff && possible(code) {
                code += 1;
            }
            let run_end = char::from_u32(code).unwrap_or('\u{a00}');
            // Words starting with a char in [run_start, run_end) are
            // exactly those >= run_start and < run_end as strings
            // (the first char decides the comparison).
            let mut lo_buf = [0u8; 4];
            let mut hi_buf = [0u8; 4];
            let lo: &str = run_start.encode_utf8(&mut lo_buf);
            let hi: &str = run_end.encode_utf8(&mut hi_buf);
            let start = BANGLA_WORDS.partition_point(|w| *w < lo);
            let end = BANGLA_WORDS.partition_point(|w| *w < hi);
            collect_skeleton_range(bn, &skel, start..end, out, &mut best);
        }
    } else {
        collect_skeleton_range(bn, &skel, 0..BANGLA_WORDS.len(), out, &mut best);
    }
    best.drain_into(out);
}

/// The candidate check of collect_skeleton over one index range of
/// BANGLA_WORDS, in dictionary order.
fn collect_skeleton_range(
    bn: &str,
    skel: &[char],
    range: std::ops::Range<usize>,
    out: &Top4,
    best: &mut Best,
) {
    for i in range {
        let w = BANGLA_WORDS[i];
        if w == bn || out.contains(w) {
            continue;
        }
        if skeleton_matches(w, skel) {
            best.consider(BANGLA_RANK[i], w);
        }
    }
}

/// Top Bangla side suggestions (up to 4) for roman input being composed
/// in Avro mode. The transliteration itself is excluded (the IME shows
/// it in the center slot). Tiers: exact prefix completions of the
/// transliteration; then prefix with the final vowel sign trimmed
/// (trailing-vowel mismatch, e.g. আমি -> আমরা); then, only if nothing
/// matched, consonant-skeleton match for phonetic misspellings
/// (kemn -> কেমন, shundor -> সুন্দর). Ranked by dictionary frequency.
fn suggest_bangla_refs(roman: &str) -> Top4 {
    let mut out = Top4::new();
    if roman.is_empty() || roman.len() > 24 || !roman.chars().all(|c| c.is_ascii_alphabetic()) {
        return out;
    }
    let raw = transliterate_word(roman);
    let bn = normalize_bn(&raw);
    if bn.is_empty() || !bn.chars().all(|c| ('\u{980}'..='\u{9ff}').contains(&c)) {
        return out;
    }
    collect_prefix(&bn, &bn, false, &mut out);
    if out.len < 4 {
        if let Some(last) = bn.chars().last() {
            if KAR.contains(&last) || matches!(last, 'ং' | 'ঃ' | 'ঁ') {
                let trimmed = &bn[..bn.len() - last.len_utf8()];
                if trimmed.chars().count() >= 2 {
                    collect_prefix(trimmed, &bn, true, &mut out);
                }
            }
        }
    }
    if out.is_empty() && roman.len() >= 3 {
        collect_skeleton(&bn, &mut out);
    }
    out
}

pub fn suggest_bangla(roman: &str) -> Vec<String> {
    suggest_bangla_refs(roman)
        .as_slice()
        .iter()
        .map(|w| w.to_string())
        .collect()
}

// ---------- JNI entry points ----------
// Minimal JNI without external crates: we use the raw JNI function table.
// JNIEnv is a pointer to a struct whose first field points to the vtable.
// Indices (verified against the NDK jni.h JNINativeInterface layout):
// NewString=163, GetStringLength=164, GetStringChars=165,
// ReleaseStringChars=166.
//
// Strings cross as UTF-16 (GetStringChars/NewString), not
// GetStringUTFChars/NewStringUTF: the UTF variants use modified
// UTF-8, which mangles emoji (CESU-8 surrogate pairs) and NUL
// (C0 80) into invalid UTF-8, and a CString return containing a NUL
// used to become a null jstring handed to a non-null Kotlin String.
type JNIEnv = *mut std::ffi::c_void;
type JObject = *mut std::ffi::c_void;
type JString = *mut std::ffi::c_void;

/// Cap on UTF-16 units read from a Java string, applied before any
/// copy: the IME composes at most 64 chars and every core function
/// caps its input at 128 bytes (cap_input) or less, so 256 units
/// always cover everything a core function could use, and a caller
/// bug passing a huge string cannot force a huge allocation. The
/// cap can split a surrogate pair at the boundary; decode_utf16
/// turns the lone half into U+FFFD, in the region cap_input would
/// have truncated anyway.
const MAX_JNI_UNITS: usize = 256;

fn utf16_to_string(units: &[u16]) -> String {
    utf16_to_string_capped(units, MAX_JNI_UNITS)
}

fn utf16_to_string_capped(units: &[u16], cap: usize) -> String {
    let units = &units[..units.len().min(cap)];
    let mut out = String::with_capacity(units.len());
    for r in char::decode_utf16(units.iter().copied()) {
        out.push(r.unwrap_or(char::REPLACEMENT_CHARACTER));
    }
    out
}

fn string_to_utf16(s: &str) -> Vec<u16> {
    s.encode_utf16().collect()
}

/// # Safety
/// `env` must be a valid JNIEnv pointer from the JVM.
unsafe fn vtable(env: JNIEnv) -> *const *const std::ffi::c_void {
    // SAFETY: per the JNI spec, JNIEnv points to a struct whose
    // first field is the function table pointer.
    unsafe { *(env as *const *const *const std::ffi::c_void) }
}

/// Read a Java string as a capped Rust String. None means
/// GetStringChars failed (an exception, e.g. OOM, is pending):
/// the caller must return null at once so the exception propagates
/// to Kotlin's runCatching instead of calling more JNI functions
/// with it pending. A null input (impossible from the non-null
/// Kotlin signatures, cheap to guard) reads as empty.
///
/// # Safety
/// `env` must be a valid JNIEnv pointer and `s` a valid jstring
/// or null.
unsafe fn jstring_to_string(env: JNIEnv, s: JString) -> Option<String> {
    unsafe { jstring_to_string_capped(env, s, MAX_JNI_UNITS) }
}

/// # Safety
/// Same contract as [jstring_to_string]; [cap] bounds the copy.
unsafe fn jstring_to_string_capped(env: JNIEnv, s: JString, cap: usize) -> Option<String> {
    if s.is_null() {
        return Some(String::new());
    }
    // SAFETY: indices and signatures per jni.h (see above); the
    // chars pointer is read for at most MAX_JNI_UNITS units and
    // released on every path. utf16_to_string cannot panic on this
    // bounded input (allocation failure aborts, as everywhere).
    unsafe {
        let get_length: extern "C" fn(JNIEnv, JString) -> i32 =
            std::mem::transmute(*vtable(env).add(164));
        let get_chars: extern "C" fn(JNIEnv, JString, *mut u8) -> *const u16 =
            std::mem::transmute(*vtable(env).add(165));
        let release: extern "C" fn(JNIEnv, JString, *const u16) =
            std::mem::transmute(*vtable(env).add(166));
        let len = get_length(env, s).max(0) as usize;
        let ptr = get_chars(env, s, std::ptr::null_mut());
        if ptr.is_null() {
            return None;
        }
        let units = std::slice::from_raw_parts(ptr, len.min(cap));
        let out = utf16_to_string_capped(units, cap);
        release(env, s, ptr);
        Some(out)
    }
}

/// Build a Java string. Null means NewString failed with an
/// exception pending (propagates to Kotlin), never a silent null
/// for a NUL-containing result: UTF-16 carries NUL and emoji fine.
///
/// # Safety
/// `env` must be a valid JNIEnv pointer.
unsafe fn string_to_jstring(env: JNIEnv, s: &str) -> JString {
    let units = string_to_utf16(s);
    // Outputs are bounded by the input caps, so this never fails in
    // practice; refuse rather than truncate the length if it did.
    let len = match i32::try_from(units.len()) {
        Ok(n) => n,
        Err(_) => return std::ptr::null_mut(),
    };
    // SAFETY: index and signature per jni.h; units.as_ptr() is
    // non-null even when empty, and len is its exact length.
    unsafe {
        let new_string: extern "C" fn(JNIEnv, *const u16, i32) -> JString =
            std::mem::transmute(*vtable(env).add(163));
        new_string(env, units.as_ptr(), len)
    }
}

/// Panic safety net at the JNI boundary: every core function is pure
/// (no global state), so catching a panic and returning a fallback
/// cannot leave anything inconsistent, and the keyboard keeps working
/// instead of the IME process dying. Requires panic = "unwind" in
/// Cargo.toml (measured cost ~3 KB of .so); with panic = "abort" this
/// would be a no-op. Allocation failure and stack overflow still
/// abort, as everywhere in Rust.
fn guarded<T>(fallback: impl FnOnce() -> T, f: impl FnOnce() -> T) -> T {
    // Fallback is a closure so it is only built on panic: the
    // transliterate fallback used to clone the input on every
    // keypress even though it was almost never used.
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(f)).unwrap_or_else(|_| fallback())
}

/// Shared body of the string-in/string-out JNI entries. Every stage
/// (read, compute, write back) is panic-guarded separately, so no
/// panic can unwind across the extern "C" boundary (which would
/// abort the IME process).
///
/// # Safety
/// `env` must be a valid JNIEnv pointer or null, `input` a valid
/// jstring or null.
unsafe fn jni_call(
    env: JNIEnv,
    input: JString,
    compute: impl FnOnce(&str) -> String,
    fallback: impl FnOnce(&str) -> String,
) -> JString {
    if env.is_null() {
        return std::ptr::null_mut();
    }
    // SAFETY: env/input validity is the caller's contract, above.
    let s = match guarded(
        || Some(String::new()),
        || unsafe { jstring_to_string(env, input) },
    ) {
        Some(s) => s,
        None => return std::ptr::null_mut(),
    };
    let out = guarded(|| fallback(&s), || compute(&s));
    guarded(std::ptr::null_mut, || unsafe {
        string_to_jstring(env, &out)
    })
}

/// Like [jni_call] but with a larger input cap, for the personal
/// dictionary blob (bounded by its own entry caps: 4000 lines).
///
/// # Safety
/// Same contract as [jni_call].
unsafe fn jni_call_big(
    env: JNIEnv,
    input: JString,
    compute: impl FnOnce(&str) -> String,
) -> JString {
    if env.is_null() {
        return std::ptr::null_mut();
    }
    let s = match guarded(
        || Some(String::new()),
        || unsafe { jstring_to_string_capped(env, input, 262_144) },
    ) {
        Some(s) => s,
        None => return std::ptr::null_mut(),
    };
    let out = guarded(String::new, || compute(&s));
    guarded(std::ptr::null_mut, || unsafe {
        string_to_jstring(env, &out)
    })
}

/// # Safety
/// Called by the JVM with a valid JNIEnv and jstring (or null).
#[no_mangle]
pub unsafe extern "C" fn Java_com_nakib_halkaboard_RustCore_transliterate(
    env: JNIEnv,
    _class: JObject,
    input: JString,
) -> JString {
    // Fallback mirrors RustCore.transliterateSafe: the input unchanged.
    unsafe { jni_call(env, input, transliterate, |s| s.to_string()) }
}

/// # Safety
/// Called by the JVM with a valid JNIEnv and jstring (or null).
#[no_mangle]
pub unsafe extern "C" fn Java_com_nakib_halkaboard_RustCore_suggest(
    env: JNIEnv,
    _class: JObject,
    prefix: JString,
) -> JString {
    unsafe {
        jni_call(
            env,
            prefix,
            |s| {
                let (words, n) = suggest_refs(s);
                join_lines(&words[..n])
            },
            |_| String::new(),
        )
    }
}

/// # Safety
/// Called by the JVM with a valid JNIEnv and jstring (or null).
#[no_mangle]
pub unsafe extern "C" fn Java_com_nakib_halkaboard_RustCore_suggestBangla(
    env: JNIEnv,
    _class: JObject,
    roman: JString,
) -> JString {
    unsafe {
        jni_call(
            env,
            roman,
            |s| join_lines(suggest_bangla_refs(s).as_slice()),
            |_| String::new(),
        )
    }
}

// ---- personal dictionary / next-word (see personal.rs) ----
// Inputs pack two fields with a tab ("prev\tword") so every entry
// reuses the single-string jni_call path; words never contain tabs.

/// # Safety
/// Called by the JVM with a valid JNIEnv and jstring (or null).
#[no_mangle]
pub unsafe extern "C" fn Java_com_nakib_halkaboard_RustCore_learnWord(
    env: JNIEnv,
    _class: JObject,
    input: JString,
) -> JString {
    unsafe {
        jni_call(
            env,
            input,
            |s| {
                let (prev, word) = s.split_once('\t').unwrap_or(("", s));
                personal::learn(prev, word);
                String::new()
            },
            |_| String::new(),
        )
    }
}

/// # Safety
/// Called by the JVM with a valid JNIEnv and jstring (or null).
#[no_mangle]
pub unsafe extern "C" fn Java_com_nakib_halkaboard_RustCore_personalSuggest(
    env: JNIEnv,
    _class: JObject,
    prefix: JString,
) -> JString {
    unsafe {
        jni_call(
            env,
            prefix,
            |s| personal::suggest_prefix(s, 3).join("\n"),
            |_| String::new(),
        )
    }
}

/// # Safety
/// Called by the JVM with a valid JNIEnv and jstring (or null).
#[no_mangle]
pub unsafe extern "C" fn Java_com_nakib_halkaboard_RustCore_nextWords(
    env: JNIEnv,
    _class: JObject,
    prev: JString,
) -> JString {
    unsafe {
        jni_call(
            env,
            prev,
            |s| personal::next_words(s, 3).join("\n"),
            |_| String::new(),
        )
    }
}

/// # Safety
/// Called by the JVM with a valid JNIEnv and jstring (or null).
#[no_mangle]
pub unsafe extern "C" fn Java_com_nakib_halkaboard_RustCore_dictLoad(
    env: JNIEnv,
    _class: JObject,
    data: JString,
) -> JString {
    unsafe {
        jni_call_big(env, data, |s| {
            personal::load(s);
            String::new()
        })
    }
}

/// # Safety
/// Called by the JVM with a valid JNIEnv and jstring (or null).
#[no_mangle]
pub unsafe extern "C" fn Java_com_nakib_halkaboard_RustCore_dictSerialize(
    env: JNIEnv,
    _class: JObject,
    _input: JString,
) -> JString {
    unsafe { jni_call(env, _input, |_| personal::serialize(), |_| String::new()) }
}

/// # Safety
/// Called by the JVM with a valid JNIEnv and jstring (or null).
#[no_mangle]
pub unsafe extern "C" fn Java_com_nakib_halkaboard_RustCore_dictClear(
    env: JNIEnv,
    _class: JObject,
    _input: JString,
) -> JString {
    unsafe {
        jni_call(
            env,
            _input,
            |_| {
                personal::clear();
                String::new()
            },
            |_| String::new(),
        )
    }
}

// ---- undo delete (see undo.rs) ----

/// # Safety
/// Called by the JVM with a valid JNIEnv and jstring (or null).
#[no_mangle]
pub unsafe extern "C" fn Java_com_nakib_halkaboard_RustCore_undoPush(
    env: JNIEnv,
    _class: JObject,
    deleted: JString,
) -> JString {
    unsafe {
        jni_call(
            env,
            deleted,
            |s| {
                // "nowMs\tdeleted" — deleted text may contain tabs.
                let (now, deleted) = s.split_once('\t').unwrap_or(("0", s));
                undo::push(deleted, clip::parse_i64(now).max(0) as u64);
                if undo::has() { "1".into() } else { String::new() }
            },
            |_| String::new(),
        )
    }
}

/// # Safety
/// Called by the JVM with a valid JNIEnv and jstring (or null).
#[no_mangle]
pub unsafe extern "C" fn Java_com_nakib_halkaboard_RustCore_undoTake(
    env: JNIEnv,
    _class: JObject,
    _input: JString,
) -> JString {
    unsafe { jni_call(env, _input, |_| undo::take(), |_| String::new()) }
}

/// # Safety
/// Called by the JVM with a valid JNIEnv and jstring (or null).
#[no_mangle]
pub unsafe extern "C" fn Java_com_nakib_halkaboard_RustCore_undoClear(
    env: JNIEnv,
    _class: JObject,
    _input: JString,
) -> JString {
    unsafe {
        jni_call(
            env,
            _input,
            |_| {
                undo::clear();
                String::new()
            },
            |_| String::new(),
        )
    }
}

// ---- clipboard decisions (see clip.rs) ----
// Input packs "ttlHours\tnowMs\tmeta" (meta = "pin,ts;pin,ts").

/// # Safety
/// Called by the JVM with a valid JNIEnv and jstring (or null).
#[no_mangle]
pub unsafe extern "C" fn Java_com_nakib_halkaboard_RustCore_clipKeep(
    env: JNIEnv,
    _class: JObject,
    input: JString,
) -> JString {
    unsafe {
        jni_call(
            env,
            input,
            |s| {
                let mut it = s.splitn(3, '\t');
                let ttl: i64 = it.next().map(clip::parse_i64).unwrap_or(0);
                let now: i64 = it.next().map(clip::parse_i64).unwrap_or(0);
                let meta = it.next().unwrap_or("");
                clip::keep_indices_packed(meta, now, ttl)
            },
            |_| String::new(),
        )
    }
}

/// # Safety
/// Called by the JVM with a valid JNIEnv and jstring (or null).
#[no_mangle]
pub unsafe extern "C" fn Java_com_nakib_halkaboard_RustCore_clipCanPin(
    env: JNIEnv,
    _class: JObject,
    input: JString,
) -> JString {
    unsafe {
        jni_call(
            env,
            input,
            |s| {
                let n: usize = clip::parse_i64(s).max(0) as usize;
                if clip::can_pin(n) { "1".into() } else { String::new() }
            },
            |_| String::new(),
        )
    }
}

// ---- emoji search (see emoji.rs) ----

/// # Safety
/// Called by the JVM with a valid JNIEnv and jstring (or null).
#[no_mangle]
pub unsafe extern "C" fn Java_com_nakib_halkaboard_RustCore_emojiSearch(
    env: JNIEnv,
    _class: JObject,
    query: JString,
) -> JString {
    unsafe {
        jni_call(
            env,
            query,
            |s| {
                let mut out = String::new();
                for i in emoji::search(s) {
                    if !out.is_empty() {
                        out.push(',');
                    }
                    clip::push_usize(&mut out, i);
                }
                out
            },
            |_| String::new(),
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn examples() {
        assert_eq!(transliterate("ami"), "আমি");
        assert_eq!(transliterate("kemon acho"), "কেমন আছো");
        assert_eq!(transliterate("bangla"), "বাংলা");
        assert_eq!(transliterate("dhaka"), "ঢাকা");
        assert_eq!(transliterate("bhalo"), "ভালো");
    }
    #[test]
    fn avro_capitals() {
        // capitals carry meaning: Shift+T must give ট, not ত
        assert_eq!(transliterate("T"), "ট");
        assert_eq!(transliterate("Th"), "ঠ");
        assert_eq!(transliterate("D"), "ড");
        assert_eq!(transliterate("Dh"), "ঢ");
        assert_eq!(transliterate("N"), "ণ");
        assert_eq!(transliterate("S"), "শ");
        assert_eq!(transliterate("Sh"), "ষ");
        assert_eq!(transliterate("R"), "\u{9dc}"); // ড়
        assert_eq!(transliterate("Rh"), "\u{9dd}"); // ঢ়
        assert_eq!(transliterate("tumi"), "তুমি");
        assert_eq!(transliterate("Tumi"), "টুমি");
        assert_eq!(transliterate("bhalO"), "ভালো");
        assert_eq!(transliterate("kI"), "কী");
        assert_eq!(transliterate("Igol"), "ঈগল");
        assert_eq!(transliterate("K"), "ক"); // non-special capital falls back
    }
    #[test]
    fn avro_conjuncts_and_phola() {
        assert_eq!(transliterate("bondhu"), "বন্ধু");
        assert_eq!(transliterate("rokto"), "রক্ত");
        assert_eq!(transliterate("bishwo"), "বিশ্ব");
        assert_eq!(transliterate("byabohar"), "ব্যাবহার");
        assert_eq!(transliterate("bybohar"), "ব্যবহার");
        assert_eq!(transliterate("dhorrmo"), "ধর্ম");
        assert_eq!(transliterate("kkhoma"), "ক্ষমা");
        assert_eq!(transliterate("kShoma"), "ক্ষমা");
        assert_eq!(transliterate("prothom"), "প্রথম");
        assert_eq!(transliterate("samia"), "সামিয়া");
        assert_eq!(transliterate("yahoo"), "ইয়াহু");
    }
    #[test]
    fn avro_vowels_and_symbols() {
        assert_eq!(transliterate("onek"), "অনেক");
        assert_eq!(transliterate("ca^d"), "চাঁদ");
        assert_eq!(transliterate("hoThat``"), "হঠাৎ");
        assert_eq!(transliterate("boi"), "বই");
        assert_eq!(transliterate("OU"), "ঔ");
        assert_eq!(transliterate("ou"), "অউ"); // reference: diphthong needs capitals OU
        assert_eq!(transliterate("OI"), "ঐ");
        assert_eq!(transliterate("rri"), "ঋ");
        assert_eq!(transliterate("krri"), "কৃ");
        assert_eq!(transliterate("du:kho"), "দুঃখ");
        assert_eq!(transliterate("123"), "১২৩");
        assert_eq!(transliterate("taka."), "তাকা।");
    }
    #[test]
    fn suggestions() {
        let s = suggest("th");
        assert!(!s.is_empty());
        assert!(s.iter().all(|w| w.starts_with("th")));
    }
    #[test]
    fn bangla_dict_invariants() {
        // binary search in collect_prefix relies on strict sort order
        assert!(BANGLA_WORDS.windows(2).all(|w| w[0] < w[1]));
        assert_eq!(BANGLA_WORDS.len(), BANGLA_RANK.len());
        assert!((2000..=5000).contains(&BANGLA_WORDS.len()));
        let mut ranks = BANGLA_RANK.to_vec();
        ranks.sort_unstable();
        assert!(ranks.iter().enumerate().all(|(i, r)| *r as usize == i));
        for w in BANGLA_WORDS {
            assert!(!w.is_empty());
            assert!(
                w.chars().all(|c| ('\u{980}'..='\u{9ff}').contains(&c)),
                "{w}"
            );
        }
        for must in ["আছো", "ঢাকা", "ভালো", "টাকা", "কম্পিউটার", "ভাই", "কেমন", "আমি"]
        {
            assert!(BANGLA_WORDS.binary_search(&must).is_ok(), "{must}");
        }
    }
    #[test]
    fn best_selection_matches_collect_and_sort() {
        // Bounded top-N must equal collect + stable sort + take,
        // including tie order and candidates that miss the cut.
        let mut best = Best::new(2);
        for (rank, w) in [(5, "a"), (3, "b"), (5, "c"), (1, "d"), (3, "e")] {
            best.consider(rank, w);
        }
        let mut out = Top4::new();
        best.drain_into(&mut out);
        assert_eq!(out.as_slice(), ["d", "b"]);

        let mut best = Best::new(4);
        for (rank, w) in [(2, "a"), (2, "b"), (1, "c"), (2, "d"), (1, "e"), (3, "f")] {
            best.consider(rank, w);
        }
        let mut out = Top4::new();
        best.drain_into(&mut out);
        assert_eq!(out.as_slice(), ["c", "e", "a", "b"]);

        let mut best = Best::new(0);
        best.consider(0, "x");
        let mut out = Top4::new();
        best.drain_into(&mut out);
        assert!(out.is_empty());
    }
    #[test]
    fn bangla_suggestion_order_unchanged() {
        // Exact lists (content and order) from before the bounded
        // top-4 selection replaced collect + sort.
        assert_eq!(suggest_bangla("bha"), ["ভাই", "ভালো", "ভালোবাসা", "ভাবি"]);
        assert_eq!(suggest_bangla("ami"), ["আমরা", "আমটা", "আমগুলো"]);
        assert_eq!(suggest_bangla("a"), ["আমি", "আপনি", "আমরা", "আপনারা"]);
        assert_eq!(suggest_bangla("korc"), ["করছি", "করছো", "করছেন", "করছে"]);
        assert_eq!(suggest_bangla("kemn"), ["কেমন", "কেমনে", "কমেন্ট", "কামান"]);
    }
    #[test]
    fn guarded_falls_back_on_panic() {
        assert_eq!(guarded(|| 7, || 3), 3);
        assert_eq!(guarded(|| 7, || panic!("boom")), 7);
        assert_eq!(guarded(|| "ami".to_string(), || panic!("boom")), "ami");
    }
    #[test]
    fn avro_long_input_heap_path() {
        // Over the 32-char stack buffer: same result as short inputs.
        assert_eq!(avro_parse(&"bha".repeat(11)), "ভা".repeat(11));
        assert_eq!(transliterate("kemon acho bhalo"), "কেমন আছো ভালো");
    }
    #[test]
    fn bangla_suggestions() {
        for roman in [
            "bha", "kemo", "ami", "kemn", "korc", "shundor", "daka", "bhal", "taka", "bhalo",
            "ekho", "bondh", "a", "ha",
        ] {
            println!(
                "{roman} -> {} | {:?}",
                transliterate(roman),
                suggest_bangla(roman)
            );
        }
        let bha = suggest_bangla("bha");
        assert!(bha.iter().any(|w| w == "ভালো"), "{bha:?}");
        assert!(bha.iter().any(|w| w == "ভাই"), "{bha:?}");
        assert!(suggest_bangla("kemo").iter().any(|w| w == "কেমন"));
        assert!(suggest_bangla("bhal").iter().any(|w| w == "ভালো"));
        // exact transliteration is the center slot, never a side repeat
        let ami = suggest_bangla("ami");
        assert!(!ami.iter().any(|w| w == "আমি"), "{ami:?}");
        assert!(ami.iter().any(|w| w == "আমরা"), "{ami:?}");
        assert!(!suggest_bangla("taka").iter().any(|w| w == "টাকা"));
        assert!(!suggest_bangla("bhalo").iter().any(|w| w == "ভালো"));
        // phonetic misspellings via consonant skeleton
        assert!(suggest_bangla("kemn").iter().any(|w| w == "কেমন"));
        assert!(suggest_bangla("korc")
            .iter()
            .any(|w| w == "করছি" || w == "করছে"));
        assert!(suggest_bangla("shundor").iter().any(|w| w == "সুন্দর"));
        assert!(suggest_bangla("daka").iter().any(|w| w == "ঢাকা"));
        // empty / short / non-letter input is safe
        assert!(suggest_bangla("").is_empty());
        assert!(suggest_bangla("taka.").is_empty());
        assert!(suggest_bangla("123").is_empty());
        assert!(suggest_bangla("ha").iter().any(|w| w == "হ্যালো"));
        let a = suggest_bangla("a");
        assert!(a.iter().all(|w| w.starts_with('আ')), "{a:?}");
    }
    #[test]
    fn skeleton_range_scan_matches_full_scan() {
        // The pre-optimization collect_skeleton: scan every entry,
        // char by char. The range-narrowed byte scan must return
        // exactly the same words in exactly the same order.
        fn reference(bn: &str) -> Vec<&'static str> {
            let skel: Vec<char> = bn.chars().filter_map(skeleton_char).collect();
            let mut out = Top4::new();
            if skel.len() < 2 {
                return out.as_slice().to_vec();
            }
            let mut best = Best::new(4);
            for (i, w) in BANGLA_WORDS.iter().enumerate() {
                if *w == bn {
                    continue;
                }
                let mut n = 0usize;
                let mut ok = true;
                for c in w.chars().filter_map(skeleton_char) {
                    if n < skel.len() && c != skel[n] {
                        ok = false;
                        break;
                    }
                    n += 1;
                    if n > skel.len() + 1 {
                        ok = false;
                        break;
                    }
                }
                if ok && n >= skel.len() {
                    best.consider(BANGLA_RANK[i], w);
                }
            }
            best.drain_into(&mut out);
            out.as_slice().to_vec()
        }
        fn check(bn: &str) {
            let mut out = Top4::new();
            collect_skeleton(bn, &mut out);
            assert_eq!(out.as_slice(), reference(bn).as_slice(), "bn: {bn}");
        }
        // Every 7th dictionary word as bn, plus the same word with
        // its vowel signs stripped (a typical misspelling skeleton).
        for w in BANGLA_WORDS.iter().step_by(7) {
            check(w);
            let stripped: String = w.chars().filter(|c| !KAR.contains(c)).collect();
            check(&stripped);
        }
        // Misspellings, folded first chars, dropped-char starts,
        // non-Bengali and degenerate inputs.
        for bn in [
            "কেম্ন",
            "শুন্দর",
            "দাকা",
            "করচ",
            "বালো",
            "ঢাকা",
            "খবর",
            "ছেলে",
            "জামা",
            "ঝামেলা",
            "টাকা",
            "ঠিক",
            "থাকা",
            "ডাকা",
            "ধাকা",
            "ফোন",
            "ভালো",
            "শহর",
            "ষোলো",
            "ণদী",
            "ঞান",
            "অনেক",
            "ঈগল",
            "ঊষা",
            "ঐতিহ্য",
            "ঔষধ",
            "াকা",
            "ংকা",
            "্কা",
            "ক",
            "",
            "ািী",
            "abc",
            "aকা",
            "কa",
            "ককককককককককক",
            "কেমন আছো",
            "😀কা",
        ] {
            check(bn);
        }
        // Deterministic pseudo-random Bengali strings (LCG, no
        // external crates): covers first-char folds and skeletons
        // no curated list would think of.
        let alphabet: Vec<char> = ('\u{980}'..='\u{9ff}').collect();
        let mut state = 0x1234_5678u32;
        let mut next = move || {
            state = state.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
            (state >> 16) as usize
        };
        for _ in 0..300 {
            let len = 2 + next() % 6;
            let bn: String = (0..len)
                .map(|_| alphabet[next() % alphabet.len()])
                .collect();
            check(&bn);
        }
    }
    #[test]
    fn bangla_suggestion_outputs_unchanged_broad() {
        // Exact lists captured from the full-scan implementation
        // before the skeleton range narrowing (skeleton hits,
        // prefix hits and misses mixed). Any ranking, ordering or
        // quality change fails here.
        let cases: &[(&str, &[&str])] = &[
            (
                "kemn",
                &["কেমন", "কেমনে", "কমেন\u{9cd}ট", "ক\u{9be}ম\u{9be}ন"],
            ),
            (
                "shundor",
                &[
                    "স\u{9c1}ন\u{9cd}দর",
                    "সৌন\u{9cd}দর\u{9cd}য",
                    "সৌন\u{9cd}দর\u{9cd}যে",
                    "স\u{9c1}ন\u{9cd}দরট\u{9be}",
                ],
            ),
            (
                "daka",
                &[
                    "ঢ\u{9be}ক\u{9be}",
                    "ড\u{9be}কে",
                    "ড\u{9be}ক\u{9be}",
                    "ড\u{9be}কি",
                ],
            ),
            ("korc", &["করছি", "করছো", "করছেন", "করছে"]),
            (
                "bha",
                &[
                    "ভ\u{9be}ই",
                    "ভ\u{9be}লো",
                    "ভ\u{9be}লোব\u{9be}স\u{9be}",
                    "ভ\u{9be}বি",
                ],
            ),
            ("ami", &["আমর\u{9be}", "আমট\u{9be}", "আমগ\u{9c1}লো"]),
            ("a", &["আমি", "আপনি", "আমর\u{9be}", "আপন\u{9be}র\u{9be}"]),
            ("kemo", &["কেমন", "কেমনে"]),
            (
                "taka",
                &[
                    "ট\u{9be}ক\u{9be}পয\u{9bc}স\u{9be}",
                    "ট\u{9be}ক\u{9be}ট\u{9be}",
                    "ট\u{9be}ক\u{9be}গ\u{9c1}লো",
                    "ট\u{9be}ক\u{9be}র",
                ],
            ),
            ("ha", &["হ\u{9cd}য\u{9be}লো"]),
            ("ekho", &["এখন", "এখ\u{9be}নে", "এখনই"]),
            (
                "sundor",
                &["স\u{9c1}ন\u{9cd}দরভ\u{9be}বে", "স\u{9c1}ন\u{9cd}দরট\u{9be}"],
            ),
            (
                "kmon",
                &["কেমন", "কেমনে", "কমেন\u{9cd}ট", "ক\u{9be}ম\u{9be}ন"],
            ),
            (
                "balo",
                &[
                    "ব\u{9be}লিশ",
                    "ব\u{9be}লিশট\u{9be}",
                    "ব\u{9be}লিশগ\u{9c1}লো",
                    "ব\u{9be}লিশের",
                ],
            ),
            (
                "dhka",
                &[
                    "ঢ\u{9be}ক\u{9be}",
                    "ড\u{9be}কে",
                    "ড\u{9be}ক\u{9be}",
                    "ড\u{9be}কি",
                ],
            ),
            (
                "manus",
                &[
                    "ম\u{9be}ন\u{9c1}ষ",
                    "ম\u{9be}নিস",
                    "ম\u{9be}ন\u{9c1}ষর\u{9be}",
                    "ম\u{9be}ন\u{9c1}ষকে",
                ],
            ),
            (
                "khabr",
                &["খবর", "খ\u{9be}ব\u{9be}র", "কিবোর\u{9cd}ড", "কবির\u{9be}"],
            ),
            ("pni", &["পনেরো", "ফোন", "প\u{9be}নি", "প\u{9be}ন"]),
            (
                "bhatt",
                &[
                    "ব\u{9c3}ত\u{9cd}তি",
                    "ব\u{9be}তিট\u{9be}",
                    "ব\u{9be}টিট\u{9be}",
                    "ব\u{9c3}ত\u{9cd}তির",
                ],
            ),
            ("ratt", &["রীতিতে", "র\u{9be}তট\u{9be}"]),
            ("AMI", &["আমর\u{9be}", "আমট\u{9be}", "আমগ\u{9c1}লো"]),
            (
                "kEmOn",
                &["কেমন", "কেমনে", "কমেন\u{9cd}ট", "ক\u{9be}ম\u{9be}ন"],
            ),
            (
                "bhai",
                &[
                    "ভ\u{9be}ইয\u{9bc}\u{9be}",
                    "ভ\u{9be}ইবোন",
                    "ভ\u{9be}ইর\u{9be}",
                    "ভ\u{9be}ইদের",
                ],
            ),
            (
                "bonn",
                &[
                    "ব\u{9be}ন\u{9be}নো",
                    "ভিন\u{9cd}ন",
                    "বন\u{9be}নী",
                    "ব\u{9be}ন\u{9be}ন",
                ],
            ),
            ("desh", &["দেশি", "দেশবিদেশ", "দেশে", "দেশের"]),
            (
                "bari",
                &[
                    "ব\u{9be}ড\u{9bc}িওয\u{9bc}\u{9be}ল\u{9be}",
                    "ব\u{9be}ড\u{9bc}িঘর",
                    "ব\u{9be}ড\u{9bc}িস",
                    "ব\u{9be}ড\u{9bc}িয\u{9bc}েছি",
                ],
            ),
            (
                "majhe",
                &[
                    "ম\u{9be}ঝেমধ\u{9cd}যে",
                    "ম\u{9be}ঝেম\u{9be}ঝে",
                    "ম\u{9be}ঝখ\u{9be}নে",
                ],
            ),
            ("zqxjk", &[]),
            ("dinn", &[]),
            ("halishahar", &[]),
            ("xyz", &[]),
            ("kkk", &[]),
        ];
        for (roman, expected) in cases {
            assert_eq!(suggest_bangla(roman), *expected, "roman: {roman}");
        }
    }
    #[test]
    fn suggestions_never_duplicate_and_are_deterministic() {
        // All 1- and 2-letter roman inputs through both suggesters.
        let mut inputs: Vec<String> = Vec::new();
        for a in b'a'..=b'z' {
            inputs.push((a as char).to_string());
            for b in b'a'..=b'z' {
                inputs.push(format!("{}{}", a as char, b as char));
            }
        }
        for roman in &inputs {
            let s = suggest_bangla(roman);
            assert!(s.len() <= 4, "{roman}: {s:?}");
            let mut dedup = s.clone();
            dedup.sort();
            dedup.dedup();
            assert_eq!(dedup.len(), s.len(), "duplicate for {roman}: {s:?}");
            assert_eq!(s, suggest_bangla(roman), "nondeterministic for {roman}");
            // The transliteration itself is the center slot, never a
            // side suggestion.
            let center = normalize_bn(&transliterate_word(roman)).into_owned();
            assert!(!s.contains(&center), "{roman}: {s:?} repeats {center}");
            let e = suggest(roman);
            assert!(e.len() <= 3, "{roman}: {e:?}");
            let mut dedup = e.clone();
            dedup.sort();
            dedup.dedup();
            assert_eq!(dedup.len(), e.len(), "duplicate EN for {roman}: {e:?}");
            assert!(e.iter().all(|w| w.starts_with(roman.as_str())));
        }
    }
    #[test]
    fn english_dict_invariants() {
        // suggest() returns the first matches in file order and must
        // never repeat a word: entries are unique, non-empty,
        // lowercase ASCII (prefix compare is against lowercased input).
        let words: Vec<&str> = WORDS.lines().collect();
        assert!(!words.is_empty());
        let mut sorted = words.clone();
        sorted.sort_unstable();
        sorted.dedup();
        assert_eq!(sorted.len(), words.len(), "duplicate English words");
        assert!(words
            .iter()
            .all(|w| !w.is_empty() && w.chars().all(|c| c.is_ascii_lowercase() || c == '\'')));
    }
    #[test]
    fn edge_inputs_are_bounded_and_safe() {
        // Empty and separator-only input.
        assert_eq!(transliterate(""), "");
        assert_eq!(transliterate(" "), " ");
        assert!(suggest("").is_empty());
        assert!(suggest_bangla("").is_empty());
        // Very long input is capped, not processed whole.
        let long = "ami ".repeat(500);
        assert_eq!(transliterate(&long), transliterate(&long[..128]));
        assert!(transliterate(&long).len() <= 128 * 3);
        assert!(suggest(&"a".repeat(500)).is_empty());
        assert!(suggest_bangla(&"a".repeat(25)).is_empty());
        assert!(suggest_bangla(&"kemn".repeat(100)).is_empty());
        // Cap falls on a char boundary with multibyte input:
        // 128 bytes of 3-byte chars backs up to 126 bytes = 42 chars.
        assert_eq!(transliterate(&"ক".repeat(100)), "ক".repeat(42));
        assert_eq!(cap_input(&"ক".repeat(100)).len(), 126);
        assert_eq!(cap_input("ami"), "ami");
        // Already-Bangla, emoji, NUL and combining marks pass
        // through untouched as separators.
        assert_eq!(transliterate("কেমন"), "কেমন");
        assert_eq!(transliterate("ami 😀 bhalo"), "আমি 😀 ভালো");
        assert_eq!(transliterate("a\u{0}b"), "আ\u{0}ব");
        assert_eq!(transliterate("e\u{301}"), "এ\u{301}");
        // Unicode / non-letter suggestion input.
        assert!(suggest_bangla("কেমন").is_empty());
        assert!(suggest_bangla("kémon").is_empty());
        assert!(suggest_bangla("kemn😀").is_empty());
        assert_eq!(suggest("TH"), suggest("th"));
        assert!(suggest("İ").is_empty());
        assert!(suggest("é").is_empty());
        assert!(suggest("th😀").is_empty());
    }
    #[test]
    fn utf16_conversion_round_trips_and_caps() {
        // Emoji (surrogate pair), NUL and Bangla survive the JNI
        // conversion; modified UTF-8 used to mangle all three.
        for s in ["", "ami", "কেমন আছো", "a\u{0}b", "😀🇧🇩", "য়ড়ঢ়"]
        {
            assert_eq!(utf16_to_string(&string_to_utf16(s)), s, "{s:?}");
        }
        // Unpaired surrogates become U+FFFD, never a panic or UB.
        assert_eq!(utf16_to_string(&[0xd83d, b'a' as u16]), "\u{fffd}a");
        assert_eq!(utf16_to_string(&[0xde00]), "\u{fffd}");
        // Oversized input is capped before copying, even mid-pair.
        let big = vec![b'a' as u16; MAX_JNI_UNITS + 100];
        assert_eq!(utf16_to_string(&big).len(), MAX_JNI_UNITS);
        let mut split = vec![b'a' as u16; MAX_JNI_UNITS - 1];
        split.extend_from_slice(&[0xd83d, 0xde00]);
        let capped = utf16_to_string(&split);
        assert_eq!(capped.chars().count(), MAX_JNI_UNITS);
        assert!(capped.ends_with('\u{fffd}'));
    }
}

// ---------- themes & settings model (pure Rust, shared by IME + app) ----------

/// One keyboard theme: [bg, key, key_press, special, accent, popup, text, muted]
/// as 0xAARRGGBB values. Definitions live in Rust so the IME and the
/// settings UI can never disagree.
pub struct Theme {
    pub name: &'static str,
    pub colors: [u32; 8],
}

pub const THEMES: &[Theme] = &[
    Theme {
        name: "Midnight",
        colors: [
            0xFF101114, 0xFF2B2D33, 0xFF454A55, 0xFF1D1F24, 0xFFF5A623, 0xFF3A3E47, 0xFFF2F4F7,
            0xFF9AA3B2,
        ],
    },
    Theme {
        name: "AMOLED",
        colors: [
            0xFF000000, 0xFF16181C, 0xFF2A2E36, 0xFF0A0B0D, 0xFFF5A623, 0xFF22262E, 0xFFF2F4F7,
            0xFF8A93A3,
        ],
    },
    Theme {
        name: "Indigo Night",
        colors: [
            0xFF14102E, 0xFF2A2456, 0xFF423A7D, 0xFF1D1842, 0xFF8B7CFF, 0xFF352E66, 0xFFF0EEFF,
            0xFFA79FD6,
        ],
    },
    Theme {
        name: "Teal Ocean",
        colors: [
            0xFF07272B, 0xFF11444A, 0xFF1C646E, 0xFF0B343A, 0xFF2DD4BF, 0xFF17555E, 0xFFE6FFFA,
            0xFF8FC7C0,
        ],
    },
    Theme {
        name: "Sunset",
        colors: [
            0xFF241114, 0xFF42232A, 0xFF63353F, 0xFF331A20, 0xFFFF8A5C, 0xFF52303A, 0xFFFFF1E8,
            0xFFD6A79A,
        ],
    },
    Theme {
        name: "Light Clean",
        colors: [
            0xFFECEEF1, 0xFFFFFFFF, 0xFFD8DCE3, 0xFFDFE3E9, 0xFFF5A623, 0xFFFFFFFF, 0xFF17191D,
            0xFF6B7280,
        ],
    },
    Theme {
        // iOS Liquid Glass style: smoky translucent body, frosted
        // white-alpha keys (the Kotlin side adds the vertical
        // gradient, specular top highlight, hairline border and
        // soft shadow that sell the glass). No backdrop blur is
        // possible for an IME on Android 10/11, so translucency
        // carries the effect.
        name: "Glass",
        colors: [
            0xF020242B, 0x73FFFFFF, 0x99FFFFFF, 0x4DFFFFFF, 0xFFF5A623, 0xF22C3038, 0xFFFFFFFF,
            0xFFDDE3EC,
        ],
    },
];

pub fn theme_colors(index: i32) -> String {
    let t = THEMES.get(index.max(0) as usize).unwrap_or(&THEMES[0]);
    t.colors
        .iter()
        .map(|c| format!("{:08X}", c))
        .collect::<Vec<_>>()
        .join(",")
}

/// Setting kinds for clamp_setting; ranges are the single source of truth.
pub mod setting {
    pub const HEIGHT_PCT: i32 = 0; // 85..120
    pub const TEXT_PCT: i32 = 1; // 80..130
    pub const BG_ALPHA: i32 = 2; // 40..100 (%)
    pub const KEY_ALPHA: i32 = 3; // 40..100 (%)
    pub const CORNER_DP: i32 = 4; // 0..20
    pub const GAP_PCT: i32 = 5; // 0..200
    pub const VIBRATION_MS: i32 = 6; // 0..40
    pub const THEME: i32 = 7; // 0..themes-1
}

pub fn clamp_setting(kind: i32, value: i32) -> i32 {
    let (lo, hi) = match kind {
        setting::HEIGHT_PCT => (85, 120),
        setting::TEXT_PCT => (80, 130),
        setting::BG_ALPHA | setting::KEY_ALPHA => (40, 100),
        setting::CORNER_DP => (0, 20),
        setting::GAP_PCT => (0, 200),
        setting::VIBRATION_MS => (0, 40),
        setting::THEME => (0, THEMES.len() as i32 - 1),
        _ => return value,
    };
    value.clamp(lo, hi)
}

/// Ease-out cubic used by keyboard animations (kept in Rust so the
/// timing curve is defined once; Kotlin evaluates the same formula
/// inline per frame to avoid JNI calls in the draw loop).
pub fn ease_out_cubic(t: f32) -> f32 {
    let t = t.clamp(0.0, 1.0);
    let u = 1.0 - t;
    1.0 - u * u * u
}

/// # Safety
/// Called by the JVM with a valid JNIEnv (or null).
#[no_mangle]
pub unsafe extern "C" fn Java_com_nakib_halkaboard_RustCore_themeColors(
    env: JNIEnv,
    _class: JObject,
    index: i32,
) -> JString {
    if env.is_null() {
        return std::ptr::null_mut();
    }
    let out = guarded(String::new, || theme_colors(index));
    guarded(std::ptr::null_mut, || unsafe {
        string_to_jstring(env, &out)
    })
}

/// # Safety
/// Called by the JVM; the pointers are unused.
#[no_mangle]
pub unsafe extern "C" fn Java_com_nakib_halkaboard_RustCore_clampSetting(
    _env: JNIEnv,
    _class: JObject,
    kind: i32,
    value: i32,
) -> i32 {
    guarded(|| value, || clamp_setting(kind, value))
}

#[cfg(test)]
mod theme_tests {
    use super::*;
    #[test]
    fn themes_and_clamps() {
        assert_eq!(THEMES.len(), 7);
        assert!(theme_colors(0).starts_with("FF101114"));
        assert_eq!(theme_colors(99), theme_colors(0));
        assert_eq!(clamp_setting(setting::HEIGHT_PCT, 200), 120);
        assert_eq!(clamp_setting(setting::HEIGHT_PCT, 10), 85);
        assert_eq!(clamp_setting(setting::BG_ALPHA, 0), 40);
        assert_eq!(clamp_setting(setting::THEME, 99), 6);
        assert!((ease_out_cubic(0.0) - 0.0).abs() < 1e-6);
        assert!((ease_out_cubic(1.0) - 1.0).abs() < 1e-6);
    }
}
