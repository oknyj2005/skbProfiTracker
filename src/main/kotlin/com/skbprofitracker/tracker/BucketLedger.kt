package com.skbprofitracker.tracker

import com.skbprofitracker.capture.RiftBossTier
import com.skbprofitracker.capture.SlayerDrop
import com.skbprofitracker.capture.SlayerDropAnnouncements
import com.skbprofitracker.environment.TrackingEnvironment
import com.skbprofitracker.environment.TrackingScope
import com.skbprofitracker.events.EventBus
import com.skbprofitracker.environment.TrackingScopeChanged
import com.skbprofitracker.utils.data.SkbData
import com.skbprofitracker.items.ItemTable
import com.skbprofitracker.price.PriceCache
import com.skbprofitracker.utils.Debug
import com.skbprofitracker.price.PriceMode
import com.skbprofitracker.utils.data.BucketData
import com.skbprofitracker.utils.data.PersistentDataManager

data class ItemLine(
    val name: String,
    val key: String,
    val amount: Long,
    val unitPrice: Double?,
    val value: Double,
    // Edits always address the original stacks.
    val fine: FineQuantity? = null,
)

data class FineQuantity(val stacks: Map<String, Long>)

data class TrackerViewTarget(
    val activity: Activity,
    val filter: String,
    val mode: TrackerViewMode,
    val scope: TrackingScope,
) {
    val canEditItems: Boolean get() = filter != BucketLedger.ALL

    val label: String
        get() = "${activity.bucketKey} / $filter / ${mode.name.lowercase()}"
}

data class ProfitView(
    val activity: Activity,
    val mode: TrackerViewMode,
    val items: List<ItemLine>,
    val totalValue: Double,
    val perHour: Double,
    val elapsedSeconds: Long,
    val unpricedTypes: Int,
    /** Completed bosses in the shown slice, zero for non-slayer activities. */
    val bosses: Long = 0,
    /** Opened corpses in the shown slice, zero outside the corpse slice. */
    val corpses: Long = 0,
    /** Opened corpses split by type, in the order lapis / umber / tungsten / vanguard. */
    val corpseTypes: List<Pair<String, Long>> = emptyList(),
    /** Which slayer type is shown, or [BucketLedger.ALL] for the combined number. */
    val filter: String = BucketLedger.ALL,
    /**
     * Whether a per-hour figure is meaningful for this slice.
     *
     * Nucleus and corpse runs are bursty one-offs: the loot lands in a single moment, so
     * dividing it by the few minutes the run took produces a number nobody should plan
     * around. They show a plain total instead, and so does the combined mining view.
     */
    val showPerHour: Boolean = true,
    val riftBossTiers: List<Pair<String, Long>> = emptyList(),
)

/**
 * Turns the stored quantities into a priced view.
 *
 * Only quantities are persisted; every number here is recomputed against the current
 * price snapshot, so switching the price mode or waiting for the next bazaar refresh
 * changes the displayed value without touching the save file.
 *
 * Slayer data is kept per type (Inferno / Tarantula / ...) because the per-hour number of
 * the combined bucket is an average over very different activities, and averages are what
 * made the total look wrong next to SkyHanni's per-category trackers. The old merged bucket
 * is still read so history imported before the split keeps showing up under "All".
 *
 * A maxed pet is stored as `<petId>+100` (the key the auction API itself uses) and is
 * priced as the difference between the maxed and the level 1 pet, which is the value the
 * player actually gained by levelling it.
 */
object BucketLedger {
    internal var contentRevision = 0L
        private set
    internal var timeRevision = 0L
        private set
    private val resetTimes = mutableMapOf<TrackerViewTarget, Long>()

    internal fun saveContentChange(scope: TrackingScope) {
        contentRevision++
        PersistentDataManager.markDirty(scope.env)
    }

    internal fun addElapsed(scope: TrackingScope, activity: Activity, slice: String?, seconds: Long, since: Long? = null) {
        if (seconds <= 0 || TrackingEnvironment.captureScope != scope) return
        val bucket = storage(activity, slice, scope)
        fun elapsed(mode: TrackerViewMode): Long {
            val start = since ?: return seconds
            val skipped = (resetAt(scope, activity, slice, mode) - start).coerceAtLeast(0)
            return (seconds - (skipped + 999) / 1000).coerceAtLeast(0)
        }
        bucket.sessionElapsedSeconds += elapsed(TrackerViewMode.SESSION)
        bucket.totalElapsedSeconds += elapsed(TrackerViewMode.TOTAL)
        timeRevision++
        PersistentDataManager.markDirty(scope.env)
    }

    /** Display order for the corpse breakdown. */
    private val CORPSE_TYPE_ORDER = listOf("lapis", "umber", "tungsten", "vanguard")

    /**
     * Coins picked up from mobs are stored as an item row so they go through the same
     * session/total bookkeeping as everything else. Their unit price is 1, not a bazaar price.
     */
    const val COINS_KEY = "SKYBLOCK_COIN"

    /** Pseudo type that merges every slayer bucket, including the pre-split merged one. */
    const val ALL = "ALL"

    /**
     * Items that only drop inside the crystal hollows. Oil barrels are fuel: they also leave the
     * inventory when a drill is refuelled, and Hypixel reports a sack move the same way as a
     * chest pickup, so anywhere else the number is guesswork. Inside the hollows every source
     * (treasure chests, the nucleus bundle) is a real drop.
     */
    private val HOLLOWS_ONLY = setOf("OIL_BARREL")

