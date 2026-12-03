# Keep Kotlinx Serialization generated serializers (R8 full-mode safe)
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep,includedescriptorclasses class nl.radioknop.auto.**$$serializer { *; }
-keepclassmembers class nl.radioknop.auto.** {
    *** Companion;
}
-keepclasseswithmembers class nl.radioknop.auto.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class nl.radioknop.auto.domain.Station { *; }
-keep class nl.radioknop.auto.data.CachedCatalogPayload { *; }

# Keep Android Auto / Media3 manifest components
-keep class nl.radioknop.auto.RadioknopApplication { *; }
-keep class nl.radioknop.auto.playback.RadioknopMediaLibraryService { *; }
-keep class nl.radioknop.auto.playback.ArtworkContentProvider { *; }
