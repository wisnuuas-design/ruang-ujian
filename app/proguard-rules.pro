# ProGuard / R8 rules for Ruang Ujian

# Preserve source line numbers for readable crash stack traces
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# WebView, WebChromeClient, WebViewClient, and JavaScript bridges
-keepclassmembers class * extends android.webkit.WebViewClient {
    <methods>;
}
-keepclassmembers class * extends android.webkit.WebChromeClient {
    <methods>;
}
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-dontwarn android.webkit.**

# ViewBinding safety rules
-keepclassmembers class * implements androidx.viewbinding.ViewBinding {
    public static *** inflate(...);
    public static *** bind(...);
}

# Preserve BuildConfig and FileProvider
-keep class com.ruangujianv2.vmkazp.BuildConfig { *; }
-keep class androidx.core.content.FileProvider { *; }

# Keep OS version-guarded Telephony callbacks
-keepclassmembers class * extends android.telephony.TelephonyCallback {
    <methods>;
}
-keepclassmembers class * extends android.telephony.PhoneStateListener {
    <methods>;
}
