
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.cctv.ipmanager"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.cctv.ipmanager"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "4.0-android"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}
