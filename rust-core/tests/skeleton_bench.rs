//! Manual benchmark for the Bangla suggestion paths (not run by
//! default): `cargo test --release --test skeleton_bench --
//! --ignored --nocapture`. Skeleton inputs are ones whose exact and
//! trimmed prefix tiers find nothing, so `collect_skeleton` runs;
//! prefix inputs never reach it. Numbers are host numbers, useful
//! for before/after comparison, not as absolute device timings.

use std::hint::black_box;
use std::time::Instant;

use halkaboard_core::suggest_bangla;

fn bench(label: &str, inputs: &[&str]) {
    // Warm up, then time enough rounds for a stable median-ish mean.
    for input in inputs {
        black_box(suggest_bangla(input));
    }
    let rounds = 20_000usize;
    let start = Instant::now();
    let mut total = 0usize;
    for _ in 0..rounds {
        for input in inputs {
            total += black_box(suggest_bangla(input)).len();
        }
    }
    let per_call = start.elapsed().as_nanos() as f64 / (rounds * inputs.len()) as f64;
    println!(
        "{label}: {per_call:.0} ns/call ({} inputs, sink={total})",
        inputs.len()
    );
    for input in inputs {
        println!("  {input} -> {:?}", suggest_bangla(input));
    }
}

#[test]
#[ignore = "manual benchmark"]
fn bench_suggest_bangla() {
    bench("skeleton-hit", &["kemn", "shundor", "daka", "korc"]);
    bench("skeleton-miss", &["zqxjk", "xzxz", "qqqqq", "vzvz"]);
    bench("prefix", &["bha", "ami", "a", "kemo"]);
    for input in ["kemn", "shundor", "daka", "korc", "kemo", "bha"] {
        bench(input, &[input]);
    }
}
