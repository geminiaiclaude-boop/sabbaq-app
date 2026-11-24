# The administration app: the same release hardening as the drivers' app (app/proguard-rules.pro), with its dictionaries.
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

# Line numbers and file names stay: an engine error reported from a driver's phone names its file and line
# (ErrorWhere) with no mapping file, which CI does not keep (owner 2026-11-17: the fix is remote, and this build is the
# last update). The engine's classes keep their names for the same reason; the engine itself is published as readable
# JavaScript (docs/REMOTE_ENGINE_CODE.md), so renaming it here would hide nothing.
-keepattributes SourceFile,LineNumberTable
-keepnames class app.sabbaq.core.engine.** { *; }
-keepnames class app.sabbaq.service.engine.** { *; }
-keepnames class app.sabbaq.service.SabbaqA11yService { *; }
-keepnames class app.sabbaq.fleet.RemoteEngine* { *; }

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
-classobfuscationdictionary ../app/class-dictionary.txt
-obfuscationdictionary ../app/obfuscation-dictionary.txt
