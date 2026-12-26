# Preserve Xposed / Vector entry point and all hook classes under R8
-keep class com.th1056.privacyguard.xposed.** { *; }
-dontwarn de.robv.android.xposed.**