    var priceMode: PriceMode
        get() = runCatching { PriceMode.valueOf(data()?.priceMode.orEmpty()) }.getOrDefault(PriceMode.INSTA_SELL)
        set(value) {
            val scope = TrackingEnvironment.refresh() ?: return
            val data = data(scope)
            if (data.priceMode == value.name) return
            data.priceMode = value.name
            PersistentDataManager.markDirty(scope.env)
        }

    var viewMode: TrackerViewMode
        get() = runCatching { TrackerViewMode.valueOf(data()?.viewMode.orEmpty()) }.getOrDefault(TrackerViewMode.SESSION)
        set(value) {
            val scope = TrackingEnvironment.refresh() ?: return
            val data = data(scope)
            if (data.viewMode == value.name) return
            data.viewMode = value.name
            PersistentDataManager.markDirty(scope.env)
        }

    var nucleusTiming: Boolean
        get() = data()?.nucleusTiming == true
        set(value) {
            val scope = TrackingEnvironment.refresh() ?: return
            val data = data(scope)
            if (data.nucleusTiming == value) return
            data.nucleusTiming = value
            PersistentDataManager.markDirty(scope.env)
        }

    fun init() {
        EventBus.subscribe(TrackingScopeChanged::class) {
            resetTimes.clear()
        }
    }

    fun migrateMainOnce() {
        PersistentDataManager.migrateMainOnce { main ->
            val movedBucket = migrateBaseMiningBucket(main)
            CostLedger.migrateMiningCosts(main) || movedBucket
        }
    }

    /**
     * Sack pickups used to be written into the base mining bucket, which no slice ever reads, so
     * ore that went straight into a sack was invisible. Fold whatever is left there into the
     * plain mining slice; the ALL view sums both, so no number changes.
     */
    private fun migrateBaseMiningBucket(data: SkbData): Boolean {
        val base = data.mining
        val empty = base.sessionItems.isEmpty() && base.totalItems.isEmpty() &&
            base.sessionElapsedSeconds == 0L && base.totalElapsedSeconds == 0L &&
            base.sessionCosts.isEmpty() && base.totalCosts.isEmpty() &&
            base.sessionCoinsSpent == 0.0 && base.totalCoinsSpent == 0.0
        if (empty) return false

        val target = data.miningTypeBucket(ActivityBucket.MINING_NORMAL)
        base.sessionItems.forEach { (key, amount) -> target.sessionItems.merge(key, amount, Long::plus) }
        base.totalItems.forEach { (key, amount) -> target.totalItems.merge(key, amount, Long::plus) }
        target.sessionElapsedSeconds += base.sessionElapsedSeconds
        target.totalElapsedSeconds += base.totalElapsedSeconds
        target.sessionCoinsSpent += base.sessionCoinsSpent
        target.totalCoinsSpent += base.totalCoinsSpent
        base.sessionCosts.forEach { (key, amount) -> target.sessionCosts.merge(key, amount, Long::plus) }
        base.totalCosts.forEach { (key, amount) -> target.totalCosts.merge(key, amount, Long::plus) }

        base.sessionItems.clear()
        base.totalItems.clear()
        base.sessionElapsedSeconds = 0
        base.totalElapsedSeconds = 0
        base.sessionCoinsSpent = 0.0
        base.totalCoinsSpent = 0.0
        base.sessionCosts.clear()
        base.totalCosts.clear()
        return true
    }

    /**
     * The bucket new data is written into. Slayer drops go to the bucket of the type that is
     * being fought, mining drops to the slice that is running (plain / nucleus / corpse), so
     * the per-type view and the combined view stay consistent.
     */
    internal fun storage(activity: Activity, slice: String?, scope: TrackingScope): BucketData {
        val data = data(scope)
        if (slice == null) return data.bucket(activity.bucketKey)
        return when (activity) {
            Activity.SLAYER -> data.slayerTypeBucket(slice)
            Activity.MINING -> data.miningTypeBucket(slice)
            Activity.RIFT -> data.rift
        }
    }

    internal fun timingSeconds(activity: Activity, slice: String?): Long {
        val data = data() ?: return 0
        val bucket = if (slice == null) data.bucket(activity.bucketKey) else subTypes(activity)?.get(slice)
        return bucket?.sessionElapsedSeconds ?: 0
    }

    /** The sub-type being recorded right now ("Inferno Demonlord", "Corpse", ...), or null. */
    fun liveType(activity: Activity): String? = when (activity) {
        Activity.SLAYER -> ActivityBucket.slayerTypeName
        Activity.MINING -> ActivityBucket.MINING_NORMAL
        Activity.RIFT -> null
    }

    /** Sub-types that already have a bucket on disk, so the menu can list them before they run again. */
    fun storedTypes(activity: Activity): Set<String> = subTypes(activity)?.keys?.toSet() ?: emptySet()

    /** The per-type map of an activity, or null when the activity is not split. */
    private fun subTypes(activity: Activity): MutableMap<String, BucketData>? = when (activity) {
        Activity.SLAYER -> data()?.slayerTypes
        Activity.MINING -> data()?.miningTypes
        Activity.RIFT -> null
    }

