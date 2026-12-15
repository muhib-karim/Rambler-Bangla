rootProject.name = "rambler-bangla"

dependencyResolutionManagement {
    repositories {
        google()
        // Google's Maven Central mirror is more reliable from CI than repo1.maven.org,
        // which occasionally rate-limits shared GitHub runners with HTTP 429.
        maven("https://maven-central.storage-download.googleapis.com/maven2")
        mavenCentral()
    }
}

pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        maven {
            name = "GitHubPackages"
            url = uri("https://maven.pkg.github.com/MorpheApp/registry")
            credentials {
                username = providers.gradleProperty("gpr.user").orNull ?: System.getenv("GITHUB_ACTOR")
                password = providers.gradleProperty("gpr.key").orNull ?: System.getenv("GITHUB_TOKEN")
            }
        }
        maven { url = uri("https://jitpack.io") }
        maven("https://maven-central.storage-download.googleapis.com/maven2")
    }
}

plugins {
    id("app.morphe.patches") version "2.1.2"
}
