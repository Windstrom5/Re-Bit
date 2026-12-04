import org.jetbrains.compose.desktop.application.dsl.TargetFormat

// Re:Bit for Windows: Compose Desktop on the JVM, sharing :core-audio (decoders, DSP chain,
// streaming clients) with the Android app. Audio output goes through :desktop-audio's
// native rebit_audio.dll (WASAPI exclusive/shared, ASIO, Media Foundation) over JNI.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":core-audio"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.org.json)
    implementation(libs.onnxruntime)
    testImplementation(libs.junit)
}

val nativeDir = rootProject.layout.projectDirectory.dir("desktop-audio")

// Builds rebit_audio.dll with MSVC (desktop-audio/build.cmd). Needs Visual Studio's C++
// tools and the Steinberg ASIO SDK in desktop-audio/third_party (see desktop/README.md).
val buildNativeAudio by tasks.registering(Exec::class) {
    group = "build"
    description = "Builds rebit_audio.dll (WASAPI, ASIO, Media Foundation)"
    workingDir = nativeDir.asFile
    commandLine("cmd", "/c", nativeDir.file("build.cmd").asFile.absolutePath)
    environment("JAVA_HOME", javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(17)) }
        .get().metadata.installationPath.asFile.absolutePath)
    inputs.dir(nativeDir.dir("src"))
    inputs.file(nativeDir.file("build.cmd"))
    outputs.file(nativeDir.file("build/rebit_audio.dll"))
}

// Compose packs app resources per OS under <root>/<os-arch>; the DLL goes in windows-x64.
val nativeResources = layout.buildDirectory.dir("native-resources")
// The 4-stem Spleeter U-Net (tools/export_spleeter_unet.py) ships next to the DLL.
val stageNativeAudio by tasks.registering(Sync::class) {
    dependsOn(buildNativeAudio)
    from(nativeDir.file("build/rebit_audio.dll"))
    from(layout.projectDirectory.file("models/spleeter_4stems_unet.onnx"))
    into(nativeResources.map { it.dir("windows-x64") })
}

compose.desktop {
    application {
        mainClass = "com.windstrom5.rebit.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Exe)
            packageName = "Re-Bit"
            packageVersion = "1.0.0"
            description = "Bit-perfect audiophile player (WASAPI exclusive, ASIO, native DSD)"
            vendor = "Windstrom5"
            appResourcesRootDir.set(nativeResources)
            modules("java.naming", "jdk.crypto.ec")
            windows {
                menuGroup = "Re:Bit"
                perUserInstall = true
                upgradeUuid = "5d3c1c62-6a2e-4f6c-9a39-2f0b7a3e1b51"
            }
        }
    }
}

tasks.matching { it.name == "prepareAppResources" }.configureEach { dependsOn(stageNativeAudio) }

tasks.test {
    // Real-song separation check (StemCacheManualTest): ./gradlew :desktop:test -Drebit.sample=<file>
    System.getProperty("rebit.sample")?.let { systemProperty("rebit.sample", it) }
    workingDir = projectDir
    testLogging { showStandardStreams = true }
}
