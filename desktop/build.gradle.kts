import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.0.20"
    kotlin("plugin.serialization") version "2.0.20"
    id("org.jetbrains.compose") version "1.7.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.20"
}

// JavaFX Media is used for playback (mp3, aac/m4a, wav, aiff, HTTP radio streams).
// Its native libraries are per-platform, so the build picks the ones for the machine it runs on.
val osName = System.getProperty("os.name").lowercase()
val arch = System.getProperty("os.arch").lowercase()
val fxPlatform = when {
    osName.contains("mac") -> if (arch.contains("aarch64") || arch.contains("arm")) "mac-aarch64" else "mac"
    osName.contains("win") -> "win"
    else -> "linux"
}
val fxVersion = "21.0.5"

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.components.resources)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("net.jthink:jaudiotagger:3.0.1")
    for (m in listOf("base", "graphics", "media")) implementation("org.openjfx:javafx-$m:$fxVersion:$fxPlatform")
}


compose.desktop {
    application {
        mainClass = "com.watermelon.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Dmg)
            packageName = "Watermelon"
            includeAllModules = true
            packageVersion = "1.0.0"
            description = "Watermelon Media Player"
            macOS {
                bundleID = "com.watermelon.player.desktop"
                dockName = "Watermelon"
                // Not notarized: first launch needs right-click > Open (see README-macOS.md)
            }
        }
    }
}
