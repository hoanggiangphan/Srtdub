plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// FFmpegKit: nếu có file .aar trong app/libs thì dùng file đó, nếu không thì tải từ Maven Central.
val localAars = fileTree("libs") { include("*.aar") }

android {
    namespace = "com.example.srtdub"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.srtdub"
        minSdk = 26
        targetSdk = 35
        versionCode = 10
        versionName = "1.9"
        // Chỉ máy 64-bit ARM: thư viện phát âm offline được build cho ABI này.
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    // Khóa ký cố định (nếu GitHub Actions cung cấp) để bản mới cài đè được bản cũ.
    val fixedKey = file("ci.keystore")
    if (fixedKey.exists()) signingConfigs.getByName("debug") {
        storeFile = fixedKey
        storePassword = "android"
        keyAlias = "androiddebugkey"
        keyPassword = "android"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Fork cộng đồng của FFmpegKit, bản "audio" có libmp3lame (LGPL-3.0).
    if (localAars.isEmpty) {
        implementation("dev.ffmpegkit-maintained:ffmpeg-kit-audio:8.1.9")
    } else {
        implementation(localAars)
    }
    implementation("com.arthenica:smart-exception-java:0.2.1")

    // Giọng offline VieNeu
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    implementation("net.java.dev.jna:jna:5.17.0@aar")
}
