# Keep the JavaScript bridge methods reachable from WebView.
-keepclassmembers class com.kimseungbin.invoicemaker.MainActivity$Bridge {
    public *;
}
-keepattributes JavascriptInterface
