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

# Null checks carry each parameter's source name as a string; dropping them removes those names.
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkNotNullParameter(...);
    public static void checkParameterIsNotNull(...);
    public static void checkNotNullExpressionValue(...);
    public static void checkExpressionValueIsNotNull(...);
    public static void checkReturnedValueIsNotNull(...);
    public static void checkFieldIsNotNull(...);
}

# Line numbers stay so a crash can be located with the build's mapping file; source names do not.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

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

# Rename with a pool of look-alike identifiers (I/l/O/o/0/1) instead of short sequential names,
# so the decompiled result reads as visually confusable noise. Paths resolve next to this file
# (app/). R8 draws unique names from each pool and generates its own once a pool is exhausted, so
# the app is fully named regardless; serialized classes kept above are untouched. Marginal on its
# own against a determined attacker, by design: the real protection stays server-side.
-classobfuscationdictionary class-dictionary.txt
-obfuscationdictionary obfuscation-dictionary.txt
