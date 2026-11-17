plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(17)
    // The engine (src/main) runs on the phone and as the remote engine; the phone's platform half lives in src/jvm,
    // the interpreter's in src/js (scripts/engine_js/compile_js.sh).
    sourceSets["main"].kotlin.srcDir("src/jvm/kotlin")
}

dependencies {
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}
