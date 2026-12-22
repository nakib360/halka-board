//! Offline emoji search: matching/ranking in Rust over the packed
//! keyword table (emoji_names.rs, generated). Kotlin maps the
//! returned indices onto its flattened emoji grid. The table is
//! static data (no heap until a search runs, and a search only
//! allocates its small result list), so typing RAM is unaffected.

use crate::emoji_names::EMOJI_KEYWORDS;

pub const MAX_RESULTS: usize = 96;

/// Score one keyword word against one query token.
/// Exact > prefix > shared stem ("smile" ~ "smiling") > substring.
fn token_score(word: &str, token: &str) -> u32 {
    if word == token {
        100
    } else if word.starts_with(token) {
        60
    } else if common_prefix(word, token) >= 4 {
        40
    } else if word.contains(token) {
        20
    } else {
        0
    }
}

fn common_prefix(a: &str, b: &str) -> usize {
    a.bytes().zip(b.bytes()).take_while(|(x, y)| x == y).count()
}

/// Indices (into the flattened EmojiData grid) matching [query].
/// Every query token must match some keyword word. Ranking: total
/// score first, then fewer keyword words (more specific emoji —
/// 🔥 "fire" before 🚒 "fire engine"), then grid order.
pub fn search(query: &str) -> Vec<usize> {
    let tokens: Vec<String> = query
        .split(' ')
        .take(4)
        .map(|t| {
            t.bytes()
                .filter(|b| b.is_ascii_alphanumeric())
                .map(|b| b.to_ascii_lowercase() as char)
                .collect()
        })
        .filter(|t: &String| !t.is_empty())
        .collect();
    if tokens.is_empty() {
        return Vec::new();
    }
    let mut hits: Vec<(u32, usize, usize, usize)> = Vec::new(); // score, words, chars, index
    for (index, line) in EMOJI_KEYWORDS.lines().enumerate() {
        let mut total = 0u32;
        let mut matched = true;
        for token in &tokens {
            // Position bonus: an exact match as the first keyword
            // word (the emoji's main name) outranks later mentions,
            // so fire -> 🔥 before 🐦‍🔥 "bird fire".
            let best = line
                .split(' ')
                .enumerate()
                .map(|(i, w)| {
                    let base = token_score(w, token);
                    if base == 100 {
                        base + 10u32.saturating_sub(i as u32 * 2)
                    } else {
                        base
                    }
                })
                .max()
                .unwrap_or(0);
            if best == 0 {
                matched = false;
                break;
            }
            total += best;
        }
        if matched {
            hits.push((total, line.split(' ').count(), line.len(), index));
        }
    }
    hits.sort_unstable_by(|a, b| {
        b.0.cmp(&a.0)
            .then(a.1.cmp(&b.1))
            .then(a.2.cmp(&b.2))
            .then(a.3.cmp(&b.3))
    });
    hits.truncate(MAX_RESULTS);
    hits.into_iter().map(|(_, _, _, i)| i).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn line(i: usize) -> &'static str {
        EMOJI_KEYWORDS.lines().nth(i).unwrap()
    }

    #[test]
    fn table_aligned_with_grid() {
        assert_eq!(EMOJI_KEYWORDS.lines().count(), 2018);
    }

    #[test]
    fn heart_fire_smile_found() {
        let heart = search("heart");
        assert!(!heart.is_empty());
        assert!(heart.iter().take(5).all(|&i| line(i).contains("heart")));
        let fire = search("fire");
        assert_eq!(line(fire[0]), "fire hot"); // 🔥 itself first
        let smile = search("smile");
        assert!(!smile.is_empty());
        assert!(smile.iter().any(|&i| line(i).contains("smiling")));
    }

    #[test]
    fn multi_token_and_country() {
        let bd = search("bangladesh flag");
        assert_eq!(bd.len(), 1);
        assert!(line(bd[0]).contains("bangladesh"));
        assert!(search("zzzzqq").is_empty());
        assert!(search("").is_empty());
    }

    #[test]
    fn results_capped() {
        assert!(search("face").len() <= MAX_RESULTS);
    }
}
