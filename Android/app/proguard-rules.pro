# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

# Fresco creates these by reflection (Class.forName + constructor). Without these rules R8
# strips the constructors and animated WebP stickers show only their first frame in release.
-keep class com.facebook.animated.webp.WebPImageDecoder {
    public <init>(...);
}
-keep class com.facebook.fresco.animation.factory.AnimatedFactoryV2Impl {
    public <init>(...);
}
