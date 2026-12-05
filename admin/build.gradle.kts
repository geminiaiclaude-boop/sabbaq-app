// The administration's app (owner, 2026-11-23): the admin panel over the shared code (:client), signed with the same
// key as the drivers' app and handed to the owner only (a CI artifact, never the public releases bucket).
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

@Suppress("UNCHECKED_CAST")
val setting = rootProject.extra["sabbaqSetting"] as (String) -> String?
val releaseStoreFile = setting("SABBAQ_KEYSTORE")?.takeIf { it.isNotBlank() }?.let { rootProject.file(it) }

android {
    namespace = "app.sabbaq.admin"
    compileSdk = 36
    // The sample replay and the profile gate live outside :core's jar (audit 23 A-09): the administration compiles
    // them here, the server's engine package and the repair tools from the same folder, the drivers' app never.
    sourceSets["main"].java.srcDir("../core/src/replay/kotlin")

    defaultConfig {
        applicationId = "app.sabbaq.admin"
        minSdk = 26
        targetSdk = 36
        versionCode = rootProject.extra["sabbaqVersionCode"] as Int
        versionName = rootProject.extra["sabbaqVersionName"] as String
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            releaseStoreFile?.let { storeFile = it }
            storePassword = setting("SABBAQ_KEYSTORE_PASSWORD")
            keyAlias = setting("SABBAQ_KEY_ALIAS")
            keyPassword = setting("SABBAQ_KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        // The shared code's BuildConfig (app.sabbaq.BuildConfig, :client) carries every setting.
        buildConfig = false
    }

    lint {
        // Only the administration's own code: the shared code is linted by :app against the manifest that declares the
        // permissions it uses (location, notifications, vibration), which this app does not need.
        checkDependencies = false
        abortOnError = true
        checkReleaseBuilds = true
        warningsAsErrors = false
    }

    packaging {
        resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1", "META-INF/*.kotlin_module")
        jniLibs.useLegacyPackaging = true
    }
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

apply(from = rootProject.file("gradle/sabbaq-release.gradle.kts"))

dependencies {
    implementation(project(":client"))
    // The idle lock's confirmation (audit 05 H-02): the supported prompt, fingerprint or the phone's own lock.
    implementation(libs.androidx.biometric)
    testImplementation(libs.junit)
    // The panel's own screens driven on the emulator, no server (Gemini 279 #95): AdminFlowTest.
    debugImplementation(libs.compose.ui.test.manifest)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