    /** The filter currently applied to an activity; Rift has no split. */
    fun filterFor(activity: Activity): String = when (activity) {
        Activity.SLAYER -> data()?.slayerFilter ?: ALL
        Activity.MINING -> data()?.miningFilter ?: ALL
        Activity.RIFT -> ALL
    }

    fun setFilter(activity: Activity, value: String) {
        val scope = TrackingEnvironment.refresh() ?: return
        if (filterFor(activity) == value) return
        val data = data(scope)
        when (activity) {
            Activity.SLAYER -> data.slayerFilter = value
            Activity.MINING -> data.miningFilter = value
            Activity.RIFT -> return
        }
        PersistentDataManager.markDirty(scope.env)
    }

    fun availableFilters(activity: Activity): List<String> {
        val known = when (activity) {
            Activity.SLAYER -> ActivityBucket.slayerTypeNames
            Activity.MINING -> ActivityBucket.miningTypeNames
            Activity.RIFT -> return emptyList()
        }
        val stored = storedTypes(activity).filterNot { it in known || it == ALL }.sorted()
        return listOf(ALL) + (known + stored).filterNot { activity == Activity.SLAYER && it == SlayerType.RIFTSTALKER.questName }
    }

    fun currentTarget(): TrackerViewTarget? {
        val scope = TrackingEnvironment.captureScope ?: return null
        val activity = ActivityBucket.current ?: return null
        return TrackerViewTarget(activity, filterFor(activity), viewMode, scope)
    }

    private val forgeOnly = setOf(
        "REFINED_MITHRIL", "REFINED_TITANIUM", "REFINED_TUNGSTEN", "REFINED_UMBER",
        "MITHRIL_PLATE", "TUNGSTEN_PLATE", "UMBER_PLATE", "GEMSTONE_MIXTURE",
        "GLACITE_AMALGAMATION", "BEJEWELED_HANDLE",
    )
    // Only pending receipts retain a strong reference. Manual edits retire their units first.
    private val liveCredits = java.util.WeakHashMap<ItemCredit, Unit>()
    class ItemCredit internal constructor(
        internal val bucket: BucketData,
        internal val scope: TrackingScope,
        val key: String,
        val amount: Long,
        val atMs: Long,
        inSession: Boolean,
    ) {
        internal var remaining = amount
        // Manually removed units still explain a delivery, but cannot debit the ledger twice.
        internal var edited = 0L
        internal fun debitFor(units: Long) = (units - edited).coerceAtLeast(0L)
        internal fun consume(units: Long) {
            val debit = debitFor(units)
            remaining -= debit
            edited -= units - debit
        }
        internal val sessionRevision = bucket.sessionRevision.takeIf { inSession }
        internal val totalRevision = bucket.totalRevision
        internal val bookedInSession get() = sessionRevision != null

        // A new trade cannot claim a gain from a previous view. Explicit corrections
        // by ID (e.g. a late helmet deletion) still use reverseCredit independently.
        internal fun isCurrentForDelivery(allowClosing: Boolean = false): Boolean =
            canWrite(scope, allowClosing) && bucket.sessionRevision == sessionRevision && bucket.totalRevision == totalRevision

        internal val currentForDelivery get() = isCurrentForDelivery(allowClosing = false)
    }

    private fun canWrite(scope: TrackingScope, allowClosing: Boolean): Boolean =
        if (allowClosing) TrackingEnvironment.canSettle(scope) else TrackingEnvironment.captureScope == scope

    fun add(
        activity: Activity,
        key: String,
        amount: Long,
        slice: String? = if (activity == Activity.SLAYER) ActivityBucket.slayerPickupSlice else liveType(activity),
        receivedAtMs: Long? = null,
        scope: TrackingScope? = TrackingEnvironment.captureScope,
    ): ItemCredit? = addSettled(activity, key, amount, slice, receivedAtMs, scope, allowClosing = false)

    internal fun addSettled(
        activity: Activity,
        key: String,
        amount: Long,
        slice: String?,
        receivedAtMs: Long?,
        scope: TrackingScope?,
        allowClosing: Boolean,
    ): ItemCredit? {
        if (scope == null || !canWrite(scope, allowClosing) || amount <= 0) return null
        if (SlayerDropAnnouncements.usesAnnouncement(key)) {
            Debug.trace("[slayer drop] skip pickup +$amount $key (reserved for drop settlement)")
            return null
        }

        // Keys, gummi bears and the four mining consumables are payments, never loot. Mining never
        // yields them, so anything that reaches this path is a sack shuffle or a purchase, and
        // crediting it would show a cost item as profit (that is exactly what "8x Tungsten Key
        // 21.5M" was). Corpse loot still credits keys because it writes through addToMiningSlice.
        if (CostLedger.isCostOnly(key)) {
            Debug.decision("[gate] skip $key +$amount (cost item, not loot)")
            return null
        }

        // Oil barrels are the one item we never could separate from "I moved a stack out of a
        // sack" (it is fuel, it leaves the inventory when refuelling, and Hypixel reports both
        // the same way). Only the crystal nucleus loot block credits them; every other source
        // is ignored, which is a known and accepted gap for treasure chests in the hollows.
        // Treasure chests announce themselves in chat and drop their loot immediately after, so
        // requiring that window keeps the hollows rule strict: refuelling and sack shuffles never
        // produce it, while every real chest does.
        if (key in HOLLOWS_ONLY) {
            val inHollows = ActivityBucket.isCrystalHollowsArea()
            val fromChest = ActivityBucket.treasureChestRecently()
            if (!inHollows || !fromChest) {
                Debug.decision("[gate] skip $key +$amount (hollows=$inHollows chest=$fromChest)")
                return null
            }
        }

        return recordItem(activity, key, amount, slice, receivedAtMs, scope)
    }

