# Keep Xposed entry point, hook targets, and JNI bridge
-keep class com.skynet.capture.xposed.** { *; }
-dontwarn de.robv.android.xposed.**

# Keep Kotlinx Serialization data models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.skynet.capture.data.model.**$$serializer { *; }
-keepclassmembers class com.skynet.capture.data.model.** {
    *** Companion;
}
-keep,includedescriptorclasses class com.skynet.capture.core.FilterPreset$$serializer { *; }
-keepclassmembers class com.skynet.capture.core.FilterPreset {
    *** Companion;
}
