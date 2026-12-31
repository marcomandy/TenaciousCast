plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.tenaciouscast.testlab"
    compileSdk = 37
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.tenaciouscast.testlab"
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = "0.0-phase0"
        ndk.abiFilters += "arm64-v8a"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // Phase 0 only: the FFmpeg speed test. Phase 5 moves FFmpeg to :media.
    implementation(libs.ffmpeg.kit)
}
