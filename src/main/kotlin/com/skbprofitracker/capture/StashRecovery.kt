package com.skbprofitracker.capture

/** Recovers a named, measured pickup only after an observed empty stash and an active overflow. */
internal class StashRecovery<T : Any> {
    enum class Storage { ITEM, MATERIAL }
    data class Pickup(val storage: Storage, val amount: Int?, val emptied: Boolean)
    data class Recovered<T>(val name: String, val amount: Int, val target: T, val observedAt: Long)

    private class Overflow<T>(val target: T, val at: Long)
    private val emptyBaseline = mutableSetOf<Storage>()
    private val overflows = mutableMapOf<Storage, Overflow<T>>()
    private var retrievedName: String? = null
    private var mixedNames = false
    private val names = linkedSetOf<String>()
    fun recentNames(now: Long) = if (now - retrievedAt in 0..PICKUP_BLOCK_MS) names.toList() else emptyList()
    fun pendingRecovery(storage: Storage, now: Long): Recovered<T>? {
        val overflow = overflows[storage] ?: return null
        if (now - overflow.at !in 0..OVERFLOW_WINDOW_MS) return null
        return Recovered(recentNames(now).singleOrNull() ?: return null, 0, overflow.target, overflow.at)
    }
    private var retrievedAt = 0L
    val hasOverflow: Boolean get() = overflows.isNotEmpty()

    fun expire(now: Long) {
        if (overflows.isEmpty()) return
        val entries = overflows.entries.iterator()
        while (entries.hasNext()) {
            val (storage, overflow) = entries.next()
            if (now - overflow.at <= OVERFLOW_WINDOW_MS) continue
            emptyBaseline.remove(storage)
            entries.remove()
        }
    }

    fun onOverflow(storage: Storage, target: T?, now: Long) {
        if (target == null) {
            emptyBaseline.remove(storage)
            overflows.remove(storage)
        } else if (storage in emptyBaseline) {
            val previous = overflows[storage]
            if (previous != null && previous.target != target) {
                emptyBaseline.remove(storage)
                overflows.remove(storage)
            } else if (previous == null) {
                overflows[storage] = Overflow(target, now)
            }
        }
    }

    fun validateTarget(target: T?) {
        val entries = overflows.entries.iterator()
        while (entries.hasNext()) {
            val (storage, overflow) = entries.next()
            if (overflow.target == target) continue
            emptyBaseline.remove(storage)
            entries.remove()
        }
    }

    fun onRetrievedName(name: String, now: Long) {
        if (now - retrievedAt > PICKUP_BLOCK_MS) {
            names.clear()
            retrievedName = null
            mixedNames = false
        }
        names.add(name)
        val previous = retrievedName
        if (previous == null) retrievedName = name
        else if (!previous.equals(name, ignoreCase = true)) mixedNames = true
        retrievedAt = now
    }

    fun onPickup(pickup: Pickup, now: Long, onTransfer: (String, Int) -> Unit = { _, _ -> }): Recovered<T>? {
        val name = retrievedName.takeIf { !mixedNames && now - retrievedAt in 0..PICKUP_BLOCK_MS }
        names.clear()
        retrievedName = null
        mixedNames = false
        val overflow = overflows.remove(pickup.storage)
        emptyBaseline.remove(pickup.storage)
        if (pickup.emptied) emptyBaseline.add(pickup.storage)
        val amount = pickup.amount ?: return null
        if (name == null) return null
        onTransfer(name, amount)
        if (overflow == null || now - overflow.at !in 0..OVERFLOW_WINDOW_MS) return null
        return Recovered(name, amount, overflow.target, overflow.at)
    }

    fun invalidate(keepPickupName: Boolean = false) {
        emptyBaseline.clear()
        overflows.clear()
        if (keepPickupName) return
        names.clear()
        retrievedName = null
        mixedNames = false
    }

    companion object {
        private const val PICKUP_BLOCK_MS = 2_000L
        private const val OVERFLOW_WINDOW_MS = 60_000L
        private val overflow = Regex("""^One or more items didn't fit in your inventory and were added to your (item|material) stash!.*$""")
        private val pickup = Regex("""^You picked up (all|[\d,]+) items? from your (item|material) stash!$""")
        private val repeated = Regex("""\s+\(x[\d,]+\)$""")

        fun overflowStorage(text: String): Storage? =
            overflow.matchEntire(text.trim())?.groupValues?.get(1)?.let(::storage)

        fun retrievedName(text: String): String? =
            text.trim().takeIf { it.startsWith("From stash: ") }?.substringAfter("From stash: ")
                ?.replace(repeated, "")?.trim()?.takeIf { it.isNotEmpty() }

        fun pickup(text: String): Pickup? {
            val (count, store) = pickup.matchEntire(text.trim().replace(repeated, ""))?.destructured ?: return null
            if (count == "all") return Pickup(storage(store), amount = null, emptied = true)
            val amount = count.replace(",", "").toIntOrNull()?.takeIf { it > 0 } ?: return null
            return Pickup(storage(store), amount, emptied = false)
        }

        private fun storage(name: String): Storage = if (name == "material") Storage.MATERIAL else Storage.ITEM
    }
}

