<p align="center">
  <img src="docs/logo.svg" alt="HalkaBoard logo" width="128" height="128">
</p>

<h1 align="center">HalkaBoard</h1>

<p align="center">
  A very low-RAM Android keyboard with English and Avro phonetic Bangla —
  built for 2 GB RAM phones where heavy keyboards refuse to open.
</p>

<p align="center">
  <strong>Version 1.2.3</strong> · APK ~341 KB · Android 10+ (minSdk 29) · arm64
</p>

## Why HalkaBoard?

On low-RAM phones (e.g. Realme C11, 2 GB), mainstream keyboards are often
killed by the system and fail to open. HalkaBoard is designed to stay tiny
and leak-free so it always opens and never grows in the background:

- **~341 KB APK** — R8-minified, single arm64 native library
- **Rust core** — transliteration and suggestions run in a small native
  library with near-zero per-keypress allocation
- **One Canvas-drawn view** — no Compose, no WebView, no AndroidX
- **Minimal permissions** — `VIBRATE`, plus `INTERNET` used only
  for the once-a-day GitHub update check (Settings → Updates; turn
  it off and the app makes no network requests). No
  `RECORD_AUDIO`; nothing you type ever leaves the phone
- **Bounded memory everywhere** — clipboard history, recent emoji and
  suggestions are all capped; emoji data is released when the panel closes

## Features

- **English QWERTY** with Shift / Caps Lock, key-press preview,
  long-press alternates, accelerating backspace repeat
- **Avro phonetic Bangla** — type in English letters, get Bangla:
  `ami` → আমি, `kemon acho` → কেমন আছো, `bangla` → বাংলা.
  Capitals carry meaning (Shift+T = ট, Th = ঠ, S = শ, Sh = ষ, R = ড়);
  digits become ০-৯ in Bangla mode. The engine is a Rust port of
  jsAvroPhonetic, differential-tested against the reference over a
  2,607-case corpus
- **Suggestions** for both English and Bangla, in a slim suggestion bar
- **Toolbar & clipboard** — Gboard-style toolbar with a clipboard panel.
  Clipboard history is **off by default** (opt-in in settings); when
  enabled it keeps the last 10 copies (≤2000 chars each) on-device
  only, never from password/sensitive fields, and disabling it or
  tapping "Clear clipboard history" erases the stored history
- **Voice typing** via the phone's own speech recognizer — recognition
  is done by Android's configured speech service (not HalkaBoard),
  which may process audio online under its own policy; HalkaBoard
  itself records and stores no audio
- **Calculator-style number pad** — opens from the toolbar `123` key and
  automatically in number / phone / numeric-password fields; `?123`
  opens symbols only
- **Emoji panel** — full Emoji 15.1 set in 9 categories + Recent,
  skin-tone variants via long-press
- **Themes & settings** — preset themes, keyboard size and other options
  with live preview, all inside the app
- **English / বাংলা app toggle** — the settings app itself switches
  language; your choice is remembered
- **Two ways to switch English ⇄ অভ্র** (Settings → Layout):
  the EN/BN button (default; spacebar swipe moves the cursor), or
  Ridmik-style **spacebar slide** — no EN/BN key and a wider
  spacebar; a **fast slide** switches language, while
  **hold-then-slide** (or a slow slide) moves the cursor, so
  both gestures coexist
- **Hold C to copy** the selected text, **hold V to paste** —
  both fire directly at the hold threshold, no popup; both are
  blocked in password/sensitive fields, and copied text enters clipboard
  history only if that opt-in is on
- Spacebar-swipe cursor movement (both language-switch modes),
  double-space দাঁড়ি/period, auto-capitalization, adaptive Enter
  key (Search/Go/Send/Done/Next)
- Minimal thin-line vector icons (Lucide paths) — no emoji glyphs as UI
  icons
