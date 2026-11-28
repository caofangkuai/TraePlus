-keepattributes JavascriptInterface
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.cfks.traeplus.WebBridge { *; }
-dontwarn org.json.**
