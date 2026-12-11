# Keep kotlinx.serialization generated serializers
-keepattributes *Annotation*
-keep class * implements io.hyeok.openlens.core.auth.TicketProviderFactory { *; }, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class io.hyeok.openlens.**$$serializer { *; }
-keepclassmembers class io.hyeok.openlens.** {
    *** Companion;
}
-keepclasseswithmembers class io.hyeok.openlens.** {
    kotlinx.serialization.KSerializer serializer(...);
}
