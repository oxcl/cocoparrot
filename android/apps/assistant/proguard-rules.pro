# Keep rules for kotlinx.serialization, Ktor and OkHttp come with the core modules (consumer-rules.pro in
# core/network). App models live under app.coco.** and are covered there.

# Vosk calls its native code through JNA, which looks classes and fields up by name.
-keep class com.sun.jna.** { *; }
-keep class * extends com.sun.jna.** { *; }
-keep class org.vosk.** { *; }
-dontwarn java.awt.**

# Keep line numbers so crash stack traces are readable.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
