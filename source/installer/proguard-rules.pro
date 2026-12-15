# The ADB library, Conscrypt and BouncyCastle use reflection and JNI: keep them whole.
-keep class io.github.muntashirakon.** { *; }
-keep class org.conscrypt.** { *; }
-keep class org.bouncycastle.** { *; }
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn io.github.muntashirakon.**
-dontwarn javax.naming.**
-dontwarn sun.security.**
-dontwarn com.android.org.conscrypt.**
-dontwarn org.apache.harmony.xnet.provider.jsse.**

# The companion page talks to CompanionActivity through @JavascriptInterface methods.
-keepclassmembers class * { @android.webkit.JavascriptInterface <methods>; }
