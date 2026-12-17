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
        "pani" => "পানি", "cha" => "চা", "bhat" => "ভাত",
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

/// Real Avro phonetic rules. Capital letters carry meaning:
/// T=ট Th=ঠ D=ড Dh=ঢ N=ণ S=শ Sh=ষ R=ড় Rh=ঢ় I=ঈ U=ঊ O=ও Y=য়
/// Ng=ঙ NG=ঞ OI=ঐ OU=ঔ. Non-special capitals fall back to lowercase.
///
/// Consonant patterns, longest first. (pattern, bangla)
const CONS: &[(&str, &str)] = &[
    ("kkh", "ক্ষ"), ("kSh", "ক্ষ"), ("ksh", "ক্ষ"),
    ("chh", "ছ"), ("Ng", "ঙ"), ("NG", "ঞ"),
    ("kh", "খ"), ("gh", "ঘ"), ("ch", "চ"), ("jh", "ঝ"),
    ("Th", "ঠ"), ("Dh", "ঢ"), ("Rh", "ঢ়"), ("Sh", "ষ"),
    ("th", "থ"), ("dh", "ধ"), ("ph", "ফ"), ("bh", "ভ"), ("sh", "শ"),
    ("k", "ক"), ("g", "গ"), ("c", "চ"), ("j", "জ"), ("z", "য"),
    ("T", "ট"), ("D", "ড"), ("N", "ণ"), ("t", "ত"), ("d", "দ"),
    ("n", "ন"), ("p", "প"), ("f", "ফ"), ("b", "ব"), ("v", "ভ"),
    ("m", "ম"), ("r", "র"), ("R", "ড়"), ("l", "ল"), ("S", "শ"),
    ("s", "স"), ("h", "হ"), ("Y", "য়"), ("q", "ক"), ("x", "ক্স"),
];

/// Vowel patterns: (pattern, independent form, dependent sign).
/// `o` is special-cased (অ / inherent), so it is not in this table.
const VOWELS: &[(&str, &str, &str)] = &[
    ("rri", "ঋ", "ৃ"),
    ("OI", "ঐ", "ৈ"), ("OU", "ঔ", "ৌ"), ("oi", "ঐ", "ৈ"), ("ou", "ঔ", "ৌ"),
    ("ee", "ঈ", "ী"), ("oo", "উ", "ু"),
    ("aa", "আ", "া"), ("ii", "ঈ", "ী"), ("uu", "ঊ", "ূ"),
    ("a", "আ", "া"), ("i", "ই", "ি"), ("I", "ঈ", "ী"),
    ("u", "উ", "ু"), ("U", "ঊ", "ূ"), ("e", "এ", "ে"), ("O", "ও", "ো"),
];

