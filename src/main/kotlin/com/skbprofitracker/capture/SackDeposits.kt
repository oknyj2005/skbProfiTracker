package com.skbprofitracker.capture

internal const val SACK_DELIVERY_SLOP_MS = 15_000L

/** Inventory decreases observed while manually depositing into a sack. */
internal class SackDeposits(
    private val scanDelayMs: Long,
    private val ttlMs: Long = 120_000L,
    private val nextEvidence: () -> Long = { 0L },
) {
    private class Deposit(var amount: Int, val atMs: Long, val id: Long)

    private val byItem = mutableMapOf<String, ArrayDeque<Deposit>>()

    fun clear() = byItem.clear()

    fun record(key: String, amount: Int, now: Long): Long {
        if (amount <= 0) return 0
        byItem.values.removeIf { deposits ->
            while (deposits.firstOrNull()?.let { now - it.atMs > ttlMs } == true) deposits.removeFirst()
            deposits.isEmpty()
        }
        val id = nextEvidence()
        byItem.getOrPut(key) { ArrayDeque() }.addLast(Deposit(amount, now, id))
        return id
    }

    fun balance(key: String, id: Long) = byItem[key]?.firstOrNull { it.id == id }?.amount ?: 0

    fun discard(key: String, id: Long) {
        val queue = byItem[key] ?: return
        queue.removeAll { it.id == id }
        if (queue.isEmpty()) byItem.remove(key)
    }

    fun take(key: String, amount: Int, receivedAt: Long, windowMs: Long, onMatch: ((Long, Int, Int) -> Unit)? = null): Int {
        val lookback = if (windowMs > 0) minOf(windowMs + SACK_DELIVERY_SLOP_MS, ttlMs) else ttlMs
        return takeBetween(key, amount, receivedAt - lookback, receivedAt + scanDelayMs, onMatch)
    }

    fun available(key: String, start: Long, end: Long): Long =
        byItem[key]?.sumOf { if (it.atMs in start..end) it.amount.toLong() else 0L } ?: 0L

    /** Spend only complete products. Partial source stacks remain available as raw items. */
    fun takeProducts(key: String, amount: Int, start: Long, end: Long, recipe: (String) -> Pair<String, Int>?): Int {
        if (amount <= 0 || byItem.isEmpty()) return 0
        var current = key
        var ratio = 1L
        var left = amount
        while (left > 0) {
            val (parent, units) = recipe(current) ?: break
            if (units <= 1 || ratio > Int.MAX_VALUE / units) break
            ratio *= units
            val available = available(parent, start, end)
            val used = minOf(left.toLong(), available / ratio, Int.MAX_VALUE / ratio).toInt()
            if (used > 0) takeBetween(parent, (used * ratio).toInt(), start, end)
            left -= used
            current = parent
        }
        return amount - left
    }

    fun takeBetween(
        key: String, amount: Int, start: Long, end: Long, onMatch: ((Long, Int, Int) -> Unit)? = null,
    ): Int {
        if (amount <= 0) return 0
        val deposits = byItem[key] ?: return 0
        val iterator = deposits.iterator()
        var remaining = amount
        while (remaining > 0 && iterator.hasNext()) {
            val deposit = iterator.next()
            if (deposit.atMs !in start..end) continue
            val used = minOf(deposit.amount, remaining)
            remaining -= used
            deposit.amount -= used
            onMatch?.invoke(deposit.id, used, deposit.amount)
            if (deposit.amount == 0) iterator.remove()
        }
        if (deposits.isEmpty()) byItem.remove(key)
        return amount - remaining
    }
}
