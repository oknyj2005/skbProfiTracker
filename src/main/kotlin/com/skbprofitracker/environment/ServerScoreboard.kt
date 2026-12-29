package com.skbprofitracker.environment

import com.skbprofitracker.utils.ChatUtils.getUnformattedString
import com.skbprofitracker.utils.TabListAndScoreboardUtils
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.network.protocol.game.ClientboundResetScorePacket
import net.minecraft.network.protocol.game.ClientboundSetDisplayObjectivePacket
import net.minecraft.network.protocol.game.ClientboundSetObjectivePacket
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket.Action
import net.minecraft.network.protocol.game.ClientboundSetScorePacket
import net.minecraft.world.scores.ScoreHolder
import net.minecraft.world.scores.Scoreboard
import net.minecraft.world.scores.criteria.ObjectiveCriteria

interface ServerScoreboardSource {
    val serverScoreboard: ServerScoreboard
}

/** Each play listener keeps a scoreboard fed only by server packets. */
class ServerScoreboard {
    private val scores = Scoreboard()
    private var cachedLevel: ClientLevel? = null
    private var cachedPlayer: String? = null
    private var cachedSidebar: ServerSidebar? = null

    internal fun sidebar(client: Minecraft): ServerSidebar {
        val level = client.level
        val playerName = client.player?.scoreboardName
        if (cachedLevel !== level || cachedPlayer != playerName) {
            cachedLevel = level
            cachedPlayer = playerName
            cachedSidebar = null
        }
        cachedSidebar?.let { return it }
        val objective = TabListAndScoreboardUtils.sidebarObjective(scores, playerName)
        val sidebar = if (objective == null) ServerSidebar.EMPTY else {
            val title = objective.displayName.getUnformattedString()
            val rows = scores.listPlayerScores(objective)
            ServerSidebar(title, TabListAndScoreboardUtils.sidebarFooter(scores, rows)?.trim()) {
                TabListAndScoreboardUtils.businessLines(scores, rows)
            }
        }
        cachedSidebar = sidebar
        return sidebar
    }

    fun apply(packet: ClientboundSetObjectivePacket): Boolean {
        val name = packet.objectiveName
        val objective = scores.getObjective(name)
        when (packet.method) {
            ClientboundSetObjectivePacket.METHOD_ADD -> {
                if (objective != null) return false
                scores.addObjective(name, ObjectiveCriteria.DUMMY, packet.displayName.copy(), packet.renderType, false, null)
            }
            ClientboundSetObjectivePacket.METHOD_CHANGE -> {
                if (objective == null || objective.displayName == packet.displayName) return false
                objective.displayName = packet.displayName.copy()
            }
            ClientboundSetObjectivePacket.METHOD_REMOVE -> scores.removeObjective(objective ?: return false)
            else -> return false
        }
        return invalidate()
    }

    fun apply(packet: ClientboundSetDisplayObjectivePacket): Boolean {
        val objective = packet.objectiveName?.let(scores::getObjective)
        if (scores.getDisplayObjective(packet.slot) === objective) return false
        scores.setDisplayObjective(packet.slot, objective)
        return invalidate()
    }

    fun apply(packet: ClientboundSetScorePacket): Boolean {
        val objective = scores.getObjective(packet.objectiveName()) ?: return false
        val holder = ScoreHolder.forNameOnly(packet.owner())
        val previous = scores.getPlayerScoreInfo(holder, objective)
        val display = packet.display().orElse(null)
        val score = scores.getOrCreatePlayerScore(holder, objective, true)
        if (previous != null && score.get() == packet.score() && score.display() == display) return false
        score.set(packet.score())
        score.display(display?.copy())
        return invalidate()
    }

    fun apply(packet: ClientboundResetScorePacket): Boolean {
        val holder = ScoreHolder.forNameOnly(packet.owner())
        val name = packet.objectiveName()
        if (name == null) scores.resetAllPlayerScores(holder)
        else {
            val objective = scores.getObjective(name) ?: return false
            if (scores.getPlayerScoreInfo(holder, objective) == null) return false
            scores.resetSinglePlayerScore(holder, objective)
        }
        return invalidate()
    }

    fun apply(packet: ClientboundSetPlayerTeamPacket): Boolean {
        val teamAction = packet.teamAction
        var changed = teamAction == Action.ADD
        val team = if (teamAction == Action.ADD) scores.addPlayerTeam(packet.name)
        else scores.getPlayerTeam(packet.name) ?: return false
        if (teamAction == Action.REMOVE) {
            scores.removePlayerTeam(team)
            return invalidate()
        }
        packet.parameters.ifPresent {
            if (team.playerPrefix != it.playerPrefix() || team.playerSuffix != it.playerSuffix() || team.color != it.color()) {
                team.setPlayerPrefix(it.playerPrefix().copy())
                team.setPlayerSuffix(it.playerSuffix().copy())
                team.color = it.color()
                changed = true
            }
        }
        when (packet.playerAction) {
            Action.ADD -> for (player in packet.players) {
                if (scores.getPlayersTeam(player) !== team) {
                    scores.addPlayerToTeam(player, team)
                    changed = true
                }
            }
            Action.REMOVE -> for (player in packet.players) {
                if (scores.getPlayersTeam(player) === team) {
                    scores.removePlayerFromTeam(player, team)
                    changed = true
                }
            }
            null -> Unit
        }
        return changed && invalidate()
    }

    private fun invalidate(): Boolean {
        cachedSidebar = null
        return true
    }
}

internal class ServerSidebar(val title: String?, val footer: String?, readLines: () -> List<String>) {
    val isSkyblock = isSkyblockSidebar(title)
    val lines by lazy(LazyThreadSafetyMode.NONE, readLines)

    companion object {
        val EMPTY = ServerSidebar(null, null) { emptyList() }
    }
}
