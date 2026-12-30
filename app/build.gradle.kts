plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "de.nokyc.checker"
    compileSdk = 34

    defaultConfig {
        applicationId = "de.nokyc.checker"
        minSdk = 26
        // 34: Ab Zielversion 35 gelten Zeitgrenzen und Randregeln, die hier nichts bringen.
        targetSdk = 34
        versionCode = 2
        versionName = "1.0.1"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    signingConfigs {
        val store = System.getenv("KEYSTORE")
        if (!store.isNullOrEmpty()) create("release") {
            storeFile = file(store)
            storePassword = System.getenv("KEY_PASS")
            keyAlias = "nokyc"
            keyPassword = System.getenv("KEY_PASS")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    kotlinOptions { jvmTarget = "1.8" }
    packaging { jniLibs { useLegacyPackaging = true } }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
