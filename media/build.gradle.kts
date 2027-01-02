plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.tenaciouscast.media"
    compileSdk = 37
    buildToolsVersion = "36.0.0"

    defaultConfig.minSdk = 26
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions.unitTests.isReturnDefaultValues = true
}

dependencies {
    api(project(":core"))
    implementation(project(":server"))
    implementation(libs.coroutines.android)
    implementation(libs.ffmpeg.kit)
    testImplementation(testFixtures(project(":core")))
}
