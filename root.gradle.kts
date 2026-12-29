plugins {
    id("dev.deftu.gradle.multiversion-root") version "2.73.0" // Applies preprocessing for multiple versions of Minecraft and/or multiple mod loaders.
}

val enable26_3 = providers.gradleProperty("enable26_3")
    .map { it.equals("true", ignoreCase = true) }
    .getOrElse(false)

preprocess {
    strictExtraMappings.set(true)

    val fabric26_2 = createNode("26.2-fabric", 26_02_00, "mojang")
    if (enable26_3) {
        val fabric26_3 = createNode("26.3-fabric", 26_03_00, "mojang")
        fabric26_3.link(fabric26_2)
    }
}
