package com.skbprofitracker.tracker

import com.skbprofitracker.capture.SlayerConsumableCosts
import com.skbprofitracker.items.ItemTable
import com.skbprofitracker.price.PriceCache
import com.skbprofitracker.price.PriceMode
import com.skbprofitracker.utils.Debug
import com.skbprofitracker.environment.TrackingEnvironment
import com.skbprofitracker.environment.TrackingScope
import com.skbprofitracker.environment.TrackingScopeChanged
import com.skbprofitracker.events.EventBus
import com.skbprofitracker.utils.data.SkbData

data class CostLine(
    val name: String,
    val amount: Long,
    val unitPrice: Double?,
    val value: Double,
)

data class CostView(
    val totalValue: Double,
    val perHour: Double,
    val lines: List<CostLine>,
    val coinsSpent: Double,
    val estimatedSlayerFees: Long,
)

/**
 * The spending side of a bucket.
 *
 * Mining consumables come from confirmed uses. Other item costs come from inventory decreases
 * or loot events, and coin costs come from the purse watcher.
 */
object CostLedger {
    private const val GUMMY_BEAR = "REHEATED_GUMMY_POLAR_BEAR"
    private val slayerConsumables = SlayerConsumableCosts()

    private val CORPSE_COST_KEYS = setOf(
        "UMBER_KEY",
        "TUNGSTEN_KEY",
        "SKELETON_KEY",
    )

    /** Materials handed to the Crystal Nucleus. */
    private val NUCLEUS_COST_KEYS = setOf(
        "JUNGLE_KEY",
        "GOBLIN_EGG",
        "PRECURSOR_APPARATUS",
        "ROBOTRON_REFLECTOR",
        "SUPERLITE_MOTOR",
        "CONTROL_SWITCH",
        "ELECTRON_TRANSMITTER",
        "FTX_3070",
        "SYNTHETIC_HEART",
    )

    /**
     * Consumables bought from Brynmore's shop and eaten while mining, priced at the shop cost.
     *
     * The auction market for these is thin (a Powder Pie has a 95k BIN against a 48.5k shop
     * price), so the shop price is what the player actually spends.
     */
    private val MINING_CONSUMABLES = mapOf(
        "FIESTA_FLASK" to 2_500_000.0,
        "CHILLED_PRISTINE_POTATO" to 242_500.0,
        "FILET_O_FORTUNE" to 97_000.0,
        "MINING_PUMPKIN" to 48_500.0,
    )

    private val COST_NAMES = mapOf(
        "FIESTA_FLASK" to "Fiesta Flask",
        "CHILLED_PRISTINE_POTATO" to "Chilled Pristine Potato",
        "FILET_O_FORTUNE" to "Filet O' Fortune",
        "MINING_PUMPKIN" to "Powder Pie",
    )

    /** Any goblin egg variant can be handed to King Yolkar; all of them are nucleus materials. */
    private val NUCLEUS_MATERIAL_KEYS = NUCLEUS_COST_KEYS + setOf(
        "GOBLIN_EGG_GREEN", "GOBLIN_EGG_BLUE", "GOBLIN_EGG_RED", "GOBLIN_EGG_YELLOW",
    )

    private val COST_ONLY_KEYS = CORPSE_COST_KEYS + MINING_CONSUMABLES.keys + GUMMY_BEAR

    /**
     * Items that only ever leave the inventory as a payment. They are counted as costs, never as
     * loot: keys come from corpse loot blocks, not from mining, so a generic credit for one means
     * the player shuffled a stack into a sack and the sack message looked like a drop.
     */
    fun isCostOnly(key: String): Boolean = key in COST_ONLY_KEYS

    /**
     * Nucleus materials are handed to the altar well before the bundle opens, and the player may
     * also spend them on other things. Nothing is booked when they leave the inventory: the
     * amounts are parked here and charged as one line when the bundle is actually claimed.
     */
    private class ParkedMaterial(val amount: Int, val atMs: Long, val scope: TrackingScope)

    private val pendingNucleus = mutableMapOf<String, MutableList<ParkedMaterial>>()
    private const val NUCLEUS_PARK_MS = 10 * 60_000L

    fun init() {
        EventBus.subscribe(TrackingScopeChanged::class) {
            slayerConsumables.clear()
            pendingNucleus.clear()
        }
    }

    fun pendingNucleusCosts(): Map<String, Long> = pendingNucleus.mapValues { (_, parts) -> parts.sumOf { it.amount.toLong() } }

    fun onNucleusOpened() {
        val scope = TrackingEnvironment.captureScope ?: return
        if (pendingNucleus.isEmpty()) {
            if (Debug.enabled) Debug.log("[cost] nucleus bundle opened with no pending materials")
            return
        }
        if (!ActivityBucket.canBookMiningSliceLoot()) return
        val now = System.currentTimeMillis()
        val due = pendingNucleus.toMap()
        pendingNucleus.clear()
        for ((key, parts) in due) for (part in parts) {
            if (part.scope == scope && now - part.atMs <= NUCLEUS_PARK_MS)
                BucketLedger.recordItemCost(scope, Activity.MINING, ActivityBucket.MINING_NUCLEUS, key, part.amount, part.atMs)
        }
    }

    fun isTrackedConsumable(key: String): Boolean = key == GUMMY_BEAR || key in MINING_CONSUMABLES

    fun isNucleusMaterial(key: String): Boolean = key in NUCLEUS_MATERIAL_KEYS

