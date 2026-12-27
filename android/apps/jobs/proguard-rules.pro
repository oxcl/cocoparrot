# Keep rules for kotlinx.serialization, Ktor and OkHttp come with the core modules (consumer-rules.pro in
# core/network). App models live under app.coco.** and are covered there.

# Keep line numbers so crash stack traces are readable.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
