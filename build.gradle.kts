import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jreleaser.model.Active

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    `maven-publish`
    alias(libs.plugins.jreleaser)
}

description = "The engine that plays haptics with linked media on Android, for players of haptic file formats"

val repositoryPath = "github.com/HapticlabsIO/android-haptics-engine"
val stagingRepository = layout.buildDirectory.dir("staging-deploy")

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_11
    }
}

android {
    namespace = "io.hapticlabs.engine"
    // Like hapticlabsplayer-core's
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        minSdk = 24
        aarMetadata {
            // hapticlabsplayer-core's, whose HapticCapabilities is part of the public API, rather than
            // the compileSdk, so that apps don't have to compile against 37.2
            minCompileSdk = 36
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    publishing {
        singleVariant("release") {
            withSourcesJar()
            withJavadocJar()
        }
    }
}

publishing {
    publications {
        register<MavenPublication>("release") {
            pom {
                name = "Hapticlabs haptics engine"
                description = project.description
            }

            afterEvaluate {
                from(components["release"])
            }
        }
    }
}

// What the publications of the engine and its video views share, staged together for the Maven
// Central deploy
allprojects {
    plugins.withId("maven-publish") {
        extensions.configure<PublishingExtension> {
            publications.withType<MavenPublication>().configureEach {
                pom {
                    url = "https://$repositoryPath"
                    inceptionYear = "2026"
                    licenses {
                        license {
                            name = "MIT License"
                            url = "https://$repositoryPath/blob/main/LICENSE.txt"
                        }
                    }
                    developers {
                        developer {
                            id = "robot-controller"
                            name = "Michi"
                        }
                    }
                    scm {
                        connection = "scm:git:git://$repositoryPath.git"
                        developerConnection = "scm:git:git://$repositoryPath.git"
                        url = "https://$repositoryPath"
                    }
                }
            }

            repositories {
                maven {
                    url = stagingRepository.get().asFile.toURI()
                }
            }
        }
    }
}

jreleaser {
    project {
        copyright = "Copyright (c) 2026 Hapticlabs GmbH"
    }
    signing {
        active = Active.ALWAYS
        armored = true
    }
    deploy {
        maven {
            mavenCentral.create("sonatype") {
                active = Active.ALWAYS
                url = "https://central.sonatype.com/api/v1/publisher"
                stagingRepository(stagingRepository.get().toString())
                setAuthorization("Basic")
                namespace = "io.hapticlabs"
                applyMavenCentralRules = false
                sign = true
                checksums = true
                sourceJar = true
                javadocJar = true
                retryDelay = 60
            }
        }
    }
}

dependencies {
    // HapticPlayer exposes hapticlabsplayer-core's HapticCapabilities
    api(libs.hapticlabsplayer.core)
    implementation(libs.androidx.annotation)
    testImplementation(libs.junit)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
