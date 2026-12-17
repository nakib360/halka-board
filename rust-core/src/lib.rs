//! HalkaBoard Rust core: Avro-style Bangla phonetic transliteration
//! and lightweight English word suggestions. No allocations beyond the
//! returned string; designed for 2 GB RAM devices.

use std::ffi::{CStr, CString};
use std::os::raw::c_char;

// ---------- JNI-free C ABI (called from Kotlin via JNI wrapper in jni.rs style) ----------
// We expose plain C functions; the JNI entry points below adapt them.

fn common_word(w: &str) -> Option<&'static str> {
    Some(match w {
        "ami" => "আমি", "amar" => "আমার", "amra" => "আমরা", "apni" => "আপনি",
        "tumi" => "তুমি", "tomar" => "তোমার", "tara" => "তারা", "se" => "সে",
        "kemon" => "কেমন", "acho" => "আছো", "achen" => "আছেন", "achi" => "আছি",
        "ache" => "আছে", "bangla" => "বাংলা", "bangladesh" => "বাংলাদেশ",
        "bhalo" => "ভালো", "valo" => "ভালো", "dhonnobad" => "ধন্যবাদ",
        "ekhon" => "এখন", "tokhon" => "তখন", "kokhon" => "কখন",
        "ki" => "কি", "keno" => "কেন", "kothay" => "কোথায়", "kivabe" => "কীভাবে",
        "na" => "না", "ha" => "হ্যাঁ", "hya" => "হ্যাঁ", "hobe" => "হবে",
        "korbo" => "করব", "korchi" => "করছি", "kore" => "করে", "kora" => "করা",
        "jabo" => "যাব", "jabe" => "যাবে", "asbo" => "আসব", "asho" => "আসো",
        "onek" => "অনেক", "khub" => "খুব", "aj" => "আজ", "kal" => "কাল",
        "bhai" => "ভাই", "bon" => "বোন", "ma" => "মা", "baba" => "বাবা",
        "bondhu" => "বন্ধু", "manush" => "মানুষ", "desh" => "দেশ",
        "basa" => "বাসা", "bari" => "বাড়ি", "school" => "স্কুল",
        "porashona" => "পড়াশোনা", "boi" => "বই", "khabar" => "খাবার",
        "pani" => "পানি", "bhat" => "ভাত",
        "sundor" => "সুন্দর", "boro" => "বড়", "choto" => "ছোট",
        "notun" => "নতুন", "purano" => "পুরানো", "prothom" => "প্রথম",
        "ses" => "শেষ", "shuru" => "শুরু", "majhe" => "মাঝে",
        "upore" => "উপরে", "niche" => "নিচে", "samne" => "সামনে",
        "pichone" => "পিছনে", "bhitore" => "ভিতরে", "baire" => "বাইরে",
        "sokal" => "সকাল", "bikal" => "বিকাল", "rat" => "রাত", "din" => "দিন",
        "soptaho" => "সপ্তাহ", "mas" => "মাস", "bochor" => "বছর",
        "taka" => "টাকা", "kaj" => "কাজ", "somoy" => "সময়",
        "bhalobasa" => "ভালোবাসা", "bhalobashi" => "ভালোবাসি",
        "shubho" => "শুভ", "shuvo" => "শুভ", "jonmodin" => "জন্মদিন",
        "allah" => "আল্লাহ", "inshallah" => "ইনশাআল্লাহ",
        "assalamu" => "আসসালামু", "alaikum" => "আলাইকুম",
        "phone" => "ফোন", "mobile" => "মোবাইল", "computer" => "কম্পিউটার",
        "internet" => "ইন্টারনেট", "facebook" => "ফেসবুক",
        "chattogram" => "চট্টগ্রাম", "dhaka" => "ঢাকা", "halishahar" => "হালিশহর",
        "nakib" => "নাকিব", "muse" => "মিউজ",
        "cholo" => "চলো", "chai" => "চাই",
        "koro" => "করো", "bolo" => "বলো", "meye" => "মেয়ে",
        "chele" => "ছেলে", "samia" => "সামিয়া", "yahoo" => "ইয়াহু",
        _ => return None,
    })
}

