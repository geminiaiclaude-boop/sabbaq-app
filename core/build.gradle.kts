plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(17)
    // The engine (src/main) runs on the phone and as the remote engine; the phone's platform half lives in src/jvm,
    // the interpreter's in src/js (scripts/engine_js/compile_js.sh).
    sourceSets["main"].kotlin.srcDir("src/jvm/kotlin")
    // The sample replay and the profile gate (src/replay) are the administration's, the server's and the repair
    // tools': never in this module's jar, so never in the drivers' app (audit 23 A-09). Its tests read them here.
    sourceSets["test"].kotlin.srcDir("src/replay/kotlin")
}

dependencies {
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}
