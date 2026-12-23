# Preserve LSPosed / Vector Xposed hook entrypoint referenced by assets/xposed_init
-keep class com.likhon.brokenphone.xposed.BrokenPhoneHook { *; }
-keep class com.likhon.brokenphone.xposed.** { *; }
-dontwarn de.robv.android.xposed.**

# Preserve Concentus Opus native/Java encoder classes
-keep class io.github.jaredmdobson.concentus.** { *; }
-dontwarn io.github.jaredmdobson.concentus.**

# Preserve ZXing QR decoder internals
-keep class com.google.zxing.** { *; }
-dontwarn com.google.zxing.**
