import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    `maven-publish`
}

description = "Video views that play the videos of haptic files in sync with their haptics on Android"

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_11
    }
}

android {
    namespace = "io.hapticlabs.engine.video"
    // Like the engine's
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        minSdk = 24
        aarMetadata {
            minCompileSdk = 36
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    publishing {
        singleVariant("release") {
            withSourcesJar()
            withJavadocJar()
        }
    }
}

// The engine's test media, such as a video
extensions.configure<com.android.build.api.dsl.LibraryExtension> {
    sourceSets.getByName("androidTest").assets.directories.add(rootProject.file("src/androidTest/assets").path)
}

// The root project adds what both publications share
publishing {
    publications {
        register<MavenPublication>("release") {
            pom {
                name = "Hapticlabs haptics engine video"
                description = project.description
            }

            afterEvaluate {
                from(components["release"])
            }
        }
    }
}

dependencies {
    // Its views play along with the engine's PlaybackStart
    api(rootProject)
    implementation(libs.androidx.media3.exoplayer)
    testImplementation(libs.junit)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
