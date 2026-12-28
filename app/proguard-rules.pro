# Keep JavascriptInterface callbacks used by WebView
-keepclassmembers class com.douyin.linkexporter.MainActivity$DouyinJsBridge {
    @android.webkit.JavascriptInterface <methods>;
}