    internal fun addSlayerDrop(drop: SlayerDrop, receivedAtMs: Long, scope: TrackingScope): ItemCredit? =
        addSettledSlayerDrop(drop, receivedAtMs, scope, allowClosing = false)

    internal fun addSettledSlayerDrop(drop: SlayerDrop, receivedAtMs: Long, scope: TrackingScope, allowClosing: Boolean): ItemCredit? {
        if (!canWrite(scope, allowClosing) || drop.amount <= 0) return null
        return recordItem(Activity.SLAYER, drop.key, drop.amount, drop.slayer.questName, receivedAtMs, scope)
    }

    internal fun addPetLevelUp(activity: Activity, key: String) {
        val scope = TrackingEnvironment.captureScope ?: return
        val slice = if (activity == Activity.SLAYER) ActivityBucket.slayerPickupSlice else liveType(activity)
        recordItem(activity, key, 1L, slice, null, scope, ItemOrigin.PET_LEVEL_UP)
    }

    private enum class ItemOrigin { ACTIVITY_LOOT, MINING_REWARD, PET_LEVEL_UP }

    private fun recordItem(
        activity: Activity,
        key: String,
        amount: Long,
        slice: String?,
        receivedAtMs: Long?,
        scope: TrackingScope,
        origin: ItemOrigin = ItemOrigin.ACTIVITY_LOOT,
    ): ItemCredit? {
        val source = when (activity) {
            Activity.SLAYER -> slice
            Activity.MINING -> slice ?: ActivityBucket.MINING_NORMAL
            Activity.RIFT -> SlayerType.RIFTSTALKER.questName
        }
        // Forge output can arrive after the click receipt expires or without a visible
        // result slot. Keep explicit Corpse/Nucleus rewards on their own trusted path.
        if (origin == ItemOrigin.ACTIVITY_LOOT && activity == Activity.MINING &&
            source == ActivityBucket.MINING_NORMAL && key in forgeOnly) {
            Debug.trace("[gate] skip +$amount $key (Forge output)")
            return null
        }
        val allowed = when (origin) {
            ItemOrigin.ACTIVITY_LOOT -> key == COINS_KEY || ItemTable.lootSources.allows(key, source)
            ItemOrigin.MINING_REWARD -> ItemTable.lootSources.allowsMiningReward(key, checkNotNull(source))
            ItemOrigin.PET_LEVEL_UP -> true
        }
        if (!allowed) {
            Debug.trace("[gate] skip +$amount $key (not loot for ${source ?: activity.name})")
            return null
        }
        if (receivedAtMs != null && receivedAtMs < resetAt(scope, activity, slice, TrackerViewMode.TOTAL)) return null

        val bucket = storage(activity, slice, scope)
        val inSession = receivedAtMs == null || receivedAtMs >= resetAt(scope, activity, slice, TrackerViewMode.SESSION)
        val credit = ItemCredit(bucket, scope, key, amount, System.currentTimeMillis(), inSession)
        liveCredits[credit] = Unit
        bucket.recordItem(key, amount, inSession)
        saveContentChange(scope)
        return credit
    }

    /**
     * Books a haul the server already printed in chat (corpse and nucleus loot). Everything here
     * belongs to one mining slice and is never plain mining.
     */
    internal fun addToMiningSlice(scope: TrackingScope, slice: String, key: String, amount: Long): ItemCredit? {
        if (TrackingEnvironment.captureScope != scope || amount <= 0) return null
        return recordItem(Activity.MINING, key, amount, slice, null, scope, ItemOrigin.MINING_REWARD)
    }

    /** Reverses the units accepted from a specific pickup, even if the visible slice changed. */
    internal data class Reversal(val consumed: Long, val session: Long, val total: Long)

    /** Client-thread transaction for one item in one pair of live views. Preflight every
     * original receipt before changing either balance, including after manual edits. */
    internal fun reverseDeliveryGroup(parts: Map<ItemCredit, Long>): Boolean =
        reverseSettledDeliveryGroup(parts, allowClosing = false)

    internal fun reverseSettledDeliveryGroup(parts: Map<ItemCredit, Long>, allowClosing: Boolean): Boolean {
        val first = parts.keys.firstOrNull() ?: return false
        val bucket = first.bucket
        val key = first.key
        var total = 0L
        for ((credit, quantity) in parts) {
            if (credit.bucket !== bucket || credit.key != key || !credit.isCurrentForDelivery(allowClosing) ||
                quantity !in 1..(credit.remaining + credit.edited) || quantity > Long.MAX_VALUE - total) return false
            total += credit.debitFor(quantity)
        }
        if ((bucket.sessionItems[key] ?: 0L) < total || (bucket.totalItems[key] ?: 0L) < total) return false
        subtract(bucket.sessionItems, key, total)
        subtract(bucket.totalItems, key, total)
        for ((credit, quantity) in parts) credit.consume(quantity)
        saveContentChange(first.scope)
        return true
    }

