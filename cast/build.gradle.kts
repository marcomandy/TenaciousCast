plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.tenaciouscast.cast"
    compileSdk = 37
    buildToolsVersion = "36.0.0"

    defaultConfig.minSdk = 26
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    api(project(":core"))
    implementation(libs.coroutines.android)
    implementation(libs.serialization.json)
    implementation(libs.cast.framework)
    implementation(libs.mediarouter)
    implementation(libs.room.runtime)
    ksp(libs.room.compiler)
    testImplementation(testFixtures(project(":core")))
}
