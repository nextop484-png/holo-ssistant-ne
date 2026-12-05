plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.holoassistant"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.example.holoassistant.next"
        minSdk = 26
        targetSdk = 35
        versionCode = 12
        versionName = "0.6.6"
    }
    signingConfigs {
        create("stableDebug") {
            storeFile = rootProject.file("holo-debug.keystore")
            storePassword = "HoloDebugOnly-2026"
            keyAlias = "holo-debug"
            keyPassword = "HoloDebugOnly-2026"
        }
    }
    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("stableDebug")
        }
    }
}

dependencies {
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.18.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
}
