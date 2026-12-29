# Keep rules for kotlinx.serialization, Ktor and OkHttp come with the core modules (consumer-rules.pro in
# core/network). App models live under app.coco.** and are covered there.

# WebRTC's native code calls its Java classes by name.
-keep class org.webrtc.** { *; }
-keep class org.jni_zero.** { *; }
-dontwarn org.jni_zero.JniZeroJni

# So does ONNX Runtime's.
-keep class ai.onnxruntime.** { *; }

# Keep line numbers so crash stack traces are readable.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
