// Built-in Yandex Music provider module for Yachy Music (fork of Mochy Music).
// Pure Kotlin JVM module targeting :modules:api so HTTP, storage encryption, and routing go through Mochy's host.
plugins {
    alias(libs.plugins.kotlin.serialization)
    id("kotlin")
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(project(":modules:api"))
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.6.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    testImplementation(libs.junit)
}
