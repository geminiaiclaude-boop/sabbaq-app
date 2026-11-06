-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-dontnote kotlinx.serialization.**

-keepclassmembers @kotlinx.serialization.Serializable class ** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class **$$serializer { *; }
-keep,includedescriptorclasses class app.sabbaq.**$$serializer { *; }
-keepclassmembers class app.sabbaq.** {
    *** Companion;
}

-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# --- Reverse-engineering resistance (owner, 2026-11-06) ---
# Let R8 rename past access modifiers and flatten the package tree, so the decompiled result keeps
# no readable package or member layout. R8 full mode (gradle.properties) does the heavy renaming.
-allowaccessmodification
-repackageclasses

# Drop every android.util.Log call from the release: no log statements survive to narrate the code,
# and nothing the app logs can leak on a shipped build. These methods have no side effects to keep.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
    public static int wtf(...);
}
