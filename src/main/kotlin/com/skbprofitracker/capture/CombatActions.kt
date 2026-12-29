package com.skbprofitracker.capture

internal object CombatActions {
    private val abilityWeapons = setOf(
        "HYPERION", "ASTRAEA", "SCYLLA", "VALKYRIE",
        "BAT_WAND", "GLACIAL_SCYTHE", "FROZEN_SCYTHE", "FIRE_VEIL_WAND", "YETI_SWORD", "MIDAS_STAFF",
        "JUJU_SHORTBOW", "TERMINATOR",
    )

    fun isWeaponUse(skyblockId: String?, projectileWeapon: Boolean): Boolean =
        projectileWeapon || skyblockId?.removePrefix("STARRED_") in abilityWeapons
}