    internal fun reverseCredit(credit: ItemCredit, amount: Long): Reversal =
        reverseSettledCredit(credit, amount, allowClosing = false)

    internal fun reverseSettledCredit(credit: ItemCredit, amount: Long, allowClosing: Boolean): Reversal {
        val scope = credit.scope
        if (!canWrite(scope, allowClosing)) return Reversal(0, 0, 0)
        val consumed = minOf(credit.remaining + credit.edited, amount)
        val taken = credit.debitFor(consumed)
        if (consumed <= 0L) return Reversal(0, 0, 0)
        val bucket = credit.bucket
        val sessionMatches = bucket.sessionRevision == credit.sessionRevision
        val totalMatches = bucket.totalRevision == credit.totalRevision
        val session = if (sessionMatches) subtract(bucket.sessionItems, credit.key, taken) else 0L
        val total = if (totalMatches) subtract(bucket.totalItems, credit.key, taken) else 0L
        credit.consume(consumed)
        if (sessionMatches || totalMatches) saveContentChange(scope)
        return Reversal(consumed, session, total)
    }

    private fun subtract(items: MutableMap<String, Long>, key: String, amount: Long): Long {
        val current = items[key] ?: return 0L
        val left = current - amount
        if (left <= 0) items.remove(key) else items[key] = left
        return minOf(current.coerceAtLeast(0L), amount)
    }

    fun currentView(): ProfitView? {
        val target = currentTarget() ?: return null
        return view(target.activity)
    }

    internal fun elapsedSeconds(target: TrackerViewTarget): Long = costBuckets(target.activity, target.filter)
        .sumOf { bucket ->
            if (target.mode == TrackerViewMode.SESSION) bucket.sessionElapsedSeconds else bucket.totalElapsedSeconds
        }

    // Convert only in the read model. Pickup matching and all persisted keys retain their tiers.
    private val enchantedOres = listOf("ENCHANTED_TUNGSTEN", "ENCHANTED_UMBER", "ENCHANTED_TITANIUM")

    private fun valueItems(
        activity: Activity, entries: Map<String, Long>, filter: String, total: Boolean,
    ): List<ItemLine> {
        if (activity == Activity.MINING && filter == ALL) {
            val normal = data()?.miningTypes?.get(ActivityBucket.MINING_NORMAL)
            val slices = costBuckets(activity, ALL).flatMap { bucket ->
                valueItems(activity, if (total) bucket.totalItems else bucket.sessionItems,
                    if (bucket === normal) ActivityBucket.MINING_NORMAL else ActivityBucket.MINING_CORPSE, total)
            }
            return slices.groupBy { it.key }.values.map { group ->
                val parts = mutableMapOf<String, Long>()
                if (group.any { it.fine != null }) for (line in group) {
                    for ((key, quantity) in line.fine?.stacks ?: mapOf(line.key to line.amount))
                        parts.merge(key, quantity, Long::plus)
                }
                group.first().copy(amount = group.sumOf { it.amount }, value = group.sumOf { it.value },
                    fine = parts.takeIf { it.isNotEmpty() }?.let(::FineQuantity))
            }
        }
        val rows = mutableListOf<ItemLine>()
        fun addRow(key: String, amount: Long, fine: FineQuantity? = null) {
            val price = if (activity == Activity.RIFT) null else unitPrice(key)
            rows.add(ItemLine(displayName(key), key, amount, price, (price ?: 0.0) * amount, fine))
        }

        val mining = entries.takeIf { activity == Activity.MINING && filter == ActivityBucket.MINING_NORMAL }
        val quantities = entries.toMutableMap()
        val converted = mutableMapOf<String, FineQuantity>()
        if (mining != null) for (product in enchantedOres) {
            val (ore, ratio) = ItemTable.compactionRecipe(product) ?: continue
            val raw = mining[ore] ?: continue
            val crafted = raw / ratio
            if (crafted <= 0) continue
            val remaining = quantities.getValue(ore) - crafted * ratio
            if (remaining == 0L) quantities.remove(ore) else quantities[ore] = remaining
            quantities.merge(product, crafted, Long::plus)
            converted[product] = FineQuantity(buildMap {
                put(ore, crafted * ratio)
                entries[product]?.let { put(product, it) }
            })
        }
        val gems = mutableMapOf<String, MutableMap<String, Long>>()
        for ((key, amount) in quantities) {
            if (activity == Activity.RIFT && key == COINS_KEY) continue
            if (activity == Activity.MINING && key.endsWith("_GEM") &&
                (key.startsWith("ROUGH_") || key.startsWith("FLAWED_") || key.startsWith("FINE_"))) {
                val fine = "FINE_" + key.substringAfter('_')
                if (ItemTable.getByKey(fine) != null) {
                    gems.getOrPut(fine) { linkedMapOf() }[key] = amount
                    continue
                }
            }
            addRow(key, amount, converted[key])
        }
        for ((fine, stacks) in gems) {
            val family = fine.removePrefix("FINE_")
            val flawed = "FLAWED_$family"
            val rough = "ROUGH_$family"
            val flawedCount = stacks[flawed] ?: 0L
            val roughCount = stacks[rough] ?: 0L

            // Spend existing Flawed first. Only convert Rough needed for complete Fine gems.
            val available = flawedCount + roughCount / 80
            val crafted = available / 80
            val usedFlawed = minOf(flawedCount, crafted * 80)
            val usedRough = (crafted * 80 - usedFlawed) * 80
            val quantity = (stacks[fine] ?: 0L) + crafted
            if (quantity > 0) addRow(fine, quantity, FineQuantity(buildMap {
                stacks[fine]?.let { put(fine, it) }
                if (usedFlawed > 0) put(flawed, usedFlawed)
                if (usedRough > 0) put(rough, usedRough)
            }))
            if (flawedCount > usedFlawed) addRow(flawed, flawedCount - usedFlawed)
            if (roughCount > usedRough) addRow(rough, roughCount - usedRough)
        }
        return rows
    }