/** A stash summary without a reliable item breakdown cannot allocate quantities. */
internal class StashTransfers(nextEvidence: () -> Long) {
    // A slot refresh normally arrives on the next 200 ms inventory scan.
    private companion object { const val FIRST_SYNC_MS = 400L }
    private val pickups = SackDeposits(NonLootDeliveries.INVENTORY_WAIT_MS, 4_200L, nextEvidence)
    private var unresolvedAt: Long? = null
    private var unresolvedScan: Long? = null
    class Unknown(val at: Long, val itemStash: Boolean, var scan: Long? = null)
    private val unknownKeys = mutableMapOf<String, Unknown>()
    fun unknown(key: String, at: Long, itemStash: Boolean) {
        unknownKeys.entries.removeIf { at - it.value.at > 4200 }
        unknownKeys[key] = Unknown(at, itemStash)
    }

    // "all" has no count. Bind it to one inventory update and its adjacent split,
    // including both the compacted product and the raw remainder in either order.
    fun consumeUnknown(key: String, observed: Long, recipe: (String) -> Pair<String, Int>?): Pair<String, Unknown>? {
        var current = key
        repeat(5) {
            val notice = unknownKeys[current]
            if (notice != null && observed - notice.at in -NonLootDeliveries.TRANSACTION_MS..3000L &&
                (notice.scan == null || observed - notice.scan!! in -200L..200L)) {
                if (notice.scan == null) notice.scan = observed
                return current to notice
            }
            current = recipe(current)?.first ?: return null
        }
        return null
    }

    fun compacted(key: String, products: Int, at: Long, through: Long, recipe: (String) -> Pair<String, Int>?) =
        pickups.takeProducts(key, products, at - 3000, minOf(through, at + NonLootDeliveries.TRANSACTION_MS), recipe)
    var onUnknownIcon: ((String, Int) -> Unit)? = null
    private class Transfer(
        val at: Long, val remaining: MutableMap<String, Int>, var snapshot: Long? = null,
        val icons: MutableMap<String, Long?> = mutableMapOf(), val paged: Boolean = false,
        var firstBatch: Long? = null,
    )
    private val transfers = ArrayDeque<Transfer>()
    private val pageLosses = mutableListOf<Transfer>()
    private val pickupNotices = SackDeposits(0L, 2_000L)

    private fun expire(at: Long) {
        transfers.removeAll { at - it.at > 35_600L }
        pageLosses.removeAll { at - it.at > 4_200L }
    }

    fun observeDecrease(key: String, amount: Int, at: Long) {
        expire(at)
        val left = amount - pickupNotices.takeBetween(key, amount, at - 2_000, at)
        if (left <= 0) return
        // One GUI snapshot may report several keys. Later clicks belong to a new operation.
        val transfer = transfers.lastOrNull()?.takeIf {
            at - it.at in 0..FIRST_SYNC_MS && (it.snapshot == at || it.remaining.isEmpty())
        }
        if (transfer != null) {
            transfer.snapshot = at
            transfer.remaining.merge(key, left, Int::plus)
        } else pageLosses.add(Transfer(at, mutableMapOf(key to left)))
    }

    private fun consumePage(key: String, amount: Int, at: Long): Int {
        var left = amount
        for (loss in pageLosses) {
            if (loss.at - at !in -2_000L..2_000L) continue
            val stock = loss.remaining[key] ?: continue
            val used = minOf(stock, left)
            loss.remaining[key] = stock - used
            left -= used
            if (left == 0) break
        }
        return amount - left
    }

    data class SackMatch(val moved: Map<String, Int>, val includesUnknown: Boolean)

