# R8 rules for release builds. The Android Gradle plugin's
# proguard-android-optimize.txt and each library's consumer rules cover the
# rest; only what the app itself needs goes here.

# Crash reports (#326): keep file names and line numbers so Crashlytics can
# show where a crash happened once the mapping file is applied, and keep
# exception class names so issues are told apart.
-keepattributes SourceFile,LineNumberTable
-keep public class * extends java.lang.Exception
