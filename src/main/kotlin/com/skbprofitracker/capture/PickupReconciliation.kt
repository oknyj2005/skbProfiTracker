package com.skbprofitracker.capture

import com.skbprofitracker.capture.PickupJournal.Kind

/** Quantities shared by the inventory scanner and delayed Sack batches on one connection. */
internal class PickupReconciliation {
    val buffer = CaptureBuffer()
    val journal = PickupJournal()
    val deliveries = NonLootDeliveries(journal::nextEvidence)
    private val deposits = SackDeposits(SACK_DEFER_MS, nextEvidence = journal::nextEvidence)
    private val sales = SackDeposits(SACK_DEFER_MS, SALE_WINDOW_MS, journal::nextEvidence)
    private val marketRemovals = SackDeposits(SACK_DEFER_MS, SALE_WINDOW_MS)
    private class PendingBulkSale(
        val id: Long,
        val source: BulkSaleSource?,
        val at: Long,
        var remaining: Int,
        var inferredSackBatch: Long? = null,
    )
    private val bulkSales = ArrayDeque<PendingBulkSale>()
    private var bulkSelection: Pair<BulkSaleSource, Long>? = null
    private val unknownCrafts = ArrayDeque<Long>()
    private val craftInputs = SackDeposits(SACK_DEFER_MS, SALE_WINDOW_MS, journal::nextEvidence)
    private val inventoryCraftInputs = SackDeposits(SACK_DEFER_MS, SALE_WINDOW_MS)
    private val miningRewards = SackDeposits(0L, nextEvidence = journal::nextEvidence)
    private var inventoryWorldStartedAt = Long.MIN_VALUE

    fun noteManualDeposit(key: String, amount: Int, now: Long) {
        deposits.record(key, amount, now)
    }

    fun noteSale(key: String, amount: Int, now: Long) = sales.record(key, amount, now)

    fun noteMarketRemoval(key: String, amount: Int, now: Long) = marketRemovals.record(key, amount, now)

    fun noteBulkSelection(source: BulkSaleSource, now: Long) {
        bulkSelection = source to now
    }

    fun noteBulkSale(sale: BulkSale, now: Long) {
        bulkSales.removeAll { now - it.at > SALE_WINDOW_MS }
        val selection = bulkSelection?.takeIf { now - it.second in 0..SALE_WINDOW_MS }
        bulkSelection = null
        bulkSales.addLast(PendingBulkSale(journal.nextEvidence(), sale.source ?: selection?.first, now, sale.amount))
    }

    fun matchSale(key: String, amount: Int, receivedAt: Long, window: Long, batch: Long = 0): Int {
        val inventory = trace(Kind.SALE, key, batch, "inventory")
        val sack = trace(Kind.SALE, key, batch, "sack")
        // Each bulk receipt has its own scan boundary. A 4-tick inventory scan
        // can observe a removal just after the corresponding chat confirmation.
        val start = receivedAt - matchWindow(window)
        var unmatched = 0
        var namedInventory = 0
        val iterator = bulkSales.iterator()
        while (iterator.hasNext()) {
            val sale = iterator.next()
            if (sale.source == BulkSaleSource.SACK || sale.at !in start..(receivedAt + SACK_DEFER_MS)) continue
            val end = minOf(sale.at + INVENTORY_SCAN_MS, receivedAt + SACK_DEFER_MS)
            unmatched += marketRemovals.takeBetween(key, Int.MAX_VALUE - unmatched, start, end)
            val prior = sales.takeBetween(key, unmatched, start, sale.at, inventory)
            namedInventory += prior
            unmatched -= prior
            val used = minOf(unmatched, sale.remaining)
            if (used == 0) continue
            sale.remaining -= used
            unmatched -= used
            inventory?.invoke(sale.id, used, sale.remaining)
            if (sale.remaining == 0) iterator.remove()
        }
        unmatched += marketRemovals.take(key, Int.MAX_VALUE - unmatched, receivedAt, window)
        val later = sales.take(key, unmatched, receivedAt, window, inventory)
        namedInventory += later
        matchBulkSale(BulkSaleSource.INVENTORY, unmatched - later, receivedAt, window, inventory)
        val named = sales.take(key, amount, receivedAt, window, sack)
        return named + matchBulkSale(BulkSaleSource.SACK, amount - named, receivedAt, window, sack, inferSack = namedInventory == 0)
    }

    private fun matchBulkSale(
        source: BulkSaleSource, amount: Int, receivedAt: Long, window: Long, onMatch: ((Long, Int, Int) -> Unit)?, inferSack: Boolean = true,
    ): Int {
        var remaining = amount
        val start = receivedAt - matchWindow(window)
        val iterator = bulkSales.iterator()
        while (remaining > 0 && iterator.hasNext()) {
            val sale = iterator.next()
            if ((sale.source != null && sale.source != source) || sale.at !in start..(receivedAt + SACK_DEFER_MS)) continue
            if (sale.source == null && source == BulkSaleSource.SACK) {
                // Use the signed window when available. Without one require close timing.
                // Its unused count could belong to other inventory items.
                val lookback = if (window > 0) minOf(window + UNKNOWN_BULK_SLOP_MS, MAX_INFERRED_WINDOW_MS)
                    else UNKNOWN_BULK_LINK_MS
                if (!inferSack || receivedAt - sale.at > lookback) continue
                if (sale.inferredSackBatch != null && sale.inferredSackBatch != receivedAt) continue
                sale.inferredSackBatch = receivedAt
            }
            val matched = minOf(remaining, sale.remaining)
            sale.remaining -= matched
            remaining -= matched
            onMatch?.invoke(sale.id, matched, sale.remaining)
            if (sale.remaining == 0) iterator.remove()
        }
        return amount - remaining
    }

