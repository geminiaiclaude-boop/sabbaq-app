// The code the drivers' app (:app) and the administration's app (:admin) share: screens, network, engine host,
// resources. A library, so neither app carries the other's own code (owner, 2026-11-23). The namespace stays
// app.sabbaq: every R and BuildConfig reference of the shared code keeps its meaning.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

@Suppress("UNCHECKED_CAST")
val setting = rootProject.extra["sabbaqSetting"] as (String) -> String?
@Suppress("UNCHECKED_CAST")
val buildConfigString = rootProject.extra["sabbaqBuildConfigString"] as (String) -> String

android {
    namespace = "app.sabbaq"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")

        buildConfigField("String", "SUPABASE_URL", buildConfigString(setting("SUPABASE_URL").orEmpty()))
        buildConfigField("String", "SUPABASE_ANON_KEY", buildConfigString(setting("SUPABASE_ANON_KEY").orEmpty()))
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", buildConfigString(setting("GOOGLE_WEB_CLIENT_ID").orEmpty()))
        // Instant notifications (FCM), initialised in code without the google-services plugin (PushSetup).
        for (key in listOf("FIREBASE_PROJECT_ID", "FIREBASE_SENDER_ID", "FIREBASE_APP_ID", "FIREBASE_API_KEY")) {
            buildConfigField("String", key, buildConfigString(setting(key).orEmpty()))
        }
        // SHA-256 of each genuine release certificate (public fingerprints, comma-separated). The app
        // refuses to tap under any other signature; debug builds skip the check (TamperInspector).
        buildConfigField("String", "ENGINE_CODE_PUBLIC_KEY", buildConfigString(setting("ENGINE_CODE_PUBLIC_KEY").orEmpty()))
        buildConfigField("String", "SIGNING_CERT_SHA256", buildConfigString(setting("SIGNING_CERT_SHA256").orEmpty().lowercase()))
        // A library has no version of its own: the apps' build identity, from the one stamp both apps carry.
        buildConfigField("int", "VERSION_CODE", (rootProject.extra["sabbaqVersionCode"] as Int).toString())
        buildConfigField("String", "VERSION_NAME", buildConfigString(rootProject.extra["sabbaqVersionName"] as String))
    }

    buildTypes {
        // The apps' debug builds name themselves «-debug» (versionNameSuffix); the shared code reports the same name.
        debug {
            buildConfigField("String", "VERSION_NAME", buildConfigString((rootProject.extra["sabbaqVersionName"] as String) + "-debug"))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Linted as part of :app (checkDependencies there), with the drivers' manifest and its permissions.
}

kotlin {
    jvmToolchain(17)
}

// Unit tests assert the Arabic wording of locale-aware helpers, so pin the test JVM to Arabic;
// a test that needs English sets the locale itself and restores it.
tasks.withType<Test>().configureEach {
    systemProperty("user.language", "ar")
    systemProperty("user.country", "SA")
}

dependencies {
    api(project(":core"))
    api(libs.kotlinx.coroutines.android)
    api(libs.kotlinx.serialization.json)
    api(libs.androidx.core.ktx)
    api(libs.androidx.appcompat)
    implementation(libs.androidx.javascriptengine)
    api(libs.androidx.activity.compose)
    api(libs.androidx.lifecycle.runtime.compose)
    api(platform(libs.compose.bom))
    api(libs.compose.ui)
    api(libs.compose.material3)
    api(libs.compose.material.icons)
    api(libs.okhttp)
    // Push is the drivers' app's alone (audit 05 I-01): the shared code compiles against the library and the drivers'
    // app ships it, so the administration app carries none of Firebase or its event transport.
    compileOnly(libs.firebase.messaging)
    testImplementation(libs.firebase.messaging)
    // Play Integrity is the drivers' app's alone (Gemini 279 #38), as push is: compiled against here, shipped by :app.
    compileOnly(libs.play.integrity)
    api(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    api(libs.googleid)
    implementation(libs.maplibre)
    testImplementation(libs.junit)
}
