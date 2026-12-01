# What the shared code needs kept in any app that ships it (:app and :admin apply these on top of their own rules).
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-dontnote kotlinx.serialization.**

# A serializable class keeps its companion and serializer (the plugin looks them up); no other class of ours needs
# its companion kept by name (audit 24 M-04: «app.sabbaq.**» kept every companion in both apps).
-keepclassmembers @kotlinx.serialization.Serializable class ** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class **$$serializer { *; }
-keep,includedescriptorclasses class app.sabbaq.**$$serializer { *; }

-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
