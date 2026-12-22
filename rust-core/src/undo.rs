//! Undo-delete buffer: remembers text removed by backspace so one
//! tap can bring it back. All merge/cap/session logic is here in
//! Rust; Kotlin only reports what was deleted and commits what
//! [take] returns.
//!
//! Model: deletions happen before the cursor, so each new deleted
//! chunk belongs BEFORE the text already buffered ("hello" deleted
//! letter by letter arrives as o, l, l, e, h and must restore as
//! "hello"). A delete session continues while deletions keep
//! coming within [SESSION_GAP_MS]; a longer pause (or an explicit
//! [clear] from the IME on typing / field change) starts fresh.
//! The buffer is capped at [MAX_CHARS] chars — the oldest part of
//! a huge deletion (the tail of the buffer) is dropped, keeping
//! the most recently deleted text restorable.
//!
//! Privacy: the IME never pushes deletions from a password field
//! and clears the buffer on every field change; nothing is stored
//! on disk.


pub const MAX_CHARS: usize = 500;
const SESSION_GAP_MS: u64 = 8_000;

#[derive(Default)]
pub struct UndoBuffer {
    text: String,
    last_push_ms: u64,
}

impl UndoBuffer {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn push(&mut self, deleted: &str, now_ms: u64) {
        if deleted.is_empty() {
            return;
        }
        if self.text.is_empty()
            || now_ms.saturating_sub(self.last_push_ms) > SESSION_GAP_MS
        {
            self.text.clear();
        }
        self.last_push_ms = now_ms;
        // New chunk goes in front of what was deleted before it.
        let mut merged = String::with_capacity(deleted.len() + self.text.len());
        merged.push_str(deleted);
        merged.push_str(&self.text);
        self.text = merged;
        // Cap: drop from the tail (oldest deletion), on a char
        // boundary so Bangla/emoji clusters are never split at
        // the byte level.
        if self.text.chars().count() > MAX_CHARS {
            let cut = self
                .text
                .char_indices()
                .nth(MAX_CHARS)
                .map(|(i, _)| i)
                .unwrap_or(self.text.len());
            self.text.truncate(cut);
        }
    }

    pub fn take(&mut self) -> String {
        self.last_push_ms = 0;
        std::mem::take(&mut self.text)
    }

    pub fn clear(&mut self) {
        self.text.clear();
        self.last_push_ms = 0;
    }

    pub fn has(&self) -> bool {
        !self.text.is_empty()
    }
}

// Main-thread only, like personal.rs: no lock in the .so.
struct Store(std::cell::UnsafeCell<Option<UndoBuffer>>);
unsafe impl Sync for Store {}
static STORE: Store = Store(std::cell::UnsafeCell::new(None));

fn with<R>(f: impl FnOnce(&mut UndoBuffer) -> R) -> R {
    // SAFETY: main-thread-only access; no re-entry.
    let slot = unsafe { &mut *STORE.0.get() };
    f(slot.get_or_insert_with(UndoBuffer::new))
}

pub fn push(deleted: &str, now_ms: u64) {
    with(|b| b.push(deleted, now_ms));
}

pub fn take() -> String {
    with(|b| b.take())
}

pub fn clear() {
    with(|b| b.clear());
}

pub fn has() -> bool {
    with(|b| b.has())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn letter_by_letter_restores_in_order() {
        let mut b = UndoBuffer::new();
        for (i, c) in ["o", "l", "l", "e", "h"].iter().enumerate() {
            b.push(c, 1_000 + i as u64 * 100);
        }
        assert!(b.has());
        assert_eq!(b.take(), "hello");
        assert!(!b.has());
    }

    #[test]
    fn word_and_selection_chunks_merge() {
        let mut b = UndoBuffer::new();
        b.push("world", 1_000); // word-delete first
        b.push("hello ", 1_200); // then the word before it
        assert_eq!(b.take(), "hello world");
    }

    #[test]
    fn stale_session_starts_fresh() {
        let mut b = UndoBuffer::new();
        b.push("old", 1_000);
        b.push("new", 1_000 + SESSION_GAP_MS + 1);
        assert_eq!(b.take(), "new");
    }

    #[test]
    fn cap_keeps_most_recent() {
        let mut b = UndoBuffer::new();
        b.push(&"a".repeat(400), 1_000);
        b.push(&"b".repeat(400), 1_100);
        let out = b.take();
        assert_eq!(out.chars().count(), MAX_CHARS);
        assert!(out.starts_with(&"b".repeat(400)));
    }

    #[test]
    fn bangla_cluster_not_split() {
        let mut b = UndoBuffer::new();
        b.push("ক্ষ", 1_000);
        b.push("বাংলা ", 1_100);
        assert_eq!(b.take(), "বাংলা ক্ষ");
    }
}
