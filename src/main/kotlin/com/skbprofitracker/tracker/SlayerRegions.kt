package com.skbprofitracker.tracker

/** Sidebar quest names and the locations where each Slayer can be fought. */
internal enum class SlayerType(val questName: String, private val zones: Set<String>) {
    REVENANT("Revenant Horror", setOf("Graveyard", "Revenant Cave", "Crypts")),
    TARANTULA(
        "Tarantula Broodfather",
        setOf("Spider Mound", "Arachne's Burrow", "Arachne's Sanctuary", "Burning Desert"),
    ),
    SVEN("Sven Packmaster", setOf("Ruins", "Howling Cave", "Soul Cave", "Spirit Cave", "Moonglade Marsh")),
    VOIDGLOOM("Voidgloom Seraph", setOf("The End", "Void Sepulture", "Zealot Bruiser Hideout", "Dragon's Nest")),
    INFERNO("Inferno Demonlord", setOf("Stronghold", "The Wasteland", "Smoldering Tomb")),
    RIFTSTALKER("Riftstalker Bloodfiend", setOf("Stillgore Château", "Stillgore Chateau")),
    ;

    fun matchesLocation(world: String, zone: String): Boolean {
        val trimmedZone = zone.trim()
        if (zones.any { it.equals(trimmedZone, ignoreCase = true) }) return true
        if (this != SVEN) return false

        return world.equals("Moonglade Marsh", ignoreCase = true) ||
            world.equals("Galatea", ignoreCase = true) ||
            (world.equals("The Park", ignoreCase = true) && trimmedZone.contains("Cave", ignoreCase = true))
    }
}
