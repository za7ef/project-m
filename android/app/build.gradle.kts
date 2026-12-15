// Copyright © 2026 za7ef
// Dependencies: Google (AndroidX, Compose) and JetBrains (Kotlin) libraries only, all Apache-2.0.
// No Firebase, no Google Play Services, no third-party code.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Set by CI at build time (versions are bumped only when building).
val appVersionName = System.getenv("PM_VERSION_NAME") ?: "1.0"
val appVersionCode = (System.getenv("PM_VERSION_CODE") ?: "1").toInt()

android {
    namespace = "io.github.za7ef.projectm"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.za7ef.projectm"
        minSdk = 29
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
    }

    signingConfigs {
        create("release") {
            val ks = System.getenv("PM_KEYSTORE_FILE")
            if (ks != null) {
                storeFile = file(ks)
                storePassword = System.getenv("PM_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("PM_KEY_ALIAS")
                keyPassword = System.getenv("PM_KEY_PASSWORD")
            }
        }
    }

    // 1.9.18: "github" = GitHub releases with the in-app updater; "store" = AppGallery build without it
    // (stores forbid apps that download/install APKs). Same package and signing key.
    flavorDimensions += "dist"
    productFlavors {
        create("github") { dimension = "dist"; buildConfigField("boolean", "STORE", "false") }
        create("store") { dimension = "dist"; buildConfigField("boolean", "STORE", "true") }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (System.getenv("PM_KEYSTORE_FILE") != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    packaging { resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" } }
    lint { abortOnError = false; checkReleaseBuilds = true }
    dependenciesInfo { includeInApk = false; includeInBundle = false }
}

dependencies {
    val bom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(bom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    // 1.7.7 in-app camera: Jetpack CameraX (AndroidX)
    implementation("androidx.camera:camera-core:1.4.1")
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
    implementation("androidx.camera:camera-video:1.4.1")
    implementation("androidx.camera:camera-view:1.4.1")
    // 1.9: filters, text, stickers and drawing burned into videos: Jetpack Media3 Transformer (AndroidX, Apache-2.0)
    implementation("androidx.media3:media3-transformer:1.5.1")
    implementation("androidx.media3:media3-effect:1.5.1")
    implementation("androidx.media3:media3-common:1.5.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    // 1.9.14: on-device translation + language detection (models downloaded once, text never leaves the phone)
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("com.google.mlkit:language-id:17.0.6")

    testImplementation("junit:junit:4.13.2")
}