    fun view(activity: Activity, filter: String = filterFor(activity)): ProfitView {
        val (entries, elapsedSeconds, bosses) = entries(activity, filter)
        val rift = activity == Activity.RIFT

        val itemRows = valueItems(activity, entries, filter, viewMode == TrackerViewMode.TOTAL)
        val items = if (rift) itemRows else itemRows.sortedWith(compareByDescending<ItemLine> { it.unitPrice != null }.thenByDescending { it.value })

        val totalValue = if (rift) 0.0 else items.sumOf { it.value }
        val hours = elapsedSeconds / 3600.0
        val perHour = if (!rift && hours > 0.0) totalValue / hours else 0.0
        val showingSession = viewMode == TrackerViewMode.SESSION
        if (rift) {
            val bucket = data()?.rift
            val tiers = (if (showingSession) bucket?.sessionRiftBossTiers else bucket?.totalRiftBossTiers).orEmpty()
            val known = RiftBossTier.entries.filter { it != RiftBossTier.UNKNOWN }
                .mapNotNull { tier -> tiers[tier.name]?.takeIf { it > 0 }?.let { tier.label to it } }
            val unknown = (bosses - known.sumOf { it.second }).coerceAtLeast(0L)
            return ProfitView(
                activity, viewMode, items, totalValue, perHour, elapsedSeconds, unpricedTypes = 0,
                bosses = bosses, filter = filter, showPerHour = false,
                riftBossTiers = if (unknown > 0) known + (RiftBossTier.UNKNOWN.label to unknown) else known,
            )
        }
        val typeTotals = mutableMapOf<String, Long>()
        for (bucket in costBuckets(activity, filter)) {
            val source = if (showingSession) bucket.sessionCorpseTypes else bucket.totalCorpseTypes
            for ((type, count) in source) typeTotals.merge(type, count, Long::plus)
        }
        val corpseTypes = CORPSE_TYPE_ORDER.mapNotNull { type -> typeTotals[type]?.let { type to it } }

        val corpses = costBuckets(activity, filter).sumOf { bucket ->
            when (viewMode) {
                TrackerViewMode.SESSION -> bucket.sessionCorpses
                TrackerViewMode.TOTAL -> bucket.totalCorpses
            }
        }

        return ProfitView(
            activity = activity,
            mode = viewMode,
            items = items,
            totalValue = totalValue,
            perHour = perHour,
            elapsedSeconds = elapsedSeconds,
            unpricedTypes = items.count { it.unitPrice == null },
            bosses = bosses,
            corpses = corpses,
            corpseTypes = corpseTypes,
            filter = filter,
            showPerHour = showPerHour(activity, filter),
        )
    }

    /**
     * Whether a per-hour figure is meaningful for this slice: Slayer always is,
     * mining only for plain mining, never for one-off nucleus or corpse runs.
     */
    private fun showPerHour(activity: Activity, filter: String): Boolean = when (activity) {
        Activity.SLAYER -> true
        Activity.RIFT -> false
        Activity.MINING -> filter == ActivityBucket.MINING_NORMAL
    }

    /**
     * Value, elapsed seconds and unpriced row count of one sub-type, always in Total mode so
     * the chat menu shows the lifetime picture regardless of what the overlay is set to.
     */
    fun typeSummary(activity: Activity, type: String): Triple<Double, Long, Int> {
        if (activity == Activity.RIFT) return Triple(0.0, data()?.rift?.totalElapsedSeconds ?: 0L, 0)
        // "All" is not a bucket of its own: it is every slice added together.
        val buckets = costBuckets(activity, type)

        val totals = mutableMapOf<String, Long>()
        for (bucket in buckets) {
            for ((key, amount) in bucket.totalItems) totals.merge(key, amount, Long::plus)
        }
        val rows = valueItems(activity, totals, type, total = true)
        return Triple(rows.sumOf { it.value }, buckets.sumOf { it.totalElapsedSeconds }, rows.count { it.unitPrice == null })
    }

    /** Every bucket a cost has to be summed over for the given slice. */
    fun costBuckets(activity: Activity, filter: String): List<BucketData> {
        val data = data() ?: return emptyList()
        val types = subTypes(activity)
        if (types == null) return listOf(data.bucket(activity.bucketKey))
        if (filter != ALL) return types[filter]?.takeUnless {
            activity == Activity.SLAYER && filter == SlayerType.RIFTSTALKER.questName
        }?.let(::listOf) ?: emptyList()
        return buildList {
            add(data.bucket(activity.bucketKey))
            for ((name, bucket) in types) {
                if (activity != Activity.SLAYER || name != SlayerType.RIFTSTALKER.questName) add(bucket)
            }
        }
    }

