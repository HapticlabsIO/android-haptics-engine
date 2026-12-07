pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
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

// Also the Maven artifactId
rootProject.name = "haptics-engine"

// To build against a local hapticlabsplayer-core instead of the published one, set the Gradle
// property hapticlabsAndroidPackageDir to a checkout of the HapticlabsAndroidPackage repository,
// whose hapticlabsplayer-core submodule Gradle then substitutes io.hapticlabs:hapticlabsplayer-core
// with. Builds including this one, such as the players', choose the core themselves
val hapticlabsAndroidPackageDir = providers.gradleProperty("hapticlabsAndroidPackageDir").orNull
if (hapticlabsAndroidPackageDir != null && gradle.parent == null) {
    includeBuild("$hapticlabsAndroidPackageDir/hapticlabsplayer-core")
}

// The video views, published apart from the engine as io.hapticlabs:haptics-engine-video, so that
// apps that show no video don't get Media3
include(":haptics-engine-video")
project(":haptics-engine-video").projectDir = file("video")
