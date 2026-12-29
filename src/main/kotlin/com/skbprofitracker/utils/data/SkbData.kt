package com.skbprofitracker.utils.data

import com.skbprofitracker.capture.RiftBossTier

/**
 * Everything that survives a game restart.
 *
 * Only counts and durations are stored: prices are always resolved live from
 * the bazaar/auction cache, so a stale price can never be persisted.
 */
data class SkbData(
    var isWelcomeMessageShown: Boolean = false,
    var priceMode: String = "SELL_OFFER",
    var viewMode: String = "SESSION",
    var slayerFilter: String = "ALL",
    var miningFilter: String = "ALL",
    /**
     * Whether time spent inside Crystal Hollows counts towards the mining slice. It is off by
     * default: hunting for a crystal is mostly running around, and counting it drags the mining
     * coins/hour down. Toggle with `/skbprofit nucleustime`.
     */
    var nucleusTiming: Boolean = false,
    val mining: BucketData = BucketData(),
    val slayer: BucketData = BucketData(),
    val rift: BucketData = BucketData(),
    /** Per slayer type (INFERNO, REVENANT, ...), so each one keeps its own time and loot. */
    val slayerTypes: MutableMap<String, BucketData> = mutableMapOf(),
    /** Per mining type (Mining, Nucleus, Corpse), same reason as the slayer split. */
    val miningTypes: MutableMap<String, BucketData> = mutableMapOf(),
    /** Rarity colour prefix per price key, learned from the hover lore on first pickup. */
    val itemColors: MutableMap<String, String> = mutableMapOf(),
    internal var importedBossHistoryHash: String? = null,
) {
    fun clearSessions() {
        listOf(mining, slayer, rift).forEach(BucketData::clearSession)
        slayerTypes.values.forEach(BucketData::clearSession)
        miningTypes.values.forEach(BucketData::clearSession)
    }

    fun bucket(name: String): BucketData = when (name) {
        "mining" -> mining
        "slayer" -> slayer
        "rift" -> rift
        else -> error("unknown bucket: $name")
    }

    fun slayerTypeBucket(type: String): BucketData =
        slayerTypes.getOrPut(type) { BucketData() }

    fun miningTypeBucket(type: String): BucketData =
        miningTypes.getOrPut(type) { BucketData() }
}

/** Per-activity counters, split into session and lifetime totals. */
data class BucketData(
    var sessionElapsedSeconds: Long = 0,
    var totalElapsedSeconds: Long = 0,
    val sessionItems: MutableMap<String, Long> = mutableMapOf(),
    val totalItems: MutableMap<String, Long> = mutableMapOf(),
    /** Consumables keyed by bazaar id, priced live like the income side. */
    val sessionCosts: MutableMap<String, Long> = mutableMapOf(),
    val totalCosts: MutableMap<String, Long> = mutableMapOf(),
    /** Signed coin cost. New Slayer combat gains reduce this balance. */
    var sessionCoinsSpent: Double = 0.0,
    var totalCoinsSpent: Double = 0.0,
    var sessionEstimatedSlayerFees: Long = 0L,
    var totalEstimatedSlayerFees: Long = 0L,
    /** Completed bosses, so the panel can show a per-kill average next to the per-hour one. */
    var sessionBosses: Long = 0,
    var totalBosses: Long = 0,
    /** Opened Frozen Corpses, so a corpse run can be read per key instead of only per coins. */
    var sessionCorpses: Long = 0,
    var totalCorpses: Long = 0,
    /** Same counters split by corpse type (lapis, umber, tungsten, vanguard). */
    val sessionCorpseTypes: MutableMap<String, Long> = mutableMapOf(),
    val totalCorpseTypes: MutableMap<String, Long> = mutableMapOf(),
    val sessionRiftBossTiers: MutableMap<String, Long> = mutableMapOf(),
    val totalRiftBossTiers: MutableMap<String, Long> = mutableMapOf(),
) {
    @Transient internal var sessionRevision = 0L
    @Transient internal var totalRevision = 0L

    internal fun recordItem(key: String, amount: Long, inSession: Boolean) {
        if (inSession) sessionItems.merge(key, amount, Long::plus)
        totalItems.merge(key, amount, Long::plus)
    }

    internal fun hasSessionData(): Boolean =
        sessionElapsedSeconds != 0L || sessionItems.isNotEmpty() || sessionCosts.isNotEmpty() ||
            sessionCoinsSpent != 0.0 || sessionEstimatedSlayerFees != 0L || sessionBosses != 0L ||
            sessionCorpses != 0L || sessionCorpseTypes.isNotEmpty() || sessionRiftBossTiers.isNotEmpty()

    internal fun recordRiftBoss(tier: RiftBossTier) {
        sessionBosses++
        totalBosses++
        sessionRiftBossTiers.merge(tier.name, 1L, Long::plus)
        totalRiftBossTiers.merge(tier.name, 1L, Long::plus)
    }

    internal fun clearSession() {
        sessionElapsedSeconds = 0
        sessionItems.clear()
        sessionCosts.clear()
        sessionCoinsSpent = 0.0
        sessionEstimatedSlayerFees = 0
        sessionBosses = 0
        sessionCorpses = 0
        sessionCorpseTypes.clear()
        sessionRiftBossTiers.clear()
    }
}
