//! Clipboard history decisions: pin protection, auto-clear expiry,
//! ordering and caps. Kotlin owns storage/UI and passes only
//! metadata (pinned flag + timestamp per item, never the text), so
//! clip contents never cross into Rust.
//!
//! Rules:
//! - Pinned items never expire and sort first (stable order).
//! - Unpinned items expire when older than the chosen TTL
//!   (0 = never). Items with no timestamp (legacy history from
//!   before timestamps existed, ts = 0) are kept — Kotlin stamps
//!   them on first load, so existing history is never wiped by an
//!   upgrade; the TTL clock starts from the upgrade.
//! - Total history is capped at [MAX_ITEMS]; pinned items are
//!   exempt from cap eviction, unpinned fill the remaining slots
//!   newest-first. At most [MAX_PINS] items can be pinned so the
//!   history always has room for fresh copies.

pub const MAX_ITEMS: usize = 10;
pub const MAX_PINS: usize = 8;

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct ClipMeta {
    pub pinned: bool,
    pub ts_ms: i64,
}

/// Indices of items to keep, in display order (pinned first).
pub fn keep_indices(items: &[ClipMeta], now_ms: i64, ttl_hours: i64) -> Vec<usize> {
    let ttl_ms = ttl_hours.saturating_mul(3_600_000);
    let alive = |m: &ClipMeta| {
        m.pinned || ttl_hours <= 0 || m.ts_ms <= 0 || now_ms - m.ts_ms <= ttl_ms
    };
    let mut pinned: Vec<usize> = Vec::new();
    let mut unpinned: Vec<usize> = Vec::new();
    for (i, m) in items.iter().enumerate() {
        if !alive(m) {
            continue;
        }
        if m.pinned {
            pinned.push(i);
        } else {
            unpinned.push(i);
        }
    }
    let room = MAX_ITEMS.saturating_sub(pinned.len());
    unpinned.truncate(room);
    pinned.extend(unpinned);
    pinned
}

/// Whether one more pin is allowed given the current pin count.
pub fn can_pin(current_pins: usize) -> bool {
    current_pins < MAX_PINS
}

/// Parse "pin,ts;pin,ts;..." metadata from Kotlin and return the
/// kept indices comma-joined. Malformed entries are treated as
/// unpinned with no timestamp (kept, per the legacy rule).
pub fn keep_indices_packed(meta: &str, now_ms: i64, ttl_hours: i64) -> String {
    if meta.is_empty() {
        return String::new();
    }
    let items: Vec<ClipMeta> = meta
        .split(';')
        .take(64)
        .map(|e| {
            let (pin, ts) = e.split_once(',').unwrap_or(("0", "0"));
            ClipMeta {
                pinned: pin == "1",
                ts_ms: parse_i64(ts),
            }
        })
        .collect();
    let mut out = String::new();
    for i in keep_indices(&items, now_ms, ttl_hours) {
        if !out.is_empty() {
            out.push(',');
        }
        push_usize(&mut out, i);
    }
    out
}

pub fn parse_i64(s: &str) -> i64 {
    let (neg, digits) = match s.strip_prefix('-') {
        Some(rest) => (true, rest),
        None => (false, s),
    };
    let mut n: i64 = 0;
    for b in digits.bytes() {
        if !b.is_ascii_digit() {
            return 0;
        }
        n = n.saturating_mul(10).saturating_add((b - b'0') as i64);
    }
    if neg { -n } else { n }
}

pub fn push_usize(out: &mut String, mut n: usize) {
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

#[cfg(test)]
mod tests {
    use super::*;

    fn m(pinned: bool, ts_ms: i64) -> ClipMeta {
        ClipMeta { pinned, ts_ms }
    }

    #[test]
    fn pinned_first_and_never_expires() {
        let now = 100 * 3_600_000;
        let items = [m(false, now), m(true, 1), m(false, now)];
        assert_eq!(keep_indices(&items, now, 24), vec![1, 0, 2]);
    }

    #[test]
    fn expiry_by_ttl() {
        let now = 100 * 3_600_000;
        let items = [
            m(false, now - 2 * 3_600_000),  // 2h old
            m(false, now - 30 * 3_600_000), // 30h old
        ];
        assert_eq!(keep_indices(&items, now, 1), vec![]);
        assert_eq!(keep_indices(&items, now, 24), vec![0]);
        assert_eq!(keep_indices(&items, now, 0), vec![0, 1]); // never
    }

    #[test]
    fn legacy_no_timestamp_kept() {
        let items = [m(false, 0)];
        assert_eq!(keep_indices(&items, 999_999_999, 1), vec![0]);
    }

    #[test]
    fn cap_trims_unpinned_not_pinned() {
        let mut items = vec![m(true, 1), m(true, 1)];
        items.extend((0..12).map(|i| m(false, 1000 + i)));
        let kept = keep_indices(&items, 2000, 0);
        assert_eq!(kept.len(), MAX_ITEMS);
        assert_eq!(&kept[..2], &[0, 1]);
    }

    #[test]
    fn packed_roundtrip() {
        let now = 100 * 3_600_000i64;
        let meta = format!("0,{};1,1;0,{}", now, now - 30 * 3_600_000);
        assert_eq!(keep_indices_packed(&meta, now, 24), "1,0");
        assert_eq!(keep_indices_packed("", now, 24), "");
        assert!(can_pin(MAX_PINS - 1));
        assert!(!can_pin(MAX_PINS));
    }
}