    /**
     * One completed boss. The quest line is already gone by the time the completion message
     * arrives on some kills, so the caller passes the type it saw being fought.
     */
    fun addBossKill(type: String?) {
        val scope = TrackingEnvironment.captureScope ?: return
        val key = type ?: return
        if (key == SlayerType.RIFTSTALKER.questName) return
        val bucket = storage(Activity.SLAYER, key, scope)
        bucket.sessionBosses += 1
        bucket.totalBosses += 1
        saveContentChange(scope)
    }

    internal fun addRiftBossKill(scope: TrackingScope, tier: RiftBossTier) {
        if (TrackingEnvironment.captureScope != scope) return
        storage(Activity.RIFT, null, scope).recordRiftBoss(tier)
        saveContentChange(scope)
    }

    /**
     * One opened Frozen Corpse, counted when its loot block completes.
     *
     * The inventory diff cannot be trusted for the count: the key disappears in the same
     * breath as the loot arrives, and a scan that lands while the corpse UI is open skips
     * the removal entirely, which is how three opened corpses once produced two key costs.
     */
    fun addCorpseOpened(scope: TrackingScope, corpseType: String?) {
        if (TrackingEnvironment.captureScope != scope) return
        val bucket = storage(Activity.MINING, ActivityBucket.MINING_CORPSE, scope)
        bucket.sessionCorpses += 1
        bucket.totalCorpses += 1
        val type = corpseType?.lowercase()?.takeIf { it.isNotBlank() }
        if (type != null) {
            bucket.sessionCorpseTypes.merge(type, 1L, Long::plus)
            bucket.totalCorpseTypes.merge(type, 1L, Long::plus)
        }
        saveContentChange(scope)
    }

    /** Edits both counters in the displayed slice, bounded by the quantity in the selected mode. */
    fun editItem(target: TrackerViewTarget, key: String, delta: Long) {
        val scope = TrackingEnvironment.refresh() ?: return
        if (!target.canEditItems || target != currentTarget() || delta == 0L) return
        val bucket = subTypes(target.activity)?.get(target.filter) ?: return
        val shown = itemsFor(bucket, target.mode)[key] ?: return
        if (shown <= 0L) return
        val change = delta.coerceAtLeast(-shown)
        if (change < 0) {
            var left = -change
            val outstanding = liveCredits.keys.filter { it.bucket === bucket && it.key == key &&
                it.remaining > 0 && it.totalRevision == bucket.totalRevision &&
                (target.mode == TrackerViewMode.TOTAL || it.sessionRevision == bucket.sessionRevision) }
            for (credit in outstanding.sortedByDescending { it.atMs }) {
                val used = minOf(credit.remaining, left)
                credit.remaining -= used
                credit.edited += used
                left -= used
                if (left == 0L) break
            }
        }
        applyDelta(bucket.sessionItems, key, change)
        applyDelta(bucket.totalItems, key, change)
        saveContentChange(scope)
    }

    private fun applyDelta(items: MutableMap<String, Long>, key: String, delta: Long) {
        val next = (items[key] ?: 0L) + delta
        if (next <= 0L) items.remove(key) else items[key] = next
    }

    private fun itemsFor(bucket: BucketData, mode: TrackerViewMode): MutableMap<String, Long> =
        if (mode == TrackerViewMode.SESSION) bucket.sessionItems else bucket.totalItems

    fun reset(target: TrackerViewTarget): Boolean {
        val scope = TrackingEnvironment.refresh() ?: return false
        if (scope != target.scope) return false
        var changed = false
        val now = System.currentTimeMillis()
        if (target.activity == Activity.MINING && (target.filter == ALL || target.filter == ActivityBucket.MINING_NORMAL)) {
            ActivityBucket.onMiningReset(scope)
        }
        resetTimes[target] = now
        resetTimes[target.copy(mode = TrackerViewMode.SESSION)] = now
        for (bucket in costBuckets(target.activity, target.filter)) {
            if (target.mode == TrackerViewMode.TOTAL) {
                changed = changed || bucket != BucketData()
                bucket.totalElapsedSeconds = 0
                bucket.totalItems.clear()
                bucket.totalCosts.clear()
                bucket.totalCoinsSpent = 0.0
                bucket.totalEstimatedSlayerFees = 0L
                bucket.totalBosses = 0
                bucket.totalCorpses = 0
                bucket.totalCorpseTypes.clear()
                bucket.totalRiftBossTiers.clear()
                bucket.totalRevision++
            }
            changed = changed || bucket.hasSessionData()
            bucket.clearSession()
            bucket.sessionRevision++
        }
        contentRevision++
        timeRevision++
        if (changed) PersistentDataManager.markDirty(scope.env)
        return true
    }

    internal fun acceptsTotal(target: ActivityBucket.PickupTarget, at: Long) =
        at >= resetAt(target.scope, target.activity, target.slice, TrackerViewMode.TOTAL)

    /** A pending observation can finish in Total after Session resets, but a later
     * operation cannot consume it as a new delivery. */
    internal fun deliveryCutoff(target: ActivityBucket.PickupTarget, observedAt: Long): Long {
        if (resetTimes.isEmpty()) return Long.MAX_VALUE
        val reset = resetAt(target.scope, target.activity, target.slice, TrackerViewMode.SESSION)
        return if (observedAt < reset) reset - 1 else Long.MAX_VALUE
    }

