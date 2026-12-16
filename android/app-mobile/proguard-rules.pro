# Kotlinx Serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class app.pana.**$$serializer { *; }
-keepclassmembers class app.pana.** {
    *** Companion;
}
-keepclasseswithmembers class app.pana.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# OkHttp & Coil
-dontwarn okhttp3.**
-dontwarn okio.**
