package com.skbprofitracker.capture

internal enum class RiftBossTier {
    I, II, III, IV, V, UNKNOWN;

    val label: String get() = if (this == UNKNOWN) "Unknown tier" else "T${ordinal + 1}"
}

/** Associates a confirmed completion with the quest seen before its sidebar disappears. */
internal class RiftBossRun {
    private data class Sidebar(val tier: RiftBossTier, val progress: String?, val slain: Boolean)

    private var lastSidebar: Sidebar? = null
    private var tier: RiftBossTier? = null
    private var canAttach = true
    private var lastCompletedAt: Long? = null

    fun start() {
        tier = RiftBossTier.UNKNOWN
        canAttach = false
    }

    fun observe(lines: List<String>) {
        val match = lines.firstNotNullOfOrNull { bossLine.matchEntire(it.trim()) }
        if (match == null) {
            lastSidebar = null
            return
        }
        val tierName = match.groupValues[1]
        val observedTier = RiftBossTier.entries.firstOrNull { it.name.equals(tierName, ignoreCase = true) }
            ?: RiftBossTier.UNKNOWN
        val progress = lines.firstOrNull { objective.matches(it.trim()) }?.trim()
        val slain = lines.any { it.trim().equals("Boss slain!", ignoreCase = true) }
        val current = Sidebar(observedTier, progress, slain)
        if (current == lastSidebar) return
        lastSidebar = current
        if (slain) return
        if ((tier != null || canAttach) && (current.tier != RiftBossTier.UNKNOWN || tier == null)) {
            tier = current.tier
            canAttach = false
        }
    }

    fun complete(now: Long): RiftBossTier? {
        val finished = tier ?: return null
        // Auto-Slayer can start the next quest between copies of the previous completion.
        if (finished == RiftBossTier.UNKNOWN && lastCompletedAt?.let { now - it in 0..1_500L } == true) return null
        lastCompletedAt = now
        end()
        return finished
    }

    fun end() {
        tier = null
        canAttach = false
    }

    private companion object {
        val bossLine = Regex("""Riftstalker Bloodfiend(?:\s+(?:Tier\s+)?(I|II|III|IV|V))?""", RegexOption.IGNORE_CASE)
        val objective = Regex("""(?:Slay the boss!|.*\d (?:Kills|Combat(?: XP)?))""", RegexOption.IGNORE_CASE)
    }
}
