//! Differential-testing helper: reads roman lines on stdin, prints
//! HalkaBoard's transliteration for each. Not shipped in the APK.
use std::io::{self, BufRead};
fn main() {
    let stdin = io::stdin();
    for line in stdin.lock().lines() {
        let line = line.unwrap();
        println!("{}", halkaboard_core::transliterate(&line));
    }
}