- **Update check** — once a day the app asks GitHub whether a newer
  Release exists; if so, an English notification offers the update
  (tap → progress in the notification itself, app never opens → system installer). Release APK assets must be
  named `HalkaBoard-<version>.apk` under tag `v<version>`. The
  keyboard itself never touches the network

## Install

1. Download `HalkaBoard-1.2.3.apk` from the
   [Releases](https://github.com/nakib360/halka-board/releases) page.
2. Install it (allow "install from unknown sources" if asked).
   Google Play Protect may show a scan prompt for sideloaded keyboards —
   choose **Install anyway / Install without scanning** and wait for the
   install to finish.
3. Open HalkaBoard, enable it as a keyboard, then select it as the
   current keyboard.
4. Type anywhere. The EN/BN key toggles English ⇄ অভ্র (Avro) and
   the spacebar shows the active mode — or switch to spacebar
   slide in Settings → Layout: fast slide switches language,
   hold-then-slide moves the cursor.

> Note: the 1.2.3 APK is arm64-only (64-bit phones). It will not install
> on 32-bit-only devices.

## Architecture

| Layer | What it does |
|---|---|
| Kotlin (thin) | `HalkaImeService` (InputMethodService), `KeyboardView` (single custom Canvas view), `MainActivity` (settings) |
| Rust core (`rust-core/`) | Avro transliteration engine + English/Bangla suggestion engines, compiled to `libhalkaboard_core.so`, called via JNI with zero external crates |

- minSdk 29 (Android 10), targetSdk 34, ABI: arm64-v8a
- Password fields are treated as sensitive: no clipboard sync, no voice
  commit, no reading of surrounding text, no suggestion accumulation

## Build

Prerequisites: JDK 17, Android SDK (platform 34, build-tools 34.0.0,
NDK 26.3.11579264), Rust (stable) with the `aarch64-linux-android`
target, Kotlin compiler 1.9.24 (manual pipeline) — or the Gradle
wrapper (`./gradlew`, Gradle 8.7, AGP 8.5.2; `gradlew.bat` on
Windows). The manual scripts are Linux-oriented; on Windows use the
Gradle/Android Studio path.
A CI workflow definition (Rust fmt/clippy/tests + Android unit
tests/debug APK) is prepared in `.github/workflows/ci.yml`; it is
not yet active on GitHub. Note: `gradle/wrapper/gradle-wrapper.jar`
must be present for `./gradlew` to bootstrap — if it is missing
from your clone, generate the wrapper once with a local Gradle 8.7
(`gradle wrapper --gradle-version 8.7`).

```sh
export HALKABOARD_KEYSTORE_PASSWORD='<your keystore password>'
bash build-apk.sh
```

`build-apk.sh` runs the manual pipeline — Rust `.so` → aapt2 → kotlinc →
d8 → R8 minify → zipalign → apksigner (v1+v2+v3) — and produces a signed
`HalkaBoard.apk` in the project root. Gradle files are included too, so
the project also opens in Android Studio.

The signing keystore is **not committed to git**; its password is read
from the `HALKABOARD_KEYSTORE_PASSWORD` environment variable. Updates
must be signed with the same key or Android will refuse to install them
over the old version — keep a private backup of the keystore.

## Known limitations

- arm64-only APK: 32-bit-only devices are not supported.
- Play Protect shows a scan prompt for sideloaded keyboards; this
  cannot be removed in code.
- Voice recognition quality/privacy depends on the phone's speech
  service; HalkaBoard adds no `RECORD_AUDIO` permission. Its
  `INTERNET` permission is used only by the optional update check.
- Tested on a Realme C11 (2 GB RAM) by the author; broader
  real-device coverage (other OEM editors, password managers,
  landscape, large screens) is still limited — reports welcome.

## Third-party licenses

- **jsAvroPhonetic** (OmicronLab) — Avro phonetic pattern table and
  matching algorithm, Mozilla Public License 1.1
- **Lucide** icons — ISC license

See [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) for details.
