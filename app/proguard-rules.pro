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

# JNI bindings resolve by Java_<class>_<method> symbol name and there is no
# RegisterNatives. The stock proguard-android-optimize.txt already keeps native
# method names via -keepclasseswithmembernames (see configuration.txt).

# Created from C++ with FindClass + GetMethodID("<init>", ...) in
# app/native/jni/src/language_detect.cc.
-keep class app.versta.translate.bridge.utils.LanguageDetectResult {
    <init>(java.lang.String, boolean, int);
}

# Created from C++ with FindClass + GetMethodID("<init>", ...) in
# app/native/jni/src/whisper.cc (getMetrics).
-keep class app.versta.translate.core.entity.SpeechRecognitionMetrics {
    <init>(long,long,long,double,double,double,long,long,long,int,int,long,int,boolean,float,float,float,int,int,int);
}

# Created from C++ with FindClass + GetMethodID("<init>", ...) in
# app/native/jni/src/ocr/engine.cc (marshalLines).
-keep class app.versta.translate.core.entity.OcrDetectedLine {
    <init>(float[],java.lang.String,float,int,int,boolean,int,byte[],int,int,float[]);
}

# Resolved by name via GetObjectClass + GetMethodID in whisper.cc
# (setCallback); keep the callback name on every implementer.
-keepclassmembers class * implements app.versta.translate.bridge.whisper.WhisperSegmentCallback {
    void onSegment(java.lang.String,long,long,int[]);
}