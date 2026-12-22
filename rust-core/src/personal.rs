//! Personal dictionary + next-word prediction (learned on-device).
//!
//! All ranking/learning logic lives here in Rust; Kotlin only
//! persists the serialized form (see [PersonalDict::serialize]) in
//! SharedPreferences and feeds committed words in. The store is
//! strictly bounded — at most [MAX_WORDS] words and [MAX_BIGRAMS]
//! word pairs, each word capped at [MAX_WORD_CHARS] chars — so the
//! retained heap stays in the low hundreds of KB worst case and
//! cannot grow with use. When a cap is hit, the least-frequent,
//! oldest entries are evicted in one batch.
//!
//! Privacy: the IME never calls [learn] from a password/sensitive
//! field, and nothing here touches the network or disk.


pub const MAX_WORDS: usize = 2000;
pub const MAX_BIGRAMS: usize = 2000;
const MAX_WORD_CHARS: usize = 32;
const EVICT_BATCH: usize = 200;

#[derive(Clone, Copy)]
struct Stat {
    freq: u32,
    seq: u64, // last-used sequence number (recency tiebreak)
}

#[derive(Default)]
pub struct PersonalDict {
    // Vec, not HashMap: caps are small (2000), queries scan anyway,
    // and hashbrown would add tens of KB to the .so.
    words: Vec<(String, Stat)>,
    bigrams: Vec<((String, String), Stat)>,
    seq: u64,
}

/// A word worth learning: 2..=32 chars, letters/marks only (English
/// or Bangla script), no digits or punctuation. Single letters and
/// numbers are never learned.
fn learnable(word: &str) -> Option<String> {
    let w = word.trim_matches(|c: char| c.is_ascii_whitespace());
    let n = w.chars().count();
    if !(2..=MAX_WORD_CHARS).contains(&n) {
        return None;
    }
    let mut has_letter = false;
    for c in w.chars() {
        if c.is_ascii_alphabetic() {
            has_letter = true;
        } else if (0x0980..=0x09FF).contains(&(c as u32)) {
            // Bangla block: letters, vowel signs, virama, nukta.
            has_letter = true;
        } else if c == '\'' || c == '\u{2019}' {
            // don't / it's
        } else {
            return None;
        }
    }
    if !has_letter {
        return None;
    }
    // English words are stored lowercase so "School" and "school"
    // are one entry; Bangla has no case and is unaffected.
    Some(w.to_ascii_lowercase())
}

fn evict<K>(entries: &mut Vec<(K, Stat)>, cap: usize) {
    if entries.len() <= cap {
        return;
    }
    // Keep the most frequent, then most recent.
    entries.sort_unstable_by(|a, b| b.1.freq.cmp(&a.1.freq).then(b.1.seq.cmp(&a.1.seq)));
    entries.truncate(cap.saturating_sub(EVICT_BATCH).max(1));
}

impl PersonalDict {
    pub fn new() -> Self {
        Self::default()
    }

    /// Learn one committed word, optionally after [prev].
    pub fn learn(&mut self, prev: &str, word: &str) {
        let Some(w) = learnable(word) else { return };
        self.seq += 1;
        let seq = self.seq;
        match self.words.iter_mut().find(|(k, _)| *k == w) {
            Some((_, e)) => {
                e.freq = e.freq.saturating_add(1).min(10_000);
                e.seq = seq;
            }
            None => self.words.push((w.clone(), Stat { freq: 1, seq })),
        }
        evict(&mut self.words, MAX_WORDS);
        if let Some(p) = learnable(prev) {
            if p != w {
                match self
                    .bigrams
                    .iter_mut()
                    .find(|((a, b), _)| *a == p && *b == w)
                {
                    Some((_, e)) => {
                        e.freq = e.freq.saturating_add(1).min(10_000);
                        e.seq = seq;
                    }
                    None => self.bigrams.push(((p, w), Stat { freq: 1, seq })),
                }
                evict(&mut self.bigrams, MAX_BIGRAMS);
            }
        }
    }

