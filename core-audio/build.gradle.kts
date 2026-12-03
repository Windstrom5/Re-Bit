// Pure Kotlin/JVM module shared by the Android app and the Windows desktop app: the
// decoders that only need bytes (WAV, AIFF, DSF/DFF), the float DSP chain, DoP packing,
// transfer verification, CUE parsing and the streaming clients (Qobuz, Tidal, Apple Music).
// Package names are unchanged from when these lived in :app, so no import moved.
//
// org.json is compileOnly: Android ships it in the framework (bundling the jar trips
// lint's DuplicatePlatformClasses), so the desktop app adds the real jar itself.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":core-model"))
    implementation(libs.kotlinx.coroutines.core)
    compileOnly(libs.org.json)
    testImplementation(libs.junit)
    testImplementation(libs.org.json)
}
