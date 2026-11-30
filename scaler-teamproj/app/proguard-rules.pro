# Keep kotlinx.serialization classes
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.azaad.app.**$$serializer { *; }
-keepclassmembers class com.azaad.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.azaad.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}