    /// Top completions for [prefix] (already-normalized by caller:
    /// lowercase English, or the Bangla transliteration prefix),
    /// most frequent first. The exact prefix itself is excluded —
    /// the bar already shows the typed word in the center slot.
    pub fn suggest_prefix(&self, prefix: &str, limit: usize) -> Vec<String> {
        if prefix.is_empty() || limit == 0 {
            return Vec::new();
        }
        let mut hits: Vec<(&String, &Stat)> = self
            .words
            .iter()
            .filter(|(w, _)| w.len() > prefix.len() && w.starts_with(prefix))
            .map(|(w, s)| (w, s))
            .collect();
        hits.sort_unstable_by(|a, b| b.1.freq.cmp(&a.1.freq).then(b.1.seq.cmp(&a.1.seq)));
        hits.truncate(limit);
        hits.into_iter().map(|(w, _)| w.clone()).collect()
    }

    /// Top words that followed [prev] before, most frequent first.
    pub fn next_words(&self, prev: &str, limit: usize) -> Vec<String> {
        let Some(p) = learnable(prev) else {
            return Vec::new();
        };
        let mut hits: Vec<(&String, &Stat)> = self
            .bigrams
            .iter()
            .filter(|((a, _), _)| *a == p)
            .map(|((_, b), s)| (b, s))
            .collect();
        hits.sort_unstable_by(|a, b| b.1.freq.cmp(&a.1.freq).then(b.1.seq.cmp(&a.1.seq)));
        hits.truncate(limit);
        hits.into_iter().map(|(w, _)| w.clone()).collect()
    }

    pub fn word_count(&self) -> usize {
        self.words.len()
    }

    /// Line format: `w\tfreq\tseq\tword` / `b\tfreq\tseq\tprev\tword`.
    /// Words never contain tabs/newlines (see [learnable]).
    pub fn serialize(&self) -> String {
        // Hand-built (no format! machinery in the tiny .so).
        fn push_num(out: &mut String, mut n: u64) {
            let mut buf = [0u8; 20];
            let mut i = buf.len();
            loop {
                i -= 1;
                buf[i] = b'0' + (n % 10) as u8;
                n /= 10;
                if n == 0 {
                    break;
                }
            }
            out.push_str(std::str::from_utf8(&buf[i..]).unwrap_or("0"));
        }
        let mut out = String::new();
        for (w, s) in &self.words {
            out.push_str("w\t");
            push_num(&mut out, s.freq as u64);
            out.push('\t');
            push_num(&mut out, s.seq);
            out.push('\t');
            out.push_str(w);
            out.push('\n');
        }
        for ((a, b), s) in &self.bigrams {
            out.push_str("b\t");
            push_num(&mut out, s.freq as u64);
            out.push('\t');
            push_num(&mut out, s.seq);
            out.push('\t');
            out.push_str(a);
            out.push('\t');
            out.push_str(b);
            out.push('\n');
        }
        out
    }

    /// Replace contents from [serialize] output. Corrupt lines are
    /// skipped; caps are enforced, so a tampered/huge blob cannot
    /// grow memory beyond the bounds.
    pub fn load(&mut self, data: &str) {
        self.words.clear();
        self.bigrams.clear();
        self.seq = 0;
        for line in data.lines().take(MAX_WORDS + MAX_BIGRAMS + 16) {
            let mut it = line.split('\t');
            let (Some(kind), Some(freq), Some(seq)) = (it.next(), it.next(), it.next())
            else {
                continue;
            };
            let (Some(freq), Some(seq)) = (parse_u64(freq), parse_u64(seq)) else {
                continue;
            };
            let freq = freq.min(u32::MAX as u64) as u32;
            let stat = Stat {
                freq: freq.clamp(1, 10_000),
                seq,
            };
            match kind {
                "w" => {
                    if let Some(w) = it.next().and_then(learnable) {
                        if self.words.len() < MAX_WORDS
                            && !self.words.iter().any(|(k, _)| *k == w)
                        {
                            self.words.push((w, stat));
                        }
                    }
                }
                "b" => {
                    if let (Some(a), Some(b)) = (it.next(), it.next()) {
                        if let (Some(a), Some(b)) = (learnable(a), learnable(b)) {
                            if self.bigrams.len() < MAX_BIGRAMS
                                && !self
                                    .bigrams
                                    .iter()
                                    .any(|((x, y), _)| *x == a && *y == b)
                            {
                                self.bigrams.push(((a, b), stat));
                            }
                        }
                    }
                }
                _ => {}
            }
            self.seq = self.seq.max(seq);
        }
    }

    pub fn clear(&mut self) {
        self.words.clear();
        self.bigrams.clear();
        self.seq = 0;
    }
}

