package com.skbprofitracker.environment

import com.skbprofitracker.SkbMod
import com.skbprofitracker.events.EventBus
import com.skbprofitracker.mixin.ClientCommonConnectionAccessor
import com.skbprofitracker.tracker.BucketLedger
import com.skbprofitracker.utils.data.PersistentDataManager
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationConnectionEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl
import net.minecraft.client.multiplayer.ClientPacketListener
import net.minecraft.network.Connection

internal class TrackingScopeChanged
internal class TrackingScopeClosing(val scope: TrackingScope)

object TrackingEnvironment {
    private val state = ConnectionEnvironment<Connection>()
    private var readyForCapture = false
    private val loggedFooters = mutableSetOf<String>()
    val env: Environment get() = state.env
    val scope: TrackingScope? get() = state.scope
    val confirmedAt: Long get() = state.confirmedAt
    val captureScope: TrackingScope? get() = scope.takeIf { readyForCapture }

    /** Current confirmed scope with a loaded ledger, usable only when settling in-flight work on close. */
    internal val closingScope: TrackingScope?
        get() = scope.takeIf { PersistentDataManager.activeData != null }

    internal fun canSettle(scope: TrackingScope): Boolean = closingScope == scope

    fun init() {
        ClientConfigurationConnectionEvents.INIT.register(::begin)
        ClientConfigurationConnectionEvents.DISCONNECT.register(::disconnect)
        ClientPlayConnectionEvents.INIT.register(::begin)
        ClientPlayConnectionEvents.JOIN.register { listener, _, client -> begin(listener, client) }
        ClientPlayConnectionEvents.DISCONNECT.register(::disconnect)
    }

    private fun begin(listener: ClientCommonPacketListenerImpl, client: Minecraft) {
        val access = listener as ClientCommonConnectionAccessor
        val connection = access.`skbprofitracker$getConnection`()
        val address = access.`skbprofitracker$getServerData`()?.ip
        client.execute {
            if (!connection.isConnected) return@execute
            val previousId = state.connectionId
            val previousEnv = env
            state.connect(connection, address, System.currentTimeMillis())
            if (previousId != state.connectionId) loggedFooters.clear()
            if (previousId != state.connectionId || previousEnv != env) onScopeChanged()
        }
    }

    private fun disconnect(listener: ClientCommonPacketListenerImpl, client: Minecraft) {
        val connection = (listener as ClientCommonConnectionAccessor).`skbprofitracker$getConnection`()
        client.execute {
            // Listener replacement during reconfiguration can retire a phase without closing the socket.
            if (!connection.isConnected && state.connection === connection) {
                closingScope?.let { EventBus.publish(TrackingScopeClosing(it)) }
                if (state.disconnect(connection)) onScopeChanged()
            }
        }
    }

    private fun onScopeChanged() {
        readyForCapture = false
        EventBus.publish(TrackingScopeChanged())
    }

    private fun currentPlay(client: Minecraft): ClientPacketListener? {
        val listener = client.connection ?: return null
        val connection = listener.connection
        if (connection !== state.connection || !connection.isConnected || connection.packetListener !== listener) return null
        return listener.takeIf { client.level != null && it.level === client.level }
    }

    internal fun refresh(): TrackingScope? {
        val client = SkbMod.mc
        if (!client.isSameThread) return null
        readyForCapture = false
        return try {
            refreshPlay(client)
        } catch (ex: Exception) {
            readyForCapture = false
            SkbMod.LOGGER.error("[Skb] Failed to verify the current tracking environment", ex)
            null
        }
    }

    private fun refreshPlay(client: Minecraft): TrackingScope? {
        val listener = currentPlay(client) ?: return null
        val sidebar = (listener as ServerScoreboardSource).serverScoreboard.sidebar(client)
        if (!sidebar.isSkyblock) return null
        val footer = sidebar.footer ?: return null
        if (footer.equals("alpha.hypixel.net", ignoreCase = true) || footer.equals("www.hypixel.net", ignoreCase = true)) {
            if (loggedFooters.add(footer)) {
                SkbMod.LOGGER.info("[Skb] Raw sidebar on connection {}: title={}, footer={}", state.connectionId, sidebar.title, footer)
            }
        }
        if (env == Environment.UNKNOWN || env == Environment.MAIN) {
            val previous = env
            state.observeSidebar(listener.connection, sidebar.title, footer, System.currentTimeMillis())
            if (previous != env) onScopeChanged()
        }
        readyForCapture = env.confirmed && PersistentDataManager.activeData != null
        if (readyForCapture && env == Environment.MAIN) BucketLedger.migrateMainOnce()
        return captureScope
    }

    // A later scoreboard packet can hide this evidence before the next capture event.
    // Check only for sidebar conflicts here; transient scoreboard clears during world
    // switches must not drop readyForCapture before world-change settlement runs.
    fun onServerScoreboardChanged(listener: ClientPacketListener) {
        if (env != Environment.MAIN) return
        val client = SkbMod.mc
        if (!client.isSameThread || currentPlay(client) !== listener) return
        try {
            val sidebar = (listener as ServerScoreboardSource).serverScoreboard.sidebar(client)
            if (!sidebar.isSkyblock) return
            val footer = sidebar.footer ?: return
            val previous = env
            state.observeSidebar(listener.connection, sidebar.title, footer, System.currentTimeMillis())
            if (previous != env) onScopeChanged()
        } catch (ex: Exception) {
            SkbMod.LOGGER.error("[Skb] Failed to inspect scoreboard conflict", ex)
        }
    }

    fun checkCapture(): Boolean {
        refresh()
        return SkbMod.mc.isSameThread && captureScope != null
    }

    fun acceptsPacket(listener: ClientPacketListener): Boolean =
        SkbMod.mc.isSameThread && currentPlay(SkbMod.mc) === listener && checkCapture()
}
