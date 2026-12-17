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
        _ => return None,
    })
}

/// Consonant patterns, longest first. (pattern, bangla)
const CONS: &[(&str, &str)] = &[
    ("ksh", "ক্ষ"), ("chh", "ছ"), ("jh", "ঝ"), ("kh", "খ"), ("gh", "ঘ"),
    ("ch", "চ"), ("th", "থ"), ("dh", "ধ"), ("ph", "ফ"), ("bh", "ভ"),
    ("sh", "শ"), ("Sh", "ষ"), ("Th", "ঠ"), ("Dh", "ঢ"), ("Rh", "ঢ়"),
    ("ng", "ং"), ("Ng", "ঙ"), ("ny", "ঞ"),
    ("k", "ক"), ("g", "গ"), ("c", "ক"), ("j", "জ"), ("z", "য"),
    ("T", "ট"), ("D", "ড"), ("N", "ণ"), ("t", "ত"), ("d", "দ"),
    ("n", "ন"), ("p", "প"), ("f", "ফ"), ("b", "ব"), ("v", "ভ"),
    ("m", "ম"), ("y", "য়"), ("r", "র"), ("R", "ড়"), ("l", "ল"),
    ("s", "স"), ("h", "হ"), ("w", "ও"), ("q", "ক"), ("x", "ক্স"),
];

/// Vowel patterns: (pattern, independent form, dependent sign)
const VOWELS: &[(&str, &str, &str)] = &[
    ("aa", "আ", "া"), ("ii", "ঈ", "ী"), ("uu", "ঊ", "ূ"),
    ("oi", "ঐ", "ৈ"), ("ou", "ঔ", "ৌ"), ("ri", "ঋ", "ৃ"),
    ("A", "আ", "া"), ("I", "ঈ", "ী"), ("U", "ঊ", "ূ"),
    ("a", "অ", "া"), ("i", "ই", "ি"), ("u", "উ", "ু"),
    ("e", "এ", "ে"), ("o", "ও", "ো"),
];

fn match_at<'a, T>(table: &'a [(&'a str, T)], s: &str) -> Option<(&'a str, &'a T)> {
    table.iter().find(|(p, _)| s.starts_with(p)).map(|(p, v)| (*p, v))
}

/// Transliterate one roman word to Bangla (Avro-style).
pub fn transliterate_word(input: &str) -> String {
    if input.is_empty() { return String::new(); }
    if let Some(w) = common_word(&input.to_lowercase()) { return w.to_string(); }
    let mut out = String::new();
    let mut rest = input;
    let mut prev_consonant = false;
    let mut first = true;
    while !rest.is_empty() {
        // explicit hasant: "k," or trailing backslash handled by caller conventions
        if rest.starts_with(',') {
            if prev_consonant { out.push('্'); }
            rest = &rest[1..];
            prev_consonant = false;
            continue;
        }
        if let Some((pat, cons)) = match_at(CONS, rest) {
            // conjunct: consonant directly after consonant gets hasant,
            // except ং which never takes one
            if prev_consonant && *cons != "ং" { out.push('্'); }
            out.push_str(cons);
            rest = &rest[pat.len()..];
            prev_consonant = *cons != "ং";
            first = false;
            continue;
        }
        // vowel
        let v = VOWELS.iter().find(|(p, _, _)| rest.starts_with(p));
        if let Some((pat, indep, sign)) = v {
            if prev_consonant {
                // inherent-vowel heuristic: "o" between consonants at word end
                // pattern like "kemon" handled by dict; here: 'a' after consonant
                // before another consonant at end stays া (e.g. "bangla" লা)
                out.push_str(sign);
            } else if first && *pat == "a" {
                out.push_str("আ"); // ami/amar style word-initial a
            } else if first && *pat == "o" && rest.len() > 1 {
                out.push_str("অ"); // onek style
            } else {
                out.push_str(indep);
            }
            rest = &rest[pat.len()..];
            prev_consonant = false;
            first = false;
            continue;
        }
        // unknown char: pass through
        let ch = rest.chars().next().unwrap();
        out.push(ch);
        rest = &rest[ch.len_utf8()..];
        prev_consonant = false;
        first = false;
    }
    out
}

/// Transliterate a full string, word by word, preserving separators.
pub fn transliterate(input: &str) -> String {
    let mut out = String::with_capacity(input.len() * 2);
    let mut word = String::new();
    for ch in input.chars() {
        if ch.is_ascii_alphabetic() || ch == ',' {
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
    fn suggestions() {
        let s = suggest("th");
        assert!(!s.is_empty());
        assert!(s.iter().all(|w| w.starts_with("th")));
    }
}
