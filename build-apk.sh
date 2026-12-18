#!/usr/bin/env bash
# Manual APK build pipeline (no Gradle needed):
# aapt2 (resources) -> kotlinc + javac (code) -> d8 (dex) -> zipalign -> apksigner
# Gradle files are also in the repo for Android Studio users; this script is
# the lightweight path used to produce the release APK.
set -euo pipefail
if [ -z "${HALKABOARD_KEYSTORE_PASSWORD:-}" ]; then
  echo "error: HALKABOARD_KEYSTORE_PASSWORD is not set; export it before building a release APK" >&2
  exit 1
fi
cd "$(dirname "$0")"

export JAVA_HOME="${JAVA_HOME:-$HOME/tools/jdk17}"
SDK="${ANDROID_HOME:-$HOME/Android/sdk}"
BT="$SDK/build-tools/34.0.0"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
KOTLINC="${KOTLINC:-$HOME/tools/kotlinc/bin/kotlinc}"
KOTLIN_LIB="$HOME/tools/kotlinc/lib"
export PATH="$JAVA_HOME/bin:$PATH"

bash build-rust.sh

rm -rf build/manual && mkdir -p build/manual/{res,gen,classes,dex}
# 1. resources
"$BT/aapt2" compile --dir app/src/main/res -o build/manual/res/res.zip
"$BT/aapt2" link -o build/manual/base.apk \
  -I "$ANDROID_JAR" \
  --manifest app/src/main/AndroidManifest.xml \
  --java build/manual/gen \
  --min-sdk-version 29 --target-sdk-version 34 \
  build/manual/res/res.zip
# 2. code (Kotlin + generated R.java)
find app/src/main/java build/manual/gen -name "*.kt" -o -name "*.java" > build/manual/sources.txt
"$KOTLINC" @build/manual/sources.txt \
  -classpath "$ANDROID_JAR" \
  -jvm-target 17 \
  -d build/manual/classes.jar
# 3. dex (app classes + kotlin stdlib)
"$BT/d8" --release --min-api 29 \
  --lib "$ANDROID_JAR" \
  --output build/manual/dex \
  build/manual/classes.jar "$KOTLIN_LIB/kotlin-stdlib.jar"
# 4. assemble apk: base + dex + native libs
cp build/manual/base.apk build/manual/unsigned.apk
cd build/manual
zip -q unsigned.apk -j dex/classes.dex
mkdir -p lib/arm64-v8a lib/armeabi-v7a
cp ../../app/src/main/jniLibs/arm64-v8a/libhalkaboard_core.so lib/arm64-v8a/
cp ../../app/src/main/jniLibs/armeabi-v7a/libhalkaboard_core.so lib/armeabi-v7a/
zip -q -0 unsigned.apk lib/arm64-v8a/libhalkaboard_core.so lib/armeabi-v7a/libhalkaboard_core.so
cd ../..
# 5. align + sign
"$BT/zipalign" -f 4 build/manual/unsigned.apk build/manual/aligned.apk
# Sign with ALL schemes (v1 JAR + v2 + v3): v3-only APKs fail to
# install ("the app wasn't installed") on some Realme/Android
# installer versions. Same keystore, so updates install over the
# existing app.
"$BT/apksigner" sign \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --ks halkaboard.keystore --ks-pass pass:$HALKABOARD_KEYSTORE_PASSWORD \
  --key-pass pass:$HALKABOARD_KEYSTORE_PASSWORD --ks-key-alias halkaboard \
  --out HalkaBoard.apk build/manual/aligned.apk
"$BT/apksigner" verify HalkaBoard.apk
ls -lh HalkaBoard.apk
