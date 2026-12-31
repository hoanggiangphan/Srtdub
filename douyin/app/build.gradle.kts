plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.example.douyintm"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.example.douyintm"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
        ndk { abiFilters += "arm64-v8a" }
    }
    // Khóa ký cố định (nếu có) để bản mới cài đè được bản cũ
    val fixedKey = file("ci.keystore")
    if (fixedKey.exists()) signingConfigs.getByName("debug") {
        storeFile = fixedKey
        storePassword = "android"
        keyAlias = "androiddebugkey"
        keyPassword = "android"
    }
    // Thư viện nhận dạng kèm cả bản cho chip khác, chỉ giữ arm64
    packaging { jniLibs { excludes += listOf("lib/x86/**", "lib/x86_64/**", "lib/armeabi-v7a/**") } }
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
    // Nhận dạng tiếng Trung trên máy (CI tải file này về)
    implementation(files("libs/sherpa-onnx.aar"))
}
