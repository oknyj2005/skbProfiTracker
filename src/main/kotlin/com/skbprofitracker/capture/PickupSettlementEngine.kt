package com.skbprofitracker.capture

/** Orders delayed inventory and Sack observations on one tracking connection. */
internal class PickupSettlementEngine<T : Any, S : Any, C : Any>(
    private val cutoff: (T, Long) -> Long = { _, _ -> Long.MAX_VALUE },
) {
    data class InventoryGain<T>(val key: String, var amount: Int, val at: Long, val target: T?,
        val stashScreen: Boolean = false, val matchRemovals: Boolean = false, val parentDecrease: Int = 0,
        val page: Long? = null, val waitMs: Long = NonLootDeliveries.INVENTORY_WAIT_MS, val sackCandidate: Boolean = false,
        var matchedStash: Int = 0, val reserved: Boolean = false, val transaction: Boolean = false,
    ) {
        val deliveryCandidate get() = page == null && !stashScreen && !sackCandidate
    }
    fun evidenceThrough(gain: InventoryGain<T>) =
        if (gain.transaction || gain.stashScreen) gain.at + NonLootDeliveries.TRANSACTION_MS
        else gain.target?.let { cutoff(it, gain.at) } ?: Long.MAX_VALUE

    private class DeferredSack<S>(val batch: S, val at: Long, val withdrawals: Set<String>)
    /** A ledger-backed correction mutates the receipt during commit. Never spend it twice. */
    interface LedgerEvidence { val unmatched: Long }

    private class RecentCredit<C>(val key: String, val credit: C, amount: Long, val at: Long) {
        // Plain IDs used by the standalone scanner have no ledger of their own.
        private var standalone = if (credit is LedgerEvidence) 0L else amount
        val remaining get() = (credit as? LedgerEvidence)?.unmatched ?: standalone
        fun committed(amount: Long) {
            if (credit !is LedgerEvidence) standalone -= amount
        }
    }

    private val inventory = ArrayDeque<InventoryGain<T>>()
    private val sacks = ArrayDeque<DeferredSack<S>>()
    private val credits = ArrayDeque<RecentCredit<C>>()

    fun queueInventory(key: String, amount: Int, observedAt: Long, target: T?,
        stashScreen: Boolean = false, matchRemovals: Boolean = false, parentDecrease: Int = 0,
        page: Long? = null, waitMs: Long = NonLootDeliveries.INVENTORY_WAIT_MS, sackCandidate: Boolean = false,
        matchedStash: Int = 0, reserved: Boolean = false, transaction: Boolean = false,
    ) {
        if (amount > 0) inventory.addLast(
            InventoryGain(key, amount, observedAt, target, stashScreen, matchRemovals, parentDecrease,
                page, waitMs, sackCandidate, matchedStash, reserved, transaction),
        )
    }

    fun queueSack(batch: S, receivedAt: Long, withdrawals: Set<String> = emptySet()) {
        sacks.addLast(DeferredSack(batch, receivedAt, withdrawals))
    }

    fun tick(
        now: Long,
        applyInventory: (InventoryGain<T>, Long) -> Unit,
        applySack: (S, Long) -> Unit,
        scanInventory: () -> Boolean,
    ): Boolean {
        // Inventory deliveries already ready can consume receipts before a delayed Sack batch.
        // Give signed withdrawals priority over still-pending Sack gains.
        while (true) {
            val next = sacks.firstOrNull() ?: break
            if (now - next.at < PickupReconciliation.SACK_DEFER_MS) break
            sacks.removeFirst()
            settleInventory(now, applyInventory, beforeSack = true)
            applySack(next.batch, now)
        }
        val scanned = scanInventory()
        if (scanned) settleInventory(now, applyInventory)
        // The inventory and both receipts already confirmed a mixed arrival.
        // A missed scan must not extend its reservation into the next loot window.
        else if (inventory.isNotEmpty()) settleInventory(now, applyInventory, beforeSack = false, reservedOnly = true)
        return scanned
    }

    /** Closing an inventory screen also requests settlement without advancing the Sack queue. */
    fun settleInventory(now: Long, apply: (InventoryGain<T>, Long) -> Unit) =
        settleInventory(now, apply, beforeSack = false)

    private fun settleInventory(
        now: Long, apply: (InventoryGain<T>, Long) -> Unit, beforeSack: Boolean, reservedOnly: Boolean = false,
    ) {
        if (inventory.isEmpty()) return
        val pending = inventory.iterator()
        while (pending.hasNext()) {
            val gain = pending.next()
            if (reservedOnly && !gain.reserved) continue
            if ((beforeSack && gain.sackCandidate) || now - gain.at < gain.waitMs) continue
            if (gain.sackCandidate && sacks.any { gain.key in it.withdrawals && it.at - gain.at in -600..15_000 }) continue
            pending.remove()
            apply(gain, now)
        }
    }

    private inline fun consume(key: String, amount: Int, take: (InventoryGain<T>, Int) -> Int): Int {
        var left = amount
        val iterator = inventory.iterator()
        while (left > 0 && iterator.hasNext()) {
            val gain = iterator.next()
            if (gain.key != key) continue
            val limit = minOf(left, gain.amount)
            val used = take(gain, limit)
            require(used in 0..limit)
            gain.amount -= used
            left -= used
            if (gain.amount == 0) iterator.remove()
        }
        return amount - left
    }

    fun matchWithdrawal(key: String, quantity: Int, now: Long) = consume(key, quantity) { gain, limit ->
        if (gain.sackCandidate && now <= evidenceThrough(gain) && now - gain.at in -600L..15_000L) limit else 0
    }

    fun matchDeliveries(key: String, amount: Int, take: (InventoryGain<T>, Int) -> Int) =
        consume(key, amount) { gain, limit -> if (gain.deliveryCandidate) take(gain, limit) else 0 }

    // Prefer a visible Stash move, then the most recent inventory change for /pickupstash.
    // A confirmed quantity leaves the queue before any later receipt can claim it.
    fun matchStash(key: String, amount: Int, now: Long, namedAt: Long? = null): Int {
        var left = amount
        for (screen in listOf(true, false)) {
            val iterator = inventory.listIterator(inventory.size)
            while (left > 0 && iterator.hasPrevious()) {
                val gain = iterator.previous()
                if (gain.reserved || gain.key != key || gain.stashScreen != screen || (!screen && !gain.deliveryCandidate) ||
                    now - gain.at !in 0..NonLootDeliveries.TRANSACTION_MS) continue
                val cutoff = evidenceThrough(gain)
                if (now > cutoff && (namedAt == null || namedAt > cutoff || now - namedAt !in 0..NonLootDeliveries.TRANSACTION_MS)) continue
                val used = minOf(left, gain.amount)
                gain.amount -= used
                gain.matchedStash += used
                left -= used
                if (gain.amount == 0) iterator.remove()
            }
        }
        return amount - left
    }

    fun pendingStash(now: Long, matches: (String) -> Boolean) = inventory.any {
        !it.reserved && (it.stashScreen || it.deliveryCandidate) &&
            now - it.at in 0..NonLootDeliveries.TRANSACTION_MS && matches(it.key)
    }

    fun stashCredits(now: Long, matches: (C) -> Boolean): List<Pair<C, Long>> {
        pruneCredits(now)
        return credits.mapNotNull { if (it.remaining > 0 && matches(it.credit)) it.credit to it.remaining else null }
    }

    fun pendingQuantity(key: String, start: Long, end: Long): Long = inventory.sumOf {
        // Mixed arrivals are already assigned. Later receipts cannot reserve them again.
        if (!it.reserved && it.key == key && it.at in start..end && it.deliveryCandidate && end <= evidenceThrough(it)) it.amount.toLong() else 0L
    }

    /** Leave the old world with all observed deltas still attached to their original
     * page. The caller must use the original observation time and target. */
    fun drainWorld(onCreditCleared: (C) -> Unit = {}, consume: (InventoryGain<T>) -> Unit) {
        while (inventory.isNotEmpty()) consume(inventory.removeFirst())
        for (entry in credits) if (entry.remaining > 0) onCreditCleared(entry.credit)
        credits.clear()
    }

    /** Snapshot the unspent evidence, never the original (possibly already reversed) amount. */
    fun availableCredits(key: String, now: Long, matches: (C) -> Boolean): List<Pair<C, Long>> {
        pruneCredits(now)
        return credits.mapNotNull {
            if (it.key == key && now - it.at <= UNDO_WINDOW_MS && it.remaining > 0 && matches(it.credit)) it.credit to it.remaining else null
        }
    }

    /** The caller supplies a precomputed allocation. A rejected ledger transaction
     * cannot invalidate evidence or consume part of a delivery. */
    fun commitCorrections(key: String, parts: Map<C, Long>, commit: () -> Boolean): Boolean {
        if (parts.isEmpty()) return false
        val selected = credits.filter { it.key == key && it.credit in parts }
        if (selected.size != parts.size || selected.any { parts.getValue(it.credit) !in 1..it.remaining }) return false
        if (!commit()) return false
        for (entry in selected) entry.committed(parts.getValue(entry.credit))
        return true
    }

    fun reverseUnique(key: String, amount: Long, now: Long, matches: (C) -> Boolean, allowMixed: Boolean = false, windowMs: Long = UNDO_WINDOW_MS, reverse: (C, Long) -> Long): Long {
        if (amount <= 0) return 0
        pruneCredits(now)
        val entry = credits.singleOrNull { it.key == key && now - it.at <= windowMs && (it.remaining == amount || (allowMixed && it.remaining > amount)) && matches(it.credit) } ?: return 0
        val used = reverse(entry.credit, amount)
        if (used > 0) entry.committed(used)
        return used
    }

    fun rememberCredit(key: String, amount: Long, bookedAt: Long, credit: C) {
        pruneCredits(bookedAt)
        credits.addLast(RecentCredit(key, credit, amount, bookedAt))
    }

    fun reverseRecent(key: String, amount: Long, now: Long, matches: (C) -> Boolean, reverse: (C, Long) -> Long): Long {
        pruneCredits(now)
        var left = amount
        while (left > 0) {
            val index = credits.indexOfLast { it.key == key && now - it.at <= UNDO_WINDOW_MS && it.remaining > 0 && matches(it.credit) }
            if (index < 0) break
            val entry = credits[index]
            val used = reverse(entry.credit, minOf(left, entry.remaining))
            if (used <= 0) break
            left -= used
            entry.committed(used)
            if (entry.remaining == 0L) credits.removeAt(index)
        }
        return amount - left
    }

    private fun pruneCredits(now: Long) {
        while (credits.firstOrNull()?.let { now - it.at > NonLootDeliveries.SACK_DELAY_MS } == true) credits.removeFirst()
    }

    private companion object {
        const val UNDO_WINDOW_MS = 15_000L
    }
}