    fun onItemRemoved(key: String, amount: Int) {
        val scope = TrackingEnvironment.captureScope ?: return
        if (amount <= 0 || !isNucleusMaterial(key) || ActivityBucket.isPaused || !ActivityBucket.isCrystalHollowsArea()) return
        val now = System.currentTimeMillis()
        val parts = pendingNucleus.getOrPut(key) { mutableListOf() }
        parts.removeAll { it.scope != scope || now - it.atMs > NUCLEUS_PARK_MS }
        parts.add(ParkedMaterial(amount, now, scope))
        if (Debug.enabled) Debug.log("[cost] parked $key x$amount for nucleus")
    }

    fun onConsumableUsed(key: String, amount: Int) {
        val scope = TrackingEnvironment.captureScope ?: return
        if (ActivityBucket.isPaused || !isTrackedConsumable(key) || amount <= 0) return
        val now = System.currentTimeMillis()
        if (key == GUMMY_BEAR) {
            if (ActivityBucket.isInRift()) return
            val slice = ActivityBucket.slayerConsumableSlice
            if (slice == null) slayerConsumables.record(amount, now)
            else BucketLedger.recordItemCost(scope, Activity.SLAYER, slice, key, amount, now)
            return
        }
        if (ActivityBucket.isCrystalHollowsArea() && !ActivityBucket.isPickupAllowed()) return
        BucketLedger.recordItemCost(scope, Activity.MINING, ActivityBucket.MINING_NORMAL, key, amount, now)
    }

    internal fun settleSlayerConsumables(scope: TrackingScope, slice: String, now: Long) {
        slayerConsumables.settle(now) { amount, usedAt ->
            BucketLedger.recordItemCost(scope, Activity.SLAYER, slice, GUMMY_BEAR, amount, usedAt)
        }
    }

    /**
     * Charges the key of a corpse that was just opened.
     *
     * The corpse header already names the type, and a lapis corpse is free, so the cost can be
     * booked from chat even when the inventory scan never saw the key leave. [keyConsumed] is
     * false when the Resourceful perk saved the key.
     */
    fun onCorpseOpened(scope: TrackingScope, corpseType: String, keyConsumed: Boolean) =
        recordCorpseKeyCost(scope, corpseType, keyConsumed, observedAt = System.currentTimeMillis(), allowClosing = false)

    internal fun recordCorpseKeyCost(
        scope: TrackingScope,
        corpseType: String,
        keyConsumed: Boolean,
        observedAt: Long,
        allowClosing: Boolean,
    ) {
        val key = when (corpseType.uppercase()) {
            "UMBER" -> "UMBER_KEY"
            "TUNGSTEN" -> "TUNGSTEN_KEY"
            "VANGUARD" -> "SKELETON_KEY"
            else -> return
        }
        if (!keyConsumed) return

        BucketLedger.recordSettledItemCost(
            scope, Activity.MINING, ActivityBucket.MINING_CORPSE, key, 1, observedAt, allowClosing,
        )
    }

    /**
     * Moves corpse/nucleus key costs that older builds booked into the plain mining slice.
     * Idempotent: once a key is gone from the mining slice there is nothing left to move.
     */
    fun migrateMiningCosts(data: SkbData): Boolean {
        val mining = data.miningTypes[ActivityBucket.MINING_NORMAL] ?: return false

        var moved = false
        for ((keys, slice) in listOf(
            CORPSE_COST_KEYS to ActivityBucket.MINING_CORPSE,
            NUCLEUS_COST_KEYS to ActivityBucket.MINING_NUCLEUS,
        )) {
            for (key in keys) {
                mining.sessionCosts.remove(key)?.let {
                    data.miningTypeBucket(slice).sessionCosts.merge(key, it, Long::plus)
                    moved = true
                }
                mining.totalCosts.remove(key)?.let {
                    data.miningTypeBucket(slice).totalCosts.merge(key, it, Long::plus)
                    moved = true
                }
            }
        }

        return moved
    }

    /**
     * Costs of the slice the overlay is showing.
     *
     * The filter has to be honoured here as well: reading the bucket of the *currently
     * fought* slayer type made an empty type (Sven, nothing recorded yet) show the coin
     * cost of every other type while its income stayed at zero.
     */
    fun view(
        activity: Activity,
        mode: TrackerViewMode,
        priceMode: PriceMode,
        filter: String = BucketLedger.filterFor(activity),
    ): CostView {
        val buckets = BucketLedger.costBuckets(activity, filter)

        val entries = mutableMapOf<String, Long>()
        var coins = 0.0
        var estimatedSlayerFees = 0L
        var seconds = 0L
        for (bucket in buckets) {
            val costs = when (mode) {
                TrackerViewMode.SESSION -> bucket.sessionCosts
                TrackerViewMode.TOTAL -> bucket.totalCosts
            }
            costs.forEach { (key, amount) -> entries.merge(key, amount, Long::plus) }
            coins += when (mode) {
                TrackerViewMode.SESSION -> bucket.sessionCoinsSpent
                TrackerViewMode.TOTAL -> bucket.totalCoinsSpent
            }
            estimatedSlayerFees += when (mode) {
                TrackerViewMode.SESSION -> bucket.sessionEstimatedSlayerFees
                TrackerViewMode.TOTAL -> bucket.totalEstimatedSlayerFees
            }
            seconds += when (mode) {
                TrackerViewMode.SESSION -> bucket.sessionElapsedSeconds
                TrackerViewMode.TOTAL -> bucket.totalElapsedSeconds
            }
        }

        val lines = entries.map { (key, amount) ->
            val price = MINING_CONSUMABLES[key] ?: PriceCache.price(key, priceMode)
            val name = COST_NAMES[key] ?: ItemTable.getByKey(key)?.name ?: key
            CostLine(name, amount, price, (price ?: 0.0) * amount)
        }.sortedByDescending { it.value }

        val total = lines.sumOf { it.value } + coins
        val hours = seconds / 3600.0

        return CostView(total, if (hours > 0.0) total / hours else 0.0, lines, coins, estimatedSlayerFees)
    }

}
