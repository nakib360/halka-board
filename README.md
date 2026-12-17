# HalkaBoard — হালকা কিবোর্ড

A very low-RAM Android keyboard (IME) built for 2 GB RAM phones like the
Realme C11, where heavy keyboards (Gboard etc.) get killed by the system
and refuse to open.

**Design goals:** one Canvas-drawn View, no Compose/WebView, no image
assets, no internet permission, no background services. Target RAM use
is a fraction of mainstream keyboards. APK is ~1.2 MB.

## Features (phase 1)

- English QWERTY with Shift (tap = next letter uppercase,
  double-tap = Caps Lock), long-press backspace repeat
- **Bangla (real Avro phonetic)** — type in English letters, get Bangla:
  `ami` → আমি, `kemon acho` → কেমন আছো, `bangla` → বাংলা,
  `bondhu` → বন্ধু, `bishwo` → বিশ্ব, `dhorrmo` → ধর্ম.
  Capitals carry meaning (Shift+T = ট, Th = ঠ, S = শ, Sh = ষ, R = ড়);
  `ng` = ং, `:` = ঃ, `^` = ঁ, `.` = ।, digits become ০-৯.
  Live composing preview in the suggestion bar; space commits.
  The engine is a faithful Rust port of jsAvroPhonetic (OmicronLab,
  MPL-1.1; see THIRD_PARTY_LICENSES.md) — all 289 patterns with their
  contextual rules, differential-tested against the reference over a
  2,607-case corpus (`tools/avro-diff.sh`); only intentional
  common-word overrides differ (acho → আছো, dhaka → ঢাকা).
- Suggestion bar — slim bar, typed word in the middle with suggestions
  on both sides; Gboard-style key-press preview bubble; adaptive enter
  key (Search/Go/Send/Done/Next); smooth accelerating backspace
- Emoji panel — all 3,773 fully-qualified Emoji 15.1 emojis: 2,018 in
  9 Gboard-style categories + Recent, 1,755 skin-tone variants via
  long-press picker, fling-scrolling grid, system font
  (regenerate data with `tools/gen_emoji.py`)
- Numbers/symbols pages (?123, =\<)
- Long-press alternate characters (à á â…, punctuation on `.`)
- Dark theme, key-press highlight, light vibration, production-style
  vector icons (Material icon language) drawn on Canvas — no emoji
  glyphs or image assets for UI icons
- **No INTERNET permission** — nothing you type leaves the phone

## Architecture

- **Kotlin (thin layer):** `HalkaImeService` (InputMethodService) +
  `KeyboardView` (single custom Canvas View) + `MainActivity` (setup).
  No AndroidX, no AppCompat, no Compose.
- **Rust core** (`rust-core/`, compiled to `libhalkaboard_core.so`):
  Avro-style transliteration engine + English suggestion engine
  (2,000-word list embedded, prefix match). Called from Kotlin via JNI
  entry points implemented directly against the JNI vtable — zero
  external crates.
- minSdk 29 (Android 10), targetSdk 34, ABIs: arm64-v8a + armeabi-v7a.

## Install

1. Copy `HalkaBoard.apk` to the phone and install it
   (allow "install from unknown sources" if asked).
2. Open HalkaBoard → **১. কিবোর্ড চালু করো** → enable HalkaBoard.
3. Back in the app → **২. HalkaBoard বেছে নাও** → select HalkaBoard.
4. Type anywhere. EN/BN button toggles English ⇄ অভ্র (Avro); the
   spacebar shows the active mode (English / অভ্র).

## Rebuild

Prerequisites: JDK 17, Android SDK (platform 34, build-tools 34.0.0,
NDK 26), Rust (rustup) with `aarch64-linux-android` and
`armv7-linux-androideabi` targets, Kotlin compiler 1.9.24.

```sh
export HALKABOARD_KEYSTORE_PASSWORD='<your keystore password>'
bash build-apk.sh   # rust .so + aapt2 + kotlinc + d8 + zipalign + sign
```

This produces a signed `HalkaBoard.apk` in the project root.
Gradle files are included too, so the project also opens in
Android Studio (`./gradlew assembleRelease` after generating the
wrapper with a local Gradle).

### Signing key

`halkaboard.keystore` (password supplied via the `HALKABOARD_KEYSTORE_PASSWORD`
environment variable, alias `halkaboard`) is
**not committed to git** — keep a private backup. Future updates must
be signed with the same key or Android will refuse to install them
over the old version.

## Status

Phase 1 MVP. Built and verified on the build machine (APK structure,
permissions, native libs, Rust unit tests). **Not yet tested on a real
phone** — first on-device test is the next step.
