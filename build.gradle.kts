plugins {
    alias(libs.plugins.android.application) apply false
    // This line sets the Kotlin version. The Android Gradle plugin applies Kotlin itself.
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}
