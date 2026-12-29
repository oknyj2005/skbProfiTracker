package com.skbprofitracker.items

import com.google.gson.JsonObject

/** Generated allowed keys per activity or named loot source. */
internal class LootSources(root: JsonObject) {
    private val keysBySource = root.getAsJsonObject("lootSources")?.entrySet()?.associate { (source, keys) ->
        source to keys.asJsonArray.map { it.asString }.toSet()
    }.orEmpty()

    fun allows(key: String, source: String?): Boolean = source != null && keysBySource[source]?.contains(key) == true

    /** Trusted reward blocks supply the mining slice for generic mining materials. */
    fun allowsMiningReward(key: String, slice: String): Boolean = allows(key, slice) || allows(key, "Mining")
}
