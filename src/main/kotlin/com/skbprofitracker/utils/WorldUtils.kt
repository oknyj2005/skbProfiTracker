package com.skbprofitracker.utils

import com.skbprofitracker.events.EventBus
import com.skbprofitracker.events.models.ClientTickEvent
import com.skbprofitracker.events.models.WorldChangedEvent
import java.text.Normalizer

object WorldUtils {
    private var cachedIsInSkyblock: Boolean = false
    private var cachedWorldName: String? = null
    private var cachedZoneName: String? = null

    private const val TICKS_PER_UPDATE = 20
    private var tickCounter = 0

    private val zonePrefixes = listOf("⏣", "ф", "", "")
    private val zonePrefixesRegex = Regex(zonePrefixes.joinToString("|"))
    private val nonAsciiZoneCharacters = Regex("[^\\u0000-\\u007F]")

    fun init() {
        EventBus.subscribe(ClientTickEvent::class, ::onClientTick)
        EventBus.subscribe(WorldChangedEvent::class, ::onWorldChanged)
    }

    private fun onClientTick(event: ClientTickEvent) {
        tickCounter++
        val inSkyblock = TabListAndScoreboardUtils.serverSidebar(event.mc).isSkyblock
        if (tickCounter < TICKS_PER_UPDATE && cachedIsInSkyblock == inSkyblock) return
        tickCounter = 0

        updateCache(event)
    }

    private fun onWorldChanged(@Suppress("UNUSED_PARAMETER") event: WorldChangedEvent) {
        tickCounter = TICKS_PER_UPDATE
        cachedIsInSkyblock = false
        cachedWorldName = null
        cachedZoneName = null

        updateCache()
    }

    private fun updateCache(event: ClientTickEvent? = null) {
        CommonUtils.runWithCatching("Failed to update world utils cache") {
            cachedIsInSkyblock = TabListAndScoreboardUtils.serverSidebar().isSkyblock
            val lines = if (cachedIsInSkyblock) {
                event?.scoreboardLines ?: TabListAndScoreboardUtils.getUnformattedScoreboardLines()
            } else emptyList()
            cachedWorldName = if (cachedIsInSkyblock) readWorldName() else null
            cachedZoneName = readZoneName(lines)
        }
    }
    
    private fun readWorldName(): String? {
        val worldName = TabListAndScoreboardUtils.getLineAfter("Area:")
        return worldName.ifEmpty { null }
    }

    private fun readZoneName(lines: List<String>): String? {
        val zoneLine = lines.find { line -> zonePrefixes.any { line.contains(it) } }
        if (zoneLine.isNullOrEmpty()) return null

        // ⏣ Abandoned🐍 Quarry -> Abandoned Quarry
        //  Crimson Isle -> Crimson Isle
        //  Enigma's Crib -> Enigma's Crib
        val name = zoneLine.replace(zonePrefixesRegex, "")
        return Normalizer.normalize(name, Normalizer.Form.NFD)
            .replace(nonAsciiZoneCharacters, "")
            .trim()
    }

    fun isInSkyblock(): Boolean {
        return cachedIsInSkyblock
    }

    /**
     * Get the current Skyblock world name or null if not found / outside of Skyblock.
     * @returns {String?}
     */
    fun getWorldName(): String? {
        return cachedWorldName
    }

    /**
    * Get the current Skyblock zone name or null if not found / outside of Skyblock.
    * @returns {String?}
    */
    fun getZoneName(): String? {
        if (!isInSkyblock()) return null
        return cachedZoneName
    }
}
