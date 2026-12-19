# HalkaBoard R8 keep rules. Used by the manual build-apk.sh pipeline
# (standalone R8) and by the Gradle release build (minifyEnabled).
#
# Standalone R8 does not read AndroidManifest.xml, so every class the
# framework instantiates by name from the manifest is kept explicitly,
# with all members: lifecycle/IME callbacks are invoked through the
# framework, not from app code, so tree-shaking must not drop or
# rename them.
-keep class com.nakib.halkaboard.MainActivity { *; }
-keep class com.nakib.halkaboard.VoiceInputActivity { *; }
-keep class com.nakib.halkaboard.UpdateActivity { *; }
-keep class com.nakib.halkaboard.UpdateReceiver { *; }
-keep class com.nakib.halkaboard.UpdateDownloadService { *; }
-keep class com.nakib.halkaboard.HalkaImeService { *; }

# JNI bridge: the Rust core exports
# Java_com_nakib_halkaboard_RustCore_<method>, so the class name and
# the native method names must survive obfuscation unchanged.
-keep class com.nakib.halkaboard.RustCore { *; }
-keepclassmembers class com.nakib.halkaboard.RustCore {
    native <methods>;
}

# Kotlin/JetBrains nullability annotations are compile-time only and
# are not on the runtime classpath; standalone R8 otherwise fails
# with "Missing class org.jetbrains.annotations.NotNull".
-dontwarn org.jetbrains.annotations.**

# Everything else (KeyboardView, Settings, EmojiData, Icons, the
# Kotlin stdlib) is reached only from the entry points above and is
# shrunk/obfuscated freely. The app uses no reflection, no
# serialization and no Class.forName, so no further keeps are needed.
