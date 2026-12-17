plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("app.cash.paparazzi")
}

android {
    namespace = "app.azaan"
    compileSdk = 34
    defaultConfig {
        applicationId = "app.azaan.player"
        minSdk = 26
        targetSdk = 34
        versionCode = 13
        versionName = "1.8.2"
    }
    signingConfigs {
        create("release") {
            // Keystore is kept out of git (see README). Falls back to the debug key when absent.
            val ks = rootProject.file("azaan.keystore")
            if (ks.exists()) {
                storeFile = ks
                storePassword = System.getenv("AZAAN_KS_PASS") ?: "azaan-local"
                keyAlias = "azaan"
                keyPassword = System.getenv("AZAAN_KS_PASS") ?: "azaan-local"
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = if (rootProject.file("azaan.keystore").exists())
                signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    testImplementation("junit:junit:4.13.2")
}
