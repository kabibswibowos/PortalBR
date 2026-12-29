plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.belgindo.portal"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.belgindo.portal"
        minSdk = 26
        targetSdk = 35
        versionCode = 56
        versionName = "1.4.46"
        fun buildConfigString(name: String, fallback: String = ""): String {
            // Env var (GitHub secret) menang; jika kosong, pakai nilai bawaan dari google-services.json
            val value = System.getenv(name).orEmpty().ifBlank { fallback }
            return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        }
        // Identitas Firebase untuk package com.belgindo.portal (project absensi-cc4d3)
        buildConfigField("String", "FCM_API_KEY", buildConfigString("BELGINDO_FCM_API_KEY", "AIzaSyDUHZWUF4vLfe10YAToq0jU0p8n544vuik"))
        buildConfigField("String", "FCM_APP_ID", buildConfigString("BELGINDO_FCM_APP_ID", "1:892028468317:android:4a90812509bb1a4d8461b4"))
        buildConfigField("String", "FCM_PROJECT_ID", buildConfigString("BELGINDO_FCM_PROJECT_ID", "absensi-cc4d3"))
        buildConfigField("String", "FCM_SENDER_ID", buildConfigString("BELGINDO_FCM_SENDER_ID", "892028468317"))
    }

    val ksFile = System.getenv("KEYSTORE_FILE")

    if (ksFile != null) {
        signingConfigs {
            create("release") {
                storeFile = file(ksFile)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = "absensi"
                keyPassword = System.getenv("KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            if (ksFile != null) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        noCompress += "tflite"
    }
}

dependencies {
    // AndroidX Security: MasterKey dan EncryptedSharedPreferences (Credential.kt)
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    // Firebase Cloud Messaging (Firebase hanya sebagai kanal push)
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-messaging")

    // Appwrite
    implementation("io.appwrite:sdk-for-android:11.4.0")
    implementation("androidx.browser:browser:1.8.0")

    // Google Credentials
    implementation("androidx.credentials:credentials:1.5.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.5.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")

    // Jetpack Compose
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-common:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")

    // CameraX
    val camerax = "1.3.4"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.concurrent:concurrent-futures-ktx:1.2.0")
    implementation("com.google.guava:guava:33.3.1-android")
    implementation("androidx.camera:camera-view:$camerax")

    // ML Kit
    implementation("com.google.mlkit:face-detection:16.1.7")
    implementation("com.google.mlkit:text-recognition:16.0.1")

    // TensorFlow Lite
    implementation("org.tensorflow:tensorflow-lite:2.16.1")

    // Location
    implementation("com.google.android.gms:play-services-location:21.3.0")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")

    // Networking
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // QR / Barcode
    implementation("com.google.zxing:core:3.5.3")

    // Image loading
    implementation("io.coil-kt:coil-compose:2.7.0")
}
