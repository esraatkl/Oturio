plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.oturmayeri.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.oturmayeri.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Kendi imza anahtarın yoksa release APK de debug anahtarıyla imzalanır (telefona kurulabilir).
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    // Model dosyası sıkıştırılmamalı (belleğe doğrudan eşlenir)
    androidResources {
        noCompress += "tflite"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        buildConfig = false
    }
}

dependencies {
    val camerax = "1.4.1"
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    // LiteRT (eski adıyla TensorFlow Lite) - Interpreter API
    implementation("com.google.ai.edge.litert:litert:1.4.0")
}
