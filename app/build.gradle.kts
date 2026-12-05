plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.holoassistant"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.example.holoassistant"
        minSdk = 26
        targetSdk = 35
        versionCode = 10
        versionName = "0.6.4"
    }
}

dependencies {
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.18.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
}
