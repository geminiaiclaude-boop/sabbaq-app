pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "Sabbaq"
// :client is the code both apps share; :app is the drivers' app, :admin the administration's (owner, 2026-11-23).
include(":core", ":client", ":app", ":admin")