fn parse_u64(s: &str) -> Option<u64> {
    if s.is_empty() || s.len() > 19 {
        return None;
    }
    let mut n: u64 = 0;
    for b in s.bytes() {
        if !b.is_ascii_digit() {
            return None;
        }
        n = n.checked_mul(10)?.checked_add((b - b'0') as u64)?;
    }
    Some(n)
}

// ---- process-wide store (the IME process is long-lived) ----
// Main-thread only: every JNI entry is called from the IME/app main
// thread, so no lock is needed (a Mutex would add KBs to the .so).

struct Store(std::cell::UnsafeCell<Option<PersonalDict>>);
unsafe impl Sync for Store {}
static STORE: Store = Store(std::cell::UnsafeCell::new(None));

fn with<R>(f: impl FnOnce(&mut PersonalDict) -> R) -> R {
    // SAFETY: main-thread-only access (see above); no re-entry —
    // callbacks never call back into this module.
    let slot = unsafe { &mut *STORE.0.get() };
    f(slot.get_or_insert_with(PersonalDict::new))
}

pub fn learn(prev: &str, word: &str) {
    with(|d| d.learn(prev, word));
}

pub fn suggest_prefix(prefix: &str, limit: usize) -> Vec<String> {
    with(|d| d.suggest_prefix(prefix, limit))
}

pub fn next_words(prev: &str, limit: usize) -> Vec<String> {
    with(|d| d.next_words(prev, limit))
}

pub fn load(data: &str) {
    with(|d| d.load(data));
}

pub fn serialize() -> String {
    with(|d| d.serialize())
}

pub fn clear() {
    with(|d| d.clear());
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn learns_and_suggests_by_frequency() {
        let mut d = PersonalDict::new();
        d.learn("", "school");
        d.learn("", "school");
        d.learn("", "science");
        d.learn("", "School"); // same entry, lowercased
        assert_eq!(d.suggest_prefix("sc", 3), vec!["school", "science"]);
        assert!(d.suggest_prefix("school", 3).is_empty()); // exact excluded
    }

    #[test]
    fn next_word_bigrams() {
        let mut d = PersonalDict::new();
        d.learn("ami", "jabo");
        d.learn("ami", "jabo");
        d.learn("ami", "khabo");
        d.learn("tumi", "jabe");
        assert_eq!(d.next_words("ami", 3), vec!["jabo", "khabo"]);
        assert!(d.next_words("unknown", 3).is_empty());
    }

    #[test]
    fn bangla_words_learn_and_complete() {
        let mut d = PersonalDict::new();
        d.learn("আমি", "বিশ্ববিদ্যালয়ে");
        d.learn("আমি", "বিশ্ববিদ্যালয়ে");
        d.learn("আমি", "বাজারে");
        assert_eq!(d.suggest_prefix("বিশ্ব", 3), vec!["বিশ্ববিদ্যালয়ে"]);
        assert_eq!(d.next_words("আমি", 3)[0], "বিশ্ববিদ্যালয়ে");
    }

    #[test]
    fn rejects_unlearnable() {
        let mut d = PersonalDict::new();
        d.learn("", "a"); // too short
        d.learn("", "abc123"); // digits
        d.learn("", "hello world"); // space
        d.learn("", "https://x.com");
        assert_eq!(d.word_count(), 0);
    }

    #[test]
    fn caps_evict_least_frequent() {
        let mut d = PersonalDict::new();
        d.learn("", "keepme");
        d.learn("", "keepme");
        d.learn("", "keepme");
        for i in 0..(MAX_WORDS + 50) {
            // letters-only unique words: base-26 suffix
            let mut n = i;
            let mut w = String::from("w");
            loop {
                w.push((b'a' + (n % 26) as u8) as char);
                n /= 26;
                if n == 0 {
                    break;
                }
            }
            d.learn("", &w);
        }
        assert!(d.word_count() <= MAX_WORDS);
        assert_eq!(d.suggest_prefix("keep", 1), vec!["keepme"]);
    }

    #[test]
    fn serialize_roundtrip_and_corrupt_input() {
        let mut d = PersonalDict::new();
        d.learn("ami", "jabo");
        d.learn("ami", "jabo");
        let blob = d.serialize();
        let mut e = PersonalDict::new();
        e.load(&blob);
        assert_eq!(e.next_words("ami", 3), vec!["jabo"]);
        e.load("garbage\nw\tx\ty\tword\nw\t5\t9\tvalid\n");
        assert_eq!(e.suggest_prefix("val", 3), vec!["valid"]);
    }
}
