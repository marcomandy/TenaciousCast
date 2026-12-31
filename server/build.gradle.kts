import java.time.Duration

plugins {
    `java-library`
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions.jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
}

dependencies {
    api(project(":core"))
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)
    testImplementation(testFixtures(project(":core")))
    testImplementation(project(":smb"))
}

// One test needs the state of the test share. Gradle cannot see this state.
tasks.test {
    outputs.upToDateWhen { false }
    maxHeapSize = "1g"
    timeout = Duration.ofMinutes(2)
    maxParallelForks = 2
}
