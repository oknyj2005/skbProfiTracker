package com.skbprofitracker.environment

import java.util.Locale

enum class Environment {
    UNKNOWN, MAIN, ALPHA, CONFLICT;

    val confirmed: Boolean get() = this == MAIN || this == ALPHA
}

data class TrackingScope(val env: Environment, val connectionId: Long) {
    init {
        require(env.confirmed)
    }
}

/** Holds a group of in-flight records that share the same receiving connection. */
internal class ConnectionState<T : Any>(private val create: () -> T) {
    private var owner: TrackingScope? = null
    private var value: T? = null

    fun get(scope: TrackingScope?): T? = value.takeIf { scope != null && owner == scope }

    fun forScope(scope: TrackingScope): T = get(scope) ?: create().also {
        owner = scope
        value = it
    }

    fun clear() {
        owner = null
        value = null
    }
}

internal fun isSkyblockSidebar(title: String?): Boolean =
    title?.trim()?.removeSuffix("Ⓑ")?.trimEnd()?.equals("SKYBLOCK", ignoreCase = true) == true

internal class ConnectionEnvironment<C : Any> {
    var connection: C? = null
        private set
    var connectionId = 0L
        private set
    var env = Environment.UNKNOWN
        private set
    var confirmedAt = Long.MAX_VALUE
        private set

    var scope: TrackingScope? = null
        private set
    private var mainRelay = false

    fun connect(connection: C, address: String?, now: Long) {
        if (this.connection !== connection) {
            this.connection = connection
            connectionId++
            env = Environment.UNKNOWN
            scope = null
            confirmedAt = Long.MAX_VALUE
            mainRelay = false
        }
        mainRelay = mainRelay || isMainRelay(address)
        observe(classifyAddress(address), now)
    }

    fun observeSidebar(connection: C, title: String?, footer: String?, now: Long) {
        if (this.connection !== connection || !isSkyblockSidebar(title)) return
        when (footer?.trim()?.lowercase(Locale.ROOT)) {
            "alpha.hypixel.net" -> observe(Environment.ALPHA, now)
            "www.hypixel.net" -> if (mainRelay && env == Environment.UNKNOWN) observe(Environment.MAIN, now)
        }
    }

    fun disconnect(connection: C): Boolean {
        if (this.connection !== connection) return false
        this.connection = null
        env = Environment.UNKNOWN
        scope = null
        confirmedAt = Long.MAX_VALUE
        return true
    }

    private fun observe(evidence: Environment, now: Long) {
        if (!evidence.confirmed || env == Environment.CONFLICT || evidence == env) return
        if (env == Environment.UNKNOWN) {
            env = evidence
            scope = TrackingScope(evidence, connectionId)
            confirmedAt = now
        } else {
            env = Environment.CONFLICT
            scope = null
            confirmedAt = Long.MAX_VALUE
        }
    }

    companion object {
        private val hostname = Regex("([a-z0-9-]+(?:\\.[a-z0-9-]+)*)\\.?(?::[0-9]+)?")
        private val mainEndpoint = Regex("hypixel-1\\.xuegao123\\.xyz\\.?(?::25565)?")

        private fun isMainRelay(address: String?): Boolean =
            address?.trim()?.lowercase(Locale.ROOT)?.let(mainEndpoint::matches) == true

        fun classifyAddress(address: String?): Environment {
            val normalized = address?.trim()?.lowercase(Locale.ROOT) ?: return Environment.UNKNOWN
            val host = hostname.matchEntire(normalized)?.groupValues?.get(1) ?: return Environment.UNKNOWN
            return when {
                host == "alpha.hypixel.net" || host.endsWith(".alpha.hypixel.net") -> Environment.ALPHA
                host == "mc.hypixel.net" || host == "hypixel.net" -> Environment.MAIN
                else -> Environment.UNKNOWN
            }
        }
    }
}
