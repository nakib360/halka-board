#!/usr/bin/env bash
# Build the Rust core for Android and copy .so files into the app's jniLibs.
set -euo pipefail
cd "$(dirname "$0")"
export PATH="$HOME/.cargo/bin:$PATH"
NDK="${ANDROID_NDK_HOME:-$HOME/Android/sdk/ndk/26.3.11579264}"
BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
mkdir -p rust-core/.cargo app/src/main/jniLibs/arm64-v8a app/src/main/jniLibs/armeabi-v7a
cat > rust-core/.cargo/config.toml <<EOF
[target.aarch64-linux-android]
linker = "$BIN/aarch64-linux-android29-clang"
[target.armv7-linux-androideabi]
linker = "$BIN/armv7a-linux-androideabi29-clang"
EOF
cd rust-core
cargo build --release --target aarch64-linux-android
cargo build --release --target armv7-linux-androideabi
cp target/aarch64-linux-android/release/libhalkaboard_core.so ../app/src/main/jniLibs/arm64-v8a/
cp target/armv7-linux-androideabi/release/libhalkaboard_core.so ../app/src/main/jniLibs/armeabi-v7a/
ls -lh ../app/src/main/jniLibs/*/*.so
