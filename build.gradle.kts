plugins {
    alias(libs.plugins.android.application) apply false
    // This line sets the Kotlin version. The Android Gradle plugin applies Kotlin itself.
    alias(libs.plugins.kotlin.android) apply false
}
