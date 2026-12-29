package com.skbprofitracker.capture

/** One Minecraft.startUseItem invocation may call both useItemOn and useItem
 * for the same hand. Separate invocations can legitimately occur in one tick. */
internal class ConsumableClick {
    private var hands = -1

    fun begin() { hands = 0 }
    fun end() { hands = -1 }

    fun claim(mainHand: Boolean): Boolean {
        if (hands < 0) return true
        val bit = if (mainHand) 1 else 2
        if (hands and bit != 0) return false
        hands = hands or bit
        return true
    }
}

/** Matches right clicks to server-confirmed stack decreases in the hand that used the item. */
class ConfirmedConsumableUses(private val confirmationMs: Long = 8_000L) {
    private class PendingUse(
        val key: String,
        var count: Int,
        val attempts: ArrayDeque<Long> = ArrayDeque(),
    )

    private val pending = mutableMapOf<Int, PendingUse>()

    fun attempt(slot: Int, key: String, count: Int, now: Long) {
        val use = activeUse(slot, now)?.takeIf { it.key == key }
            ?: PendingUse(key, count).also { pending[slot] = it }
        if (use.attempts.size < use.count) use.attempts.addLast(now)
    }

    fun serverUpdate(slot: Int, key: String?, count: Int, now: Long): Pair<String, Int>? {
        val use = activeUse(slot, now) ?: return null
        val used = use.count - count
        if ((count > 0 && key != use.key) || used < 0 || used > use.attempts.size) {
            pending.remove(slot)
            return null
        }
        if (used == 0) return null

        use.count = count
        repeat(used) { use.attempts.removeFirst() }
        if (use.attempts.isEmpty()) pending.remove(slot)
        return use.key to used
    }

    fun clear() = pending.clear()

    fun cancel(slot: Int): Boolean = pending.remove(slot) != null

    fun hasPendingUses(): Boolean = pending.isNotEmpty()

    fun hasPendingUse(slot: Int): Boolean = slot in pending

    fun slots(): Set<Int> = pending.keys.toSet()

    private fun activeUse(slot: Int, now: Long): PendingUse? {
        val use = pending[slot] ?: return null
        while (use.attempts.firstOrNull()?.let { now - it >= confirmationMs } == true) {
            use.attempts.removeFirst()
        }
        if (use.attempts.isNotEmpty()) return use
        pending.remove(slot)
        return null
    }
}