    fun noteCraft(keys: Set<String>, amount: Int, ingredient: Pair<String, Int>?, now: Long) {
        deliveries.record(keys, amount, now, canEnterSack = true, origin = "craft")
        if (ingredient == null) {
            unknownCrafts.removeAll { now - it > SALE_WINDOW_MS }
            unknownCrafts.addLast(now)
        } else {
            val (key, ratio) = ingredient
            craftInputs.record(key, (amount.toLong() * ratio).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), now)
        }
    }

    fun noteInventoryCraftInput(key: String, amount: Int, now: Long) = inventoryCraftInputs.record(key, amount, now)

    fun matchCraftInput(key: String, amount: Int, receivedAt: Long, window: Long, batch: Long = 0): Int {
        val fromInventory = inventoryCraftInputs.take(key, Int.MAX_VALUE, receivedAt, window)
        craftInputs.take(key, fromInventory, receivedAt, window, trace(Kind.CRAFT_INPUT, key, batch, "inventory"))
        return craftInputs.take(key, amount, receivedAt, window, trace(Kind.CRAFT_INPUT, key, batch, "sack"))
    }

    fun mayHaveUnknownCraftInput(receivedAt: Long, window: Long): Boolean =
        unknownCrafts.any { it in (receivedAt - matchWindow(window))..(receivedAt + SACK_DEFER_MS) }

    private fun matchWindow(window: Long): Long = (window + SACK_DELIVERY_SLOP_MS).coerceAtMost(SALE_WINDOW_MS)

    var recipe: (String) -> Pair<String, Int>? = { null }

    fun noteMiningReward(key: String, amount: Int, now: Long) = miningRewards.record(key, amount, now)

    fun onWorldChanged(now: Long) {
        inventoryWorldStartedAt = now
    }

    fun matchInventoryReward(key: String, amount: Int, observedAt: Long): Int {
        val direct = miningRewards.takeBetween(
            key, amount, maxOf(inventoryWorldStartedAt, observedAt - REWARD_INVENTORY_LAG_MS),
            observedAt + NonLootDeliveries.INVENTORY_WAIT_MS,
        ) { id, used, left -> journal.add(Kind.REWARD, key, used.toLong(), evidence = id, remaining = left, detail = "inventory") }
        return direct + miningRewards.takeProducts(key, amount - direct,
            maxOf(inventoryWorldStartedAt, observedAt - REWARD_INVENTORY_LAG_MS),
            observedAt + NonLootDeliveries.INVENTORY_WAIT_MS, recipe)
    }

    private fun rewardStart(receivedAt: Long, window: Long): Long {
        val advertised = receivedAt - window.coerceIn(0L, REWARD_SACK_WINDOW_MS)
        // A window entirely in a new world must not spend old-world rewards.
        val extended = receivedAt - (window.coerceIn(0L, REWARD_SACK_WINDOW_MS) + SACK_DELIVERY_SLOP_MS)
            .coerceAtMost(REWARD_SACK_WINDOW_MS)
        return if (advertised < inventoryWorldStartedAt) extended else maxOf(inventoryWorldStartedAt, extended)
    }

    /** Expand a single unmatched product when its ingredients include a partial reward.
     * The caller settles the inputs normally so mixed raw tiers share one balance. */
    fun hasRewardInput(key: String, observed: Long, window: Long? = null): Boolean {
        val start = if (window == null) maxOf(inventoryWorldStartedAt, observed - REWARD_INVENTORY_LAG_MS)
            else rewardStart(observed, window)
        val end = if (window == null) observed + NonLootDeliveries.INVENTORY_WAIT_MS else observed
        var current = key
        repeat(5) {
            current = recipe(current)?.first ?: return false
            if (miningRewards.available(current, start, end) > 0) return true
        }
        return false
    }

    fun matchGain(key: String, amount: Int, receivedAt: Long, window: Long, now: Long, batch: Long = 0): Int {
        val deposited = deposits.take(key, amount, receivedAt, window, trace(Kind.DEPOSIT, key, batch))
        val available = amount - deposited
        val remainder = available - deliveries.takeSack(key, available, receivedAt, window) { id, used, left, origin ->
            if (batch != 0L) journal.add(PickupJournal.Kind.SACK_DELIVERY, key, used.toLong(), batch, id, left, origin)
        }
        val reward = miningRewards.takeBetween(
            key, remainder, rewardStart(receivedAt, window), receivedAt,
            trace(Kind.REWARD, key, batch, "sack"),
        )
        return remainder - reward - miningRewards.takeProducts(key, remainder - reward,
            rewardStart(receivedAt, window), receivedAt, recipe)
    }

    private fun trace(kind: Kind, key: String, batch: Long, detail: String? = null): ((Long, Int, Int) -> Unit)? {
        if (batch == 0L) return null
        return { id, used, left -> journal.add(kind, key, used.toLong(), batch, id, left, detail) }
    }

    companion object {
        const val SACK_DEFER_MS = 600L
        private const val SALE_WINDOW_MS = 35_000L
        private const val UNKNOWN_BULK_SLOP_MS = 1_000L
        private const val MAX_INFERRED_WINDOW_MS = 30_000L
        private const val INVENTORY_SCAN_MS = 200L
        private const val UNKNOWN_BULK_LINK_MS = 2_500L
        private const val REWARD_INVENTORY_LAG_MS = 1_500L
        private const val REWARD_SACK_WINDOW_MS = 60_000L
    }
}
