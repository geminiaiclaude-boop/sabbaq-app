// The drivers' app: the shared code (:client) with the drivers' manifest, services and release checks. The
// administration has its own app (:admin, owner 2026-11-23); nothing of it is in this one.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

@Suppress("UNCHECKED_CAST")
val setting = rootProject.extra["sabbaqSetting"] as (String) -> String?
val keystorePath = setting("SABBAQ_KEYSTORE")
val releaseStoreFile = keystorePath
    ?.takeIf { it.isNotBlank() }
    ?.let { rootProject.file(it) }
// The build identity is stamped once for every module (root build.gradle.kts: buildVersionCode, buildStamp).
val configuredVersionCode = rootProject.extra["sabbaqVersionCode"] as Int
val configuredVersionName = rootProject.extra["sabbaqVersionName"] as String

android {
    // The shared code keeps app.sabbaq (its R and BuildConfig); this module needs a namespace of its own.
    namespace = "app.sabbaq.driver"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.sabbaq.driver"
        minSdk = 26
        targetSdk = 36
        versionCode = configuredVersionCode
        versionName = configuredVersionName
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
            // The map's native library ships for four CPU types; Saudi drivers' phones are ARM, so the
            // release keeps the two ARM ones (about 25 MB less). Debug builds keep x86_64 for the emulator.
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
        // The shared code (:client) is linted here, against the drivers' manifest it really runs with.
        checkDependencies = true
        abortOnError = true
        checkReleaseBuilds = true
        warningsAsErrors = false
    }

    packaging {
        resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1", "META-INF/*.kotlin_module")
        // Native libraries (the map's, 26.7 MB for two CPU types) are stored compressed: the
        // APK drops from about 33.6 MB to about 16 MB per download, and Android extracts only the
        // phone's own CPU type at install, so space on the phone stays about the same.
        jniLibs.useLegacyPackaging = true
    }
}

kotlin {
    jvmToolchain(17)
}


// The release checks every signed app of Sabbaq passes (the drivers' and the administration's).
apply(from = rootProject.file("gradle/sabbaq-release.gradle.kts"))

dependencies {
    implementation(project(":client"))
    // The shared code's PushSetup compiles against it; only this app ships it (audit 05 I-01).
    implementation(libs.firebase.messaging)
    // The shared code's IntegrityAttestor compiles against it; only this app ships it (Gemini 279 #38).
    implementation(libs.play.integrity)
    implementation(libs.androidx.profileinstaller)
    debugImplementation(libs.compose.ui.test.manifest)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
