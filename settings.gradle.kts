pluginManagement {
    repositories {
        maven("https://maven.deftu.dev/releases")
        maven("https://maven.deftu.dev/snapshots")

        maven("https://jitpack.io/")
        maven("https://maven.fabricmc.net")
        maven("https://maven.architectury.dev/")
        maven("https://maven.minecraftforge.net")

        maven("https://repo.essential.gg/repository/maven-public")

        mavenLocal()

        // Maven Central mirrors, listed before mavenCentral(): GitHub Actions runners share IPs
        // with the rest of GitHub and regularly get "429 Too Many Requests" from repo.maven.apache.org.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        maven("https://maven.aliyun.com/repository/public")

        mavenCentral()

        gradlePluginPortal()
    }

    plugins {
        kotlin("jvm") version("2.3.0")
        // https://github.com/Deftu/Gradle-Toolkit
        id("dev.deftu.gradle.multiversion-root") version("2.73.0") // Applies preprocessing for multiple versions of Minecraft and/or multiple mod loaders.
        id("net.fabricmc.fabric-loom") version("1.17.11")
    }
}

rootProject.buildFileName = "root.gradle.kts"

val enable26_3 = providers.gradleProperty("enable26_3")
    .map { it.equals("true", ignoreCase = true) }
    .getOrElse(false)

val activeVersions = buildList {
    add("26.2-fabric")
    if (enable26_3) add("26.3-fabric")
}

activeVersions.forEach { version ->
    include(":$version")
    project(":$version").apply {
        projectDir = file("versions/$version")
        buildFileName = "../../build.unobfuscated-26.x.gradle.kts"
    }
}