    fun consumeSackBatch(receivedAt: Long, window: Long, available: Map<String, Int>? = null): SackMatch? {
        expire(receivedAt)
        val moved = mutableMapOf<String, Int>()
        var matched = false
        var includesUnknown = false
        val iterator = transfers.iterator()
        while (iterator.hasNext()) {
            val transfer = iterator.next()
            if (!overlaps(transfer.at, receivedAt, window)) continue
            if (transfer.firstBatch?.let { receivedAt - it > NonLootDeliveries.TRANSACTION_MS } == true &&
                transfer.remaining.values.none { it > 0 }) {
                iterator.remove()
                continue
            }
            if (available != null && available.values.none { it > 0 }) continue
            matched = true
            if (transfer.paged) {
                // Unseen pages supply no breakdown. Keep split batches under review.
                includesUnknown = true
                if (transfer.firstBatch == null) transfer.firstBatch = receivedAt
                transfer.remaining.clear()
                continue
            }
            if (transfer.icons.isNotEmpty()) {
                // Each icon can arrive in a different batch. Only a positive,
                // unexplained quantity opens that icon's split-report window.
                val icons = transfer.icons.iterator()
                while (icons.hasNext()) {
                    val icon = icons.next()
                    val key = icon.key
                    transfer.remaining.remove(key)
                    val first = icon.value
                    if (first != null && receivedAt - first > NonLootDeliveries.TRANSACTION_MS) {
                        icons.remove()
                        continue
                    }
                    val units = available?.get(key)?.takeIf { it > 0 } ?: continue
                    if (first == null) icon.setValue(receivedAt)
                    moved[key] = units
                    onUnknownIcon?.invoke(key, units)
                }
                if (transfer.remaining.isEmpty()) {
                    if (transfer.icons.isEmpty()) iterator.remove()
                    continue
                }
            }
            if (transfer.remaining.isEmpty()) {
                includesUnknown = true
                iterator.remove()
                continue
            }
            for ((key, stock) in transfer.remaining) {
                val used = if (available == null) stock else minOf(stock, (available[key] ?: 0) - (moved[key] ?: 0))
                moved.merge(key, used, Int::plus)
                transfer.remaining[key] = stock - used
            }
            if (transfer.icons.isEmpty() && transfer.remaining.values.all { it == 0 }) iterator.remove()
        }
        return if (matched) SackMatch(moved, includesUnknown) else null
    }

    fun clear() {
        pickups.clear()
        transfers.clear()
        pageLosses.clear()
        pickupNotices.clear()
        unresolvedAt = null
        unknownKeys.clear()
        unresolvedScan = null
    }

    fun pickup(key: String, amount: Int, at: Long, matched: Int = 0): Long {
        expire(at)
        val unobserved = amount - consumePage(key, amount, at)
        if (unobserved > 0) pickupNotices.record(key, unobserved, at)
        return pickups.record(key, amount - matched, at)
    }

    fun balance(key: String, id: Long) = pickups.balance(key, id)
    fun discard(key: String, id: Long) = pickups.discard(key, id)

    fun matchIncoming(key: String, amount: Int, at: Long, screen: Boolean, onMatch: (Long, Int, Int) -> Unit) =
        pickups.takeBetween(key, amount, at - if (screen) 4_200L else 3_000L, at, onMatch)

    fun unresolved(at: Long) {
        unresolvedScan = null
        unresolvedAt = at
    }

    @JvmOverloads
    fun toSacks(at: Long, details: Map<String, Int> = emptyMap(), icons: Set<String> = emptySet(), paged: Boolean = false) {
        expire(at)
        val remaining = details.toMutableMap()
        for (loss in pageLosses) {
            if (at - loss.at !in 0..2_000) continue
            for ((key, amount) in loss.remaining) if (amount > 0) remaining.merge(key, amount, Int::plus)
        }
        pageLosses.clear()
        val unmeasured = icons.toMutableSet()
        if (details.isEmpty()) unmeasured.addAll(remaining.filterValues { it == 1 }.keys)
        transfers.addLast(Transfer(at, remaining, icons = unmeasured.associateWithTo(mutableMapOf()) { null }, paged = paged))
    }

    fun overlapsSack(receivedAt: Long, window: Long): Boolean =
        transfers.any { overlaps(it.at, receivedAt, window) }

    private fun overlaps(at: Long, receivedAt: Long, window: Long): Boolean {
        val lookback = if (window <= 0) 35_000L else maxOf(window, minOf(window + SACK_DELIVERY_SLOP_MS, 35_000L))
        return at in (receivedAt - lookback)..(receivedAt + PickupReconciliation.SACK_DEFER_MS)
    }

    /** Null means the quantity cannot be attributed safely. */
    fun remainder(
        key: String, amount: Int, observedAt: Long, stashScreen: Boolean = false,
        through: Long = Long.MAX_VALUE, onMatch: ((Long, Int, Int) -> Unit)? = null,
    ): Int? {
        val start = observedAt - if (stashScreen) 4_200L else 3_000L
        val end = minOf(through, observedAt + NonLootDeliveries.TRANSACTION_MS)
        val confirmed = pickups.takeBetween(key, amount, start, end, onMatch)
        val measured = if (stashScreen) consumePage(key, amount - confirmed, observedAt) else 0
        val moved = confirmed + measured
        if (moved == amount) return 0
        if (unresolvedAt?.let { it in start..end } == true && (unresolvedScan == null || unresolvedScan == observedAt)) {
            unresolvedScan = observedAt
            return null
        }
        return amount - moved
    }
}
