package com.skbprofitracker.capture

/**
 * In-flight bookkeeping for the inventory scanner.
 *
 * The clock is passed in on every call so the expiry rules can be replayed with fake time.
 */
class CaptureBuffer(
    private val pendingIncreaseMs: Long = 1_000L,
    private val removalCreditMs: Long = 10_000L,
    private val compactionPoolTtlMs: Long = 600_000L,
) {
    private class Bucket(var amount: Int, var atMs: Long, val compactionOnly: Boolean = false)

    private val removals = HashMap<String, ArrayDeque<Bucket>>()
    private val skipped = HashMap<String, Bucket>()
    // A removal-only report has two possible destinations. Spend its quantity once.
    private class Withdrawal(val raw: String, var amount: Int, val at: Long, var pool: String? = null, var ttl: Long = CONVERSION_MS)
    private val pendingWithdrawals = ArrayDeque<Withdrawal>()

    fun notePossibleConversion(pool: String, raw: String, amount: Int, now: Long, confirmed: Boolean = false) {
        // Attach the alternative explanation to the same balance as the withdrawal.
        val latest = pendingWithdrawals.lastOrNull()
        val entry = if (latest != null && latest.raw == raw && latest.amount == amount && latest.pool == null &&
            latest.at == now) latest else Withdrawal(raw, amount, now).also(pendingWithdrawals::addLast)
        entry.pool = pool
        if (confirmed) entry.ttl = compactionPoolTtlMs
    }

    fun pooledInputs(key: String, now: Long): Long {
        purgeCompactionInputs(now)
        return (compactionInputs[key]?.amount ?: 0).toLong() +
            pendingWithdrawals.sumOf { if (it.pool == key && now - it.at in 0..it.ttl) it.amount.toLong() else 0L }
    }

    /** Raw units the compactor ate in an earlier `[Sacks]` line. The product may only be
     *  reported in a later line, and by then the material was already credited. */
    private val compactionInputs = HashMap<String, Bucket>()

    val removalCount: Int get() = removals.size
    val compactionInputCount: Int get() = compactionInputs.size

    fun clear() {
        removals.clear()
        skipped.clear()
        pendingWithdrawals.clear()
        compactionInputs.clear()
    }

    // ---- compaction pool -------------------------------------------------------------

    data class SackCompaction(
        val remainingProducts: Int,
        val newlyAddedInputs: Int,
        val directRemoval: Int,
        val pooledRemoval: Int,
    )

    /**
     * Recover the new input from a signed sack batch. For example, +27 products at a ratio of 80
     * with a net removal of 2,100 means 60 new input units. The removed stock may predate either
     * ledger, so leave its existing credits in place and don't count its converted form.
     */
    fun reconcileSackCompaction(
        key: String,
        products: Int,
        ratio: Int,
        removed: Int,
        now: Long,
    ): SackCompaction {
        if (products <= 0 || ratio <= 0) return SackCompaction(products, 0, 0, 0)
        val required = products.toLong() * ratio
        val direct = minOf(removed.coerceAtLeast(0).toLong(), required).toInt()
        val remaining = (required - direct).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val pooled = if (remaining > 0) takeCompactionInput(key, remaining, now) else 0
        val used = if (remaining > pooled) takeWithdrawal(remaining - pooled, now, key, null) else 0
        return compaction(products, ratio, direct, pooled + used)
    }

    fun reconcileInventoryCompaction(
        parent: String,
        products: Int,
        ratio: Int,
        observedDecrease: Int,
        now: Long,
    ): SackCompaction {
        if (products <= 0 || ratio <= 0) return SackCompaction(products, 0, 0, 0)
        // Limit partial compensation to adjacent scans. Older removals still require a whole stack.
        val capacity = (products.toLong() * ratio).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val used = takeRemoval(parent, capacity, now, recentOnly = true)
        return compaction(products, ratio, used, 0)
    }

    private fun compaction(products: Int, ratio: Int, direct: Int, pooled: Int): SackCompaction {
        val matched = direct.toLong() + pooled
        if (matched == 0L) return SackCompaction(products, 0, 0, 0)

        val converted = 1L + (matched - 1L) / ratio
        val newlyAdded = converted * ratio - matched
        return SackCompaction(products - converted.toInt(), newlyAdded.toInt(), direct, pooled)
    }

    /** Remembers raw units that a compaction removed but whose product was not seen yet. */
    fun noteCompactionInput(key: String, amount: Int, now: Long) {
        if (amount <= 0) return
        purgeCompactionInputs(now)
        val existing = compactionInputs[key]
        if (existing == null) compactionInputs[key] = Bucket(amount, now) else existing.amount += amount
    }

    /** Keeps unmatched remainders in the pool until they can cover a whole product. */
    fun takeCompactionInput(
        key: String,
        requested: Int,
        now: Long,
        unitsPerProduct: Int = 1,
        alreadyMatched: Int = 0,
    ): Int {
        purgeCompactionInputs(now)
        val existing = compactionInputs[key] ?: return 0
        val offered = minOf(existing.amount, requested)
        val remainder = (offered.toLong() + alreadyMatched) % unitsPerProduct
        val used = (offered - remainder).coerceAtLeast(0L).toInt()
        existing.amount -= used
        if (existing.amount <= 0) compactionInputs.remove(key)
        return used
    }

    private fun purgeCompactionInputs(now: Long) {
        if (compactionInputs.isEmpty()) return
        compactionInputs.entries.removeIf { now - it.value.atMs > compactionPoolTtlMs }
    }

    // ---- removals ------------------------------------------------------------------------

    @JvmOverloads
    fun addRemoval(key: String, amount: Int, now: Long, compactionOnly: Boolean = false) {
        if (amount <= 0) return
        val queue = removals.getOrPut(key) { ArrayDeque() }
        // A gain may still be awaiting a late stash receipt when another removal arrives.
        while (queue.isNotEmpty() && now - queue.first().atMs > removalCreditMs + pendingIncreaseMs) queue.removeFirst()
        queue.addLast(Bucket(amount, now, compactionOnly))
    }

    private fun takeRemoval(key: String, upTo: Int, now: Long, unitSize: Int = 1, recentOnly: Boolean = false): Int {
        val queue = removals[key] ?: return 0
        while (queue.isNotEmpty() && now - queue.first().atMs > removalCreditMs) queue.removeFirst()
        if (queue.isEmpty()) {
            removals.remove(key)
            return 0
        }
        // Older input can explain complete products only. Leave any fraction in the queue.
        var limit = upTo
        if (unitSize > 1) {
            var available = 0L
            for (entry in queue) {
                if (entry.atMs > now) break
                if (!entry.compactionOnly) available += entry.amount
                if (available >= upTo) break
            }
            limit = minOf(available, upTo.toLong()).toInt() / unitSize * unitSize
            if (limit == 0) return 0
        }
        var left = limit
        val entries = queue.iterator()
        while (left > 0 && entries.hasNext()) {
            val entry = entries.next()
            if (entry.atMs > now) break
            if (entry.compactionOnly && !recentOnly) continue
            if (recentOnly && now - entry.atMs > 400L) continue
            val used = minOf(entry.amount, left)
            entry.amount -= used
            left -= used
            if (entry.amount == 0) entries.remove()
        }
        if (queue.isEmpty()) removals.remove(key)
        return limit - left
    }

    /**
     * How much of [amount] remains after accounting for earlier removals. [compaction] maps a compacted item to
     * its parent and ratio (`Enchanted Mithril -> Mithril to 160`) so a whole block can be
     * explained by the stack that was consumed to make it.
     */
    fun takeCredit(
        key: String,
        amount: Int,
        now: Long,
        compaction: (String) -> Pair<String, Int>? = { null },
    ): Int {
        val remaining = amount - takeRemoval(key, amount, now)
        if (remaining <= 0) return 0

        val (parentKey, ratio) = compaction(key) ?: return remaining
        if (ratio <= 0) return remaining
        val needed = (ratio.toLong() * remaining).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        return remaining - takeRemoval(parentKey, needed, now, unitSize = ratio) / ratio
    }

    // ---- withdrawals ignored while the sacks screen was open -------------------------------

    fun noteSkipped(key: String, amount: Int, now: Long) {
        val existing = skipped[key]?.takeIf { now - it.atMs <= SKIPPED_TTL_MS }
        skipped[key] = Bucket((existing?.amount ?: 0) + amount, now)
    }

    /** Consumes the earlier `[Sacks] -` bookkeeping; returns how much of [amount] it explains. */
    fun takeSkipped(key: String, amount: Int, now: Long): Int {
        val existing = skipped[key] ?: return 0
        if (now - existing.atMs > SKIPPED_TTL_MS) {
            skipped.remove(key)
            return 0
        }
        val consumed = minOf(existing.amount, amount)
        existing.amount -= consumed
        if (existing.amount == 0) skipped.remove(key)
        return consumed
    }

    /** A signed withdrawal can reach the client a scan before its inventory increase. */
    fun notePendingWithdrawal(key: String, amount: Int, now: Long) {
        if (amount <= 0) return
        pendingWithdrawals.removeAll { now - it.at > it.ttl }
        pendingWithdrawals.addLast(Withdrawal(key, amount, now))
    }

    fun takePendingWithdrawal(key: String, amount: Int, now: Long) = takeWithdrawal(amount, now, null, key)

    private fun takeWithdrawal(amount: Int, now: Long, pool: String?, raw: String?): Int {
        var left = amount
        val entries = pendingWithdrawals.iterator()
        while (left > 0 && entries.hasNext()) {
            val entry = entries.next()
            val age = now - entry.at
            if (pool != null) {
                if (entry.pool != pool || age !in 0..entry.ttl) continue
            } else if (entry.raw != raw || age !in -600L..LATE_WITHDRAWAL_MS) continue
            val used = minOf(left, entry.amount)
            left -= used
            entry.amount -= used
            if (entry.amount == 0) entries.remove()
        }
        return amount - left
    }

    private companion object {
        const val CONVERSION_MS = 15_000L
        const val LATE_WITHDRAWAL_MS = 1_500L
        const val SKIPPED_TTL_MS = 60_000L
    }
}
