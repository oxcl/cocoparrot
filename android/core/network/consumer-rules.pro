# Ktor and OkHttp reference JVM-only / optional classes that don't exist on Android.
-dontwarn java.lang.management.**
-dontwarn org.slf4j.**
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn io.ktor.utils.io.jvm.nio.**

# kotlinx.serialization: keep the generated serializers of every Coco model (apps and core).
-keepattributes *Annotation*, InnerClasses, Signature
-dontnote kotlinx.serialization.**
-keepclassmembers @kotlinx.serialization.Serializable class app.coco.** {
    *** Companion;
    *** INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class app.coco.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-if @kotlinx.serialization.Serializable class app.coco.**
-keepclassmembers class app.coco.<1>$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}
