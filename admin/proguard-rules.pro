# The administration app: the same release hardening as the drivers' app (app/proguard-rules.pro), with its dictionaries.
# The shared code's keep rules (serialization, the network library's warnings) come from client/consumer-rules.pro,
# which the build applies to every app that ships :client (audit 07 N-05: they were copied here word for word).

# The shared code's PushSetup compiles against the push library, which only the drivers' app ships (audit 05 I-01);
# nothing here reaches it, so R8 drops it and its missing parents are not an error.
-dontwarn com.google.firebase.**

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
# Line numbers for crash reports, file names hidden (audit 18 H3): every class reads «SourceFile».
-renamesourcefileattribute SourceFile
# The readers run here only in the sample replay; the drivers' service and its remote engine do not run in this app.
-keepnames class app.sabbaq.core.engine.** { *; }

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
# (admin/), so the drivers' pools are named ../app/. R8 draws unique names from each pool and generates its own once a pool is exhausted, so
# the app is fully named regardless; serialized classes kept above are untouched. Marginal on its
# own against a determined attacker, by design: the real protection stays server-side.
-classobfuscationdictionary ../app/class-dictionary.txt
-obfuscationdictionary ../app/obfuscation-dictionary.txt
