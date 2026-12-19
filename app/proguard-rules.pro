# Keep line numbers for crash debugging
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Keep JavaScript interface annotations and all WebBridge callbacks
-keepattributes JavascriptInterface
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclassmembers class com.example.WebBridge {
    public *;
}
-keepclassmembers class com.example.WebBridge$* {
    public *;
}

# Keep MediaPlaybackService and MediaButtonReceiver
-keep class com.example.MediaPlaybackService { *; }
-keep class androidx.media.session.MediaButtonReceiver { *; }

# Keep SwipeRefreshLayout reflection hooks
-keep class androidx.swiperefreshlayout.widget.SwipeRefreshLayout { *; }

# Ignore harmless warnings from webkit/media support classes
-dontwarn android.webkit.**
-dontwarn androidx.media.**
