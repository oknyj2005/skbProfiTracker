package com.skbprofitracker.capture

/** Confirmed uses waiting for an active Slayer slice. */
internal class SlayerConsumableCosts {
    private class Use(val amount: Int, val at: Long)
    private val pending = ArrayDeque<Use>()

    fun record(amount: Int, now: Long) {
        prune(now)
        if (amount > 0) pending.addLast(Use(amount, now))
    }

    fun settle(now: Long, charge: (Int, Long) -> Unit) {
        prune(now)
        while (pending.isNotEmpty()) {
            val use = pending.removeFirst()
            charge(use.amount, use.at)
        }
    }

    fun clear() = pending.clear()

    private fun prune(now: Long) {
        while (pending.firstOrNull()?.let { now - it.at > 10 * 60_000L } == true) pending.removeFirst()
    }
}
