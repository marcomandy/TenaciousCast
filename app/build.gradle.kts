plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.tenaciouscast.app"
    compileSdk = 37
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.tenaciouscast.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.0-phase0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        resources.excludes += setOf(
            "META-INF/INDEX.LIST",
            "META-INF/DEPENDENCIES",
            "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
        )
    }
    testOptions.unitTests.isReturnDefaultValues = true
}

dependencies {
    implementation(libs.coroutines.android)
    implementation(libs.jcifs)
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)
    implementation(libs.cast.framework)
    implementation(libs.mediarouter)
    testImplementation(libs.junit)
}