mod avro_data;
use avro_data::{MatchType, Scope, CASE_SENSITIVE, CONSONANTS, PATTERNS, VOWELS};

mod bangla_dict;
use bangla_dict::{BANGLA_RANK, BANGLA_WORDS};

fn is_vowel(c: char) -> bool {
    VOWELS.contains(c.to_ascii_lowercase())
}
fn is_consonant(c: char) -> bool {
    CONSONANTS.contains(c.to_ascii_lowercase())
}
fn is_punctuation(c: char) -> bool {
    !(is_vowel(c) || is_consonant(c))
}
fn is_exact(needle: &[char], hay: &[char], start: isize, end: isize, negative: bool) -> bool {
    // Faithful to jsAvroPhonetic, including its strict `end < length` check.
    let ok = start >= 0
        && (end as usize) < hay.len()
        && hay[start as usize..end as usize] == *needle;
    ok ^ negative
}

/// The Avro Phonetic pattern engine, ported faithfully from
/// jsAvroPhonetic (OmicronLab, MPL-1.1): patterns are tried in table
/// order, first match wins, contextual rules (prefix/suffix vowel,
/// consonant, punctuation, exact) decide the replacement.
pub fn avro_parse(input: &str) -> String {
    // fixString: keep case only for case-sensitive letters.
    let fixed: Vec<char> = input
        .chars()
        .map(|c| {
            if CASE_SENSITIVE.contains(c.to_ascii_lowercase()) {
                c
            } else {
                c.to_ascii_lowercase()
            }
        })
        .collect();
    let mut out = String::with_capacity(input.len() * 2);
    let mut cur: isize = 0;
    while (cur as usize) < fixed.len() {
        let start = cur;
        let mut matched = false;
        for pattern in PATTERNS {
            let find: Vec<char> = pattern.find.chars().collect();
            let end = cur + find.len() as isize;
            if end as usize <= fixed.len() && fixed[start as usize..end as usize] == find[..] {
                let prev = start - 1;
                for rule in pattern.rules {
                    let mut replace = true;
                    for m in rule.matches {
                        let chk = if m.mtype == MatchType::Suffix { end } else { prev };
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
                                let needle: Vec<char> = m.value.chars().collect();
                                let (s, e) = if m.mtype == MatchType::Suffix {
                                    (end, end + needle.len() as isize)
                                } else {
                                    (start - needle.len() as isize, start)
                                };
                                // is_exact already applies the negative flag
                                if !is_exact(&needle, &fixed, s, e, m.negative) {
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

/// Transliterate a full string, word by word, preserving separators.
pub fn transliterate(input: &str) -> String {
    let mut out = String::with_capacity(input.len() * 2);
    let mut word = String::new();
    for ch in input.chars() {
        if ch.is_ascii_alphanumeric() || matches!(ch, ',' | '`' | ':' | '^' | '$' | '.') {
            word.push(ch);
        } else {
            if !word.is_empty() {
                out.push_str(&transliterate_word(&word));
                word.clear();
            }
            out.push(ch);
        }
    }
    if !word.is_empty() {
        out.push_str(&transliterate_word(&word));
    }
    out
}

const WORDS: &str = include_str!("words.txt");

/// Top-3 English suggestions for a prefix (case-insensitive).
pub fn suggest(prefix: &str) -> Vec<String> {
    let p = prefix.to_lowercase();
    if p.is_empty() { return Vec::new(); }
    let mut out = Vec::with_capacity(3);
    for w in WORDS.lines() {
        if w.len() >= p.len() && w.starts_with(&p) {
            out.push(w.to_string());
            if out.len() == 3 { break; }
        }
    }
    out
}

// ---------- Bangla suggestions ----------

/// The Avro engine emits precomposed য়/ড়/ঢ়; the dictionary (like the
/// common-word overrides) stores them decomposed. Normalize before
/// matching so prefixes compare equal.
fn normalize_bn(s: &str) -> String {
    if !s.contains(['\u{9df}', '\u{9dc}', '\u{9dd}']) {
        return s.to_string();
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
    out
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
fn collect_prefix(prefix: &str, bn: &str, trimmed: bool, out: &mut Vec<&'static str>) {
    let start = BANGLA_WORDS.partition_point(|w| *w < prefix);
    let end = start + BANGLA_WORDS[start..].partition_point(|w| w.starts_with(prefix));
    let prefix_chars = prefix.chars().count();
    let mut cands: Vec<(u16, &'static str)> = Vec::new();
    for i in start..end {
        let w = BANGLA_WORDS[i];
        if w == bn || out.contains(&w) {
            continue;
        }
        if trimmed {
            if w.chars().count() <= prefix_chars {
                continue;
            }
            match w[prefix.len()..].chars().next() {
                Some(c) if KAR.contains(&c) || matches!(c, '্' | '়' | 'ং' | 'ঃ' | 'ঁ') => {
                    continue;
                }
                _ => {}
            }
        }
        cands.push((BANGLA_RANK[i], w));
    }
    cands.sort_by_key(|c| c.0);
    for (_, w) in cands {
        if out.len() == 4 {
            break;
        }
        out.push(w);
    }
}

/// Consonant skeleton of a Bangla word: vowel signs and independent
/// vowels dropped, aspirated/retroflex/sibilant variants folded to one
/// representative, so phonetic misspellings still match (শুন্দর and
/// সুন্দর share the skeleton সন্দর; করচ and করছি share করচ).
fn skeleton_char(c: char) -> Option<char> {
    Some(match c {
        'া' | 'ি' | 'ী' | 'ু' | 'ূ' | 'ৃ' | 'ে' | 'ৈ' | 'ো' | 'ৌ' | '্' | '়'
        | 'ং' | 'ঃ' | 'ঁ' => return None,
        // independent vowels are kept (folded): dropping them would let
        // এদিকে match দাকা on skeleton দক
        'অ' => 'আ',
        'ঈ' => 'ই',
        'ঊ' => 'উ',
        'ঐ' => 'এ',
        'ঔ' => 'ও',
        'খ' => 'ক',
        'ঘ' => 'গ',
        'ছ' => 'চ',
        'জ' | 'ঝ' => 'য',
        'ট' | 'ঠ' | 'থ' => 'ত',
        'ড' | 'ঢ' | 'ধ' => 'দ',
        'ফ' => 'প',
        'ভ' => 'ব',
        'শ' | 'ষ' => 'স',
        'ণ' | 'ঞ' => 'ন',
        c => c,
    })
}

fn collect_skeleton(bn: &str, out: &mut Vec<&'static str>) {
    let skel: Vec<char> = bn.chars().filter_map(skeleton_char).collect();
    if skel.len() < 2 {
        return;
    }
    let mut cands: Vec<(u16, &'static str)> = Vec::new();
    for (i, w) in BANGLA_WORDS.iter().enumerate() {
        if *w == bn {
            continue;
        }
        // candidate skeleton must start with bn's and be at most one
        // consonant longer, so completions stay close to what was typed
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
            cands.push((BANGLA_RANK[i], w));
        }
    }
    cands.sort_by_key(|c| c.0);
    for (_, w) in cands.into_iter().take(4) {
        out.push(w);
    }
}

/// Top Bangla side suggestions (up to 4) for roman input being composed
/// in Avro mode. The transliteration itself is excluded (the IME shows
/// it in the center slot). Tiers: exact prefix completions of the
/// transliteration; then prefix with the final vowel sign trimmed
/// (trailing-vowel mismatch, e.g. আমি -> আমরা); then, only if nothing
/// matched, consonant-skeleton match for phonetic misspellings
/// (kemn -> কেমন, shundor -> সুন্দর). Ranked by dictionary frequency.
pub fn suggest_bangla(roman: &str) -> Vec<String> {
    if roman.is_empty()
        || roman.len() > 24
        || !roman.chars().all(|c| c.is_ascii_alphabetic())
    {
        return Vec::new();
    }
    let bn = normalize_bn(&transliterate_word(roman));
    if bn.is_empty() || !bn.chars().all(|c| ('\u{980}'..='\u{9ff}').contains(&c)) {
        return Vec::new();
    }
    let mut out: Vec<&'static str> = Vec::with_capacity(4);
    collect_prefix(&bn, &bn, false, &mut out);
    if out.len() < 4 {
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
    out.into_iter().map(|w| w.to_string()).collect()
}

// ---------- C ABI ----------
/// Returns a heap C string; caller must free with hb_free. Null on bad input.
#[no_mangle]
pub extern "C" fn hb_transliterate(input: *const c_char) -> *mut c_char {
    if input.is_null() { return std::ptr::null_mut(); }
    let s = unsafe { CStr::from_ptr(input) }.to_string_lossy();
    match CString::new(transliterate(&s)) {
        Ok(c) => c.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

/// Returns suggestions joined by '\n' as a heap C string; free with hb_free.
#[no_mangle]
pub extern "C" fn hb_suggest(prefix: *const c_char) -> *mut c_char {
    if prefix.is_null() { return std::ptr::null_mut(); }
    let s = unsafe { CStr::from_ptr(prefix) }.to_string_lossy();
    match CString::new(suggest(&s).join("\n")) {
        Ok(c) => c.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

/// Returns Bangla suggestions joined by '\n' as a heap C string; free with hb_free.
#[no_mangle]
pub extern "C" fn hb_suggest_bangla(roman: *const c_char) -> *mut c_char {
    if roman.is_null() { return std::ptr::null_mut(); }
    let s = unsafe { CStr::from_ptr(roman) }.to_string_lossy();
    match CString::new(suggest_bangla(&s).join("\n")) {
        Ok(c) => c.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "C" fn hb_free(ptr: *mut c_char) {
    if !ptr.is_null() { unsafe { drop(CString::from_raw(ptr)); } }
}

// ---------- JNI entry points ----------
// Minimal JNI without external crates: we use the raw JNI function table.
// JNIEnv is a pointer to a struct whose first field points to the vtable.
// Indices (from jni.h): NewStringUTF=167, GetStringUTFChars=169,
// ReleaseStringUTFChars=170.
type JNIEnv = *mut std::ffi::c_void;
type JObject = *mut std::ffi::c_void;
type JString = *mut std::ffi::c_void;

unsafe fn vtable(env: JNIEnv) -> *const *const std::ffi::c_void {
    *(env as *const *const *const std::ffi::c_void)
}

unsafe fn jstring_to_string(env: JNIEnv, s: JString) -> String {
    if s.is_null() { return String::new(); }
    let get: extern "C" fn(JNIEnv, JString, *mut u8) -> *const c_char =
        std::mem::transmute(*vtable(env).add(169));
    let release: extern "C" fn(JNIEnv, JString, *const c_char) =
        std::mem::transmute(*vtable(env).add(170));
    let ptr = get(env, s, std::ptr::null_mut());
    if ptr.is_null() { return String::new(); }
    let out = CStr::from_ptr(ptr).to_string_lossy().into_owned();
    release(env, s, ptr);
    out
}

unsafe fn string_to_jstring(env: JNIEnv, s: &str) -> JString {
    let new_str: extern "C" fn(JNIEnv, *const c_char) -> JString =
        std::mem::transmute(*vtable(env).add(167));
    match CString::new(s) {
        Ok(c) => new_str(env, c.as_ptr()),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "C" fn Java_com_nakib_halkaboard_RustCore_transliterate(
    env: JNIEnv, _class: JObject, input: JString,
) -> JString {
    let s = unsafe { jstring_to_string(env, input) };
    unsafe { string_to_jstring(env, &transliterate(&s)) }
}

#[no_mangle]
pub extern "C" fn Java_com_nakib_halkaboard_RustCore_suggest(
    env: JNIEnv, _class: JObject, prefix: JString,
) -> JString {
    let s = unsafe { jstring_to_string(env, prefix) };
    unsafe { string_to_jstring(env, &suggest(&s).join("\n")) }
}

#[no_mangle]
pub extern "C" fn Java_com_nakib_halkaboard_RustCore_suggestBangla(
    env: JNIEnv, _class: JObject, roman: JString,
) -> JString {
    let s = unsafe { jstring_to_string(env, roman) };
    unsafe { string_to_jstring(env, &suggest_bangla(&s).join("\n")) }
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
            assert!(w.chars().all(|c| ('\u{980}'..='\u{9ff}').contains(&c)), "{w}");
        }
        for must in ["আছো", "ঢাকা", "ভালো", "টাকা", "কম্পিউটার", "ভাই", "কেমন", "আমি"] {
            assert!(BANGLA_WORDS.binary_search(&must).is_ok(), "{must}");
        }
    }
    #[test]
    fn bangla_suggestions() {
        for roman in ["bha", "kemo", "ami", "kemn", "korc", "shundor", "daka",
                      "bhal", "taka", "bhalo", "ekho", "bondh", "a", "ha"] {
            println!("{roman} -> {} | {:?}", transliterate(roman), suggest_bangla(roman));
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
        assert!(suggest_bangla("korc").iter().any(|w| w == "করছি" || w == "করছে"));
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
    Theme { name: "Midnight", colors: [0xFF101114, 0xFF2B2D33, 0xFF454A55, 0xFF1D1F24, 0xFFF5A623, 0xFF3A3E47, 0xFFF2F4F7, 0xFF9AA3B2] },
    Theme { name: "AMOLED", colors: [0xFF000000, 0xFF16181C, 0xFF2A2E36, 0xFF0A0B0D, 0xFFF5A623, 0xFF22262E, 0xFFF2F4F7, 0xFF8A93A3] },
    Theme { name: "Indigo Night", colors: [0xFF14102E, 0xFF2A2456, 0xFF423A7D, 0xFF1D1842, 0xFF8B7CFF, 0xFF352E66, 0xFFF0EEFF, 0xFFA79FD6] },
    Theme { name: "Teal Ocean", colors: [0xFF07272B, 0xFF11444A, 0xFF1C646E, 0xFF0B343A, 0xFF2DD4BF, 0xFF17555E, 0xFFE6FFFA, 0xFF8FC7C0] },
    Theme { name: "Sunset", colors: [0xFF241114, 0xFF42232A, 0xFF63353F, 0xFF331A20, 0xFFFF8A5C, 0xFF52303A, 0xFFFFF1E8, 0xFFD6A79A] },
    Theme { name: "Light Clean", colors: [0xFFECEEF1, 0xFFFFFFFF, 0xFFD8DCE3, 0xFFDFE3E9, 0xFFF5A623, 0xFFFFFFFF, 0xFF17191D, 0xFF6B7280] },
    Theme { name: "Glass", colors: [0xB3141519, 0xB32E3138, 0xCC4A4F59, 0xB3222429, 0xFFF5A623, 0xCC3A3E47, 0xFFF2F4F7, 0xFF9AA3B2] },
];

pub fn theme_colors(index: i32) -> String {
    let t = THEMES.get(index.max(0) as usize).unwrap_or(&THEMES[0]);
    t.colors.iter().map(|c| format!("{:08X}", c)).collect::<Vec<_>>().join(",")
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

#[no_mangle]
pub extern "C" fn Java_com_nakib_halkaboard_RustCore_themeColors(
    env: JNIEnv, _class: JObject, index: i32,
) -> JString {
    unsafe { string_to_jstring(env, &theme_colors(index)) }
}

#[no_mangle]
pub extern "C" fn Java_com_nakib_halkaboard_RustCore_clampSetting(
    _env: JNIEnv, _class: JObject, kind: i32, value: i32,
) -> i32 {
    clamp_setting(kind, value)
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
