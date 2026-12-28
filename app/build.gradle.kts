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
        versionCode = 1
        versionName = "1.0"
        // Fork FFmpegKit chỉ phát hành 2 ABI này (máy 32-bit không chạy được).
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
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
}