    private fun resetAt(scope: TrackingScope, activity: Activity, slice: String?, mode: TrackerViewMode): Long {
        val all = resetTimes[TrackerViewTarget(activity, ALL, mode, scope)] ?: 0L
        val specific = slice?.let { resetTimes[TrackerViewTarget(activity, it, mode, scope)] } ?: 0L
        return maxOf(all, specific)
    }

    internal fun recordItemCost(
        scope: TrackingScope,
        activity: Activity,
        slice: String,
        key: String,
        amount: Int,
        observedAt: Long,
    ) = recordSettledItemCost(scope, activity, slice, key, amount, observedAt, allowClosing = false)

    internal fun recordSettledItemCost(
        scope: TrackingScope,
        activity: Activity,
        slice: String,
        key: String,
        amount: Int,
        observedAt: Long,
        allowClosing: Boolean,
    ) {
        if (!canWrite(scope, allowClosing) || amount <= 0) return
        if (observedAt < resetAt(scope, activity, slice, TrackerViewMode.TOTAL)) return
        val bucket = storage(activity, slice, scope)
        if (observedAt >= resetAt(scope, activity, slice, TrackerViewMode.SESSION)) {
            bucket.sessionCosts.merge(key, amount.toLong(), Long::plus)
        }
        bucket.totalCosts.merge(key, amount.toLong(), Long::plus)
        Debug.decision("[cost] booked $key x$amount -> $slice")
        saveContentChange(scope)
    }

    internal fun recordSlayerCoinCost(
        scope: TrackingScope, slice: String, amount: Double, estimated: Boolean, receivedAtMs: Long,
    ) {
        if (TrackingEnvironment.captureScope != scope || slice == SlayerType.RIFTSTALKER.questName ||
            !amount.isFinite() || amount == 0.0
        ) return
        if (receivedAtMs < resetAt(scope, Activity.SLAYER, slice, TrackerViewMode.TOTAL)) return
        val bucket = storage(Activity.SLAYER, slice, scope)
        if (receivedAtMs >= resetAt(scope, Activity.SLAYER, slice, TrackerViewMode.SESSION)) {
            bucket.sessionCoinsSpent += amount
            if (estimated) bucket.sessionEstimatedSlayerFees++
        }
        bucket.totalCoinsSpent += amount
        if (estimated) bucket.totalEstimatedSlayerFees++
        saveContentChange(scope)
    }

    private fun bucketEntries(bucket: BucketData): Triple<Map<String, Long>, Long, Long> = when (viewMode) {
        TrackerViewMode.SESSION -> Triple(bucket.sessionItems, bucket.sessionElapsedSeconds, bucket.sessionBosses)
        TrackerViewMode.TOTAL -> Triple(bucket.totalItems, bucket.totalElapsedSeconds, bucket.totalBosses)
    }

    /**
     * Item counts, seconds and boss kills of one slice. [ALL] merges the pre-split bucket with
     * every per-type bucket so history imported before the split still shows up.
     */
    private fun entries(activity: Activity, filter: String): Triple<Map<String, Long>, Long, Long> {
        val types = subTypes(activity)
        if (types == null) return bucketEntries(data()?.bucket(activity.bucketKey) ?: BucketData())
        if (filter != ALL) return bucketEntries(costBuckets(activity, filter).firstOrNull() ?: BucketData())

        val merged = mutableMapOf<String, Long>()
        var elapsed = 0L
        var bosses = 0L
        for (bucket in costBuckets(activity, ALL)) {
            val (items, seconds, kills) = bucketEntries(bucket)
            items.forEach { (key, amount) -> merged.merge(key, amount, Long::plus) }
            elapsed += seconds
            bosses += kills
        }
        return Triple(merged, elapsed, bosses)
    }

    private fun data(): SkbData? = PersistentDataManager.activeData

    private fun data(scope: TrackingScope): SkbData {
        check(TrackingEnvironment.scope == scope)
        return checkNotNull(data())
    }

    /**
     * Market price first (bazaar, then lowest bin), NPC sell price as the last resort.
     * An item is never worth less than what the NPC pays for it, so a crashed or missing
     * auction price cannot drag a row to zero.
     */
    private fun unitPrice(key: String): Double? {
        if (key == COINS_KEY) return 1.0
        if (!key.endsWith("+100") && !key.endsWith("+200")) {
            return withNpcFloor(key, PriceCache.price(key, priceMode))
        }

        val level1Key = key.substringBefore("+")
        val maxedPrice = PriceCache.price(key, priceMode) ?: return null
        val level1Price = PriceCache.price(level1Key, priceMode) ?: return null
        return (maxedPrice - level1Price).coerceAtLeast(0.0)
    }

    private fun withNpcFloor(key: String, price: Double?): Double? {
        val npc = ItemTable.getByKey(key)?.npcPrice ?: return price
        if (price == null) return npc
        return maxOf(price, npc)
    }

    private fun displayName(key: String): String {
        if (key == COINS_KEY) return "Coins"
        ItemTable.getByKey(key)?.let { return it.name }

        if (!key.endsWith("+100") && !key.endsWith("+200")) return key

        val level = key.substringAfterLast("+")
        val level1Key = key.substringBefore("+")
        val baseName = ItemTable.getByKey(level1Key)?.name ?: return key
        return baseName.replaceFirst("[Lvl 1]", "[Lvl $level]")
    }
}