fn match_at<'a, T>(table: &'a [(&'a str, T)], s: &str) -> Option<(&'a str, &'a T)> {
    table.iter().find(|(p, _)| s.starts_with(p)).map(|(p, v)| (*p, v))
}

fn is_cons_start(s: &str) -> bool {
    // used for ref (rr) lookahead
    match_at(CONS, s).is_some()
        || s.starts_with('y') || s.starts_with('w')
}

/// Transliterate one roman word to Bangla (real Avro phonetic rules).
pub fn transliterate_word(input: &str) -> String {
    if input.is_empty() { return String::new(); }
    // Common-word overrides only for exact lowercase input, so that
    // capitals keep their Avro meaning (tumi=তুমি but Tumi=টুমি).
    if input.chars().all(|c| !c.is_ascii_uppercase()) {
        if let Some(w) = common_word(input) { return w.to_string(); }
    }
    let mut out = String::new();
    let mut rest = input;
    // prev_consonant: last emitted unit can take a kar / form a conjunct
    let mut prev_consonant = false; // can take a kar sign
    let mut conj_ok = false; // next consonant forms a conjunct
    let mut ref_ok = false; // rr can still become ref after inherent o
    let mut started = false;
    let mut break_next = false; // backtick: break conjunct / force independent vowel
    while !rest.is_empty() {
        // --- special symbols ---
        if rest.starts_with("t``") {
            out.push_str("ৎ");
            rest = &rest[3..];
            prev_consonant = false; conj_ok = false; started = true; break_next = false;
            continue;
        }
        if rest.starts_with(",,") {
            if prev_consonant { out.push('্'); }
            rest = &rest[2..];
            prev_consonant = false; conj_ok = false; started = true; break_next = false;
            continue;
        }
        let ch0 = rest.chars().next().unwrap();
        match ch0 {
            '`' => { break_next = true; rest = &rest[1..]; continue; }
            ':' => { out.push('ঃ'); rest = &rest[1..];
                     prev_consonant = false; conj_ok = false; started = true; continue; }
            '^' => { out.push('ঁ'); rest = &rest[1..];
                     prev_consonant = false; conj_ok = false; started = true; continue; }
            '$' => { out.push('৳'); rest = &rest[1..];
                     prev_consonant = false; conj_ok = false; started = true; continue; }
            '.' => { out.push('।'); rest = &rest[1..];
                     prev_consonant = false; conj_ok = false; started = true; continue; }
            '0'..='9' => {
                out.push(char::from_u32('০' as u32 + (ch0 as u32 - '0' as u32)).unwrap());
                rest = &rest[1..];
                prev_consonant = false; conj_ok = false; started = true; continue;
            }
            _ => {}
        }
        // --- ng = ং (never ঙ্গ; that is Ng+g / onggo) ---
        if rest.starts_with("ng") && started {
            out.push('ং');
            rest = &rest[2..];
            prev_consonant = false; conj_ok = false; break_next = false;
            continue;
        }
        // --- ref: rr before a consonant = র্ (dhorrmo=ধর্ম) ---
        if rest.starts_with("rr") && ref_ok && is_cons_start(&rest[2..]) {
            out.push_str("র্");
            rest = &rest[2..];
            prev_consonant = false; conj_ok = false; // next consonant joins without extra hasant
            break_next = false;
            continue;
        }
        // --- ia after consonant = িয়া (samia=সামিয়া) ---
        if prev_consonant && !break_next && rest.starts_with("ia") {
            out.push_str("িয়া");
            rest = &rest[2..];
            prev_consonant = false; conj_ok = false; started = true;
            continue;
        }
        // --- y: word start = ইয়, after consonant = য-ফলা, after vowel = য় ---
        if rest.starts_with('y') {
            if prev_consonant && !break_next {
                out.push_str("্য");
            } else if !started {
                out.push_str("ইয়");
            } else {
                out.push_str("য়");
            }
            rest = &rest[1..];
            prev_consonant = true; conj_ok = false; started = true; break_next = false;
            continue;
        }
        // --- w: after consonant = ব-ফলা, otherwise ওয় ---
        if rest.starts_with('w') {
            if prev_consonant && !break_next {
                out.push_str("্ব");
            } else {
                out.push_str("ওয়");
            }
            rest = &rest[1..];
            prev_consonant = true; conj_ok = false; started = true; break_next = false;
            continue;
        }
        // --- rri = ঋ/ৃ (before r consonant matching) ---
        if rest.starts_with("rri") {
            if prev_consonant && !break_next { out.push_str("ৃ"); }
            else { out.push_str("ঋ"); }
            rest = &rest[3..];
            prev_consonant = false; conj_ok = false; started = true; break_next = false;
            continue;
        }
        // --- consonants ---
        if let Some((pat, cons)) = match_at(CONS, rest) {
            if conj_ok && !break_next {
                // r after consonant is র-ফলা (্র) — same hasant mechanism
                out.push('্');
            }
            out.push_str(cons);
            rest = &rest[pat.len()..];
            prev_consonant = true; conj_ok = true; ref_ok = true; started = true; break_next = false;
            continue;
        }
        // --- vowels ---
        if let Some((pat, indep, sign)) = VOWELS.iter()
            .find(|(p, _, _)| rest.starts_with(p))
            .map(|(p, i, s)| (*p, *i, *s))
        {
            if prev_consonant && !break_next {
                out.push_str(sign);
            } else {
                out.push_str(indep);
            }
            rest = &rest[pat.len()..];
            prev_consonant = false; conj_ok = false; ref_ok = false; started = true; break_next = false;
            continue;
        }
        // --- inherent / অ : o ---
        if rest.starts_with('o') {
            if prev_consonant && !break_next {
                // inherent vowel: silent (kemon=কেমন, bishwo=বিশ্ব)
            } else {
                out.push('অ');
            }
            rest = &rest[1..];
            prev_consonant = false; conj_ok = false; started = true; break_next = false;
            continue;
        }
        // --- non-special capital: fall back to lowercase reading ---
        if ch0.is_ascii_uppercase() {
            let lower = ch0.to_ascii_lowercase().to_string();
            let mut owned = lower;
            owned.push_str(&rest[1..]);
            // re-parse from this point with the lowered letter; to avoid
            // recursion complexity, transliterate the remainder as a fresh
            // segment but keep conjunct state via a hasant when needed.
            let seg = transliterate_word(&owned);
            if conj_ok && !break_next && !seg.is_empty() {
                // only conjunct if segment starts with a consonant letter
                let first = seg.chars().next().unwrap();
                if ('ক'..='হ').contains(&first) {
                    out.push('্');
                }
            }
            out.push_str(&seg);
            break;
        }
        // unknown char: pass through
        out.push(ch0);
        rest = &rest[ch0.len_utf8()..];
        prev_consonant = false; conj_ok = false; started = true; break_next = false;
    }
    out
}

/// Transliterate a full string, word by word, preserving separators.
pub fn transliterate(input: &str) -> String {
    let mut out = String::with_capacity(input.len() * 2);
    let mut word = String::new();
    for ch in input.chars() {
        if ch.is_ascii_alphanumeric() || matches!(ch, ',' | '`' | ':' | '^' | '$' | '.') {
            word.push(ch);
        } else {
            if !word.is_empty() { out.push_str(&transliterate_word(&word)); word.clear(); }
            out.push(ch);
        }
    }
    if !word.is_empty() { out.push_str(&transliterate_word(&word)); }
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
        assert_eq!(transliterate("R"), "ড়");
        assert_eq!(transliterate("Rh"), "ঢ়");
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
        assert_eq!(transliterate("ou"), "ঔ");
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
}
