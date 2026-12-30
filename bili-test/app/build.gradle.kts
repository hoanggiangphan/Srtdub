plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.example.bilitm"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.example.bilitm"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "0.2"
        ndk { abiFilters += "arm64-v8a" }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    // Dùng chung mã giọng đọc, đọc .srt, cài đặt và Gemini với app chính
    sourceSets.getByName("main").java.srcDirs(
        listOf("core", "data", "offline").map { "../../app/src/main/java/com/example/srtdub/$it" },
    )
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("dev.ffmpegkit-maintained:ffmpeg-kit-audio:8.1.9")
    implementation("com.arthenica:smart-exception-java:0.2.1")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    implementation("net.java.dev.jna:jna:5.17.0@aar")
    implementation("com.google.mlkit:translate:17.0.3")
}
