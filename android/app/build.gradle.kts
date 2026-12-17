plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("app.cash.paparazzi")
}

android {
    namespace = "app.azaan"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.azaan.player"
        minSdk = 26
        targetSdk = 36
        versionCode = 27
        versionName = "1.12.3"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        externalNativeBuild { cmake { arguments += listOf("-DCMAKE_BUILD_TYPE=Release", "-DANDROID_STL=c++_static") } }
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
    buildFeatures { buildConfig = true }
    flavorDimensions += "store"
    productFlavors {
        // "direct": the APK shared from GitHub, which checks for updates itself.
        create("direct") { dimension = "store"; isDefault = true; buildConfigField("boolean", "SELF_UPDATE", "true") }
        // "play": the Google Play build; Play handles updates.
        create("play") { dimension = "store"; buildConfigField("boolean", "SELF_UPDATE", "false") }
    }
    ndkVersion = "27.2.12479018"
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-session:1.4.1")
    testImplementation("junit:junit:4.13.2")
}
