package com.skbprofitracker.utils

import com.skbprofitracker.SkbMod
import com.skbprofitracker.environment.ServerScoreboardSource
import com.skbprofitracker.environment.ServerSidebar
import com.skbprofitracker.utils.ChatUtils.getUnformattedString
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.PlayerInfo
import net.minecraft.network.chat.Component
import net.minecraft.world.scores.DisplaySlot
import net.minecraft.world.scores.PlayerTeam
import net.minecraft.world.scores.Objective
import net.minecraft.world.scores.PlayerScoreEntry
import net.minecraft.world.scores.Scoreboard

object TabListAndScoreboardUtils {
    internal fun sidebarObjective(scoreboard: Scoreboard, playerName: String?): Objective? {
        val slot = playerName?.let(scoreboard::getPlayersTeam)
            ?.color?.orElse(null)?.displaySlot()
        return slot?.let(scoreboard::getDisplayObjective) ?: scoreboard.getDisplayObjective(DisplaySlot.SIDEBAR)
    }

    // Same ordering and 15-row limit as the displayed vanilla sidebar.
    private val sidebarOrder = compareByDescending<PlayerScoreEntry> { it.value }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.owner }

    internal fun sidebarFooter(scoreboard: Scoreboard, rows: Collection<PlayerScoreEntry>): String? =
        rows.asSequence()
            .filterNot { it.isHidden }
            .sortedWith(sidebarOrder)
            .take(15)
            .lastOrNull()
            ?.let { PlayerTeam.formatNameForTeam(scoreboard.getPlayersTeam(it.owner), it.ownerName()).getUnformattedString() }

    /*
     * Get the TabList line after the specified startsWith string. No formatting preserved.
     * E.g. getLineAfter("Area:") will return the trimmed text after the "Area:" string.
     * @param startsWith The unformatted string to search for.
     * @returns {String} The line after the specified startsWith string.
     */
    fun getLineAfter(startsWith: String): String {
        val playerList = getPlayerList()
        if (playerList.isEmpty()) return ""
        
        for (entry in playerList) {
            val displayName = entry.tabListDisplayName ?: entry.profile.name.let { Component.literal(it) }
            val text = displayName.getUnformattedString()
            
            if (text.contains(startsWith)) {
                val entryIndex = text.indexOf(startsWith)
                if (entryIndex != -1) {
                    val value = text.substring(entryIndex + startsWith.length).trim()
                    return value.ifEmpty { "" }
                }
            }
        }
        
        return ""
    }

    internal fun serverSidebar(client: Minecraft = SkbMod.mc): ServerSidebar {
        val source = client.connection as? ServerScoreboardSource ?: return ServerSidebar.EMPTY
        if (client.level == null) return ServerSidebar.EMPTY
        return source.serverScoreboard.sidebar(client)
    }

    fun getUnformattedScoreboardLines(client: Minecraft = SkbMod.mc): List<String> = serverSidebar(client).lines

    internal fun businessLines(scoreboard: Scoreboard, rows: Collection<PlayerScoreEntry>): List<String> =
        buildList {
            for (entry in rows) {
                if (entry.isHidden) continue
                val team = scoreboard.getPlayersTeam(entry.owner)
                add(PlayerTeam.formatNameForTeam(team, entry.ownerName()).getUnformattedString())
            }
        }
    private fun getPlayerList(): Collection<PlayerInfo> {
        val networkHandler = SkbMod.mc.connection ?: return emptyList()
        return networkHandler.listedOnlinePlayers
    }
}
