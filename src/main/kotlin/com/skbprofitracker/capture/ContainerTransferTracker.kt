package com.skbprofitracker.capture

/** An inventory candidate retains the page it came from, even after Esc. */
internal class ContainerTransferTracker(private val journal: PickupJournal, private val recipe: (String) -> Pair<String, Int>? = { null }) {
    private class Loss(val page: Long, val key: String, var count: Int, val at: Long, val fallback: Boolean, val clicked: Boolean = false)
    private class Click(val container: Int, val slot: Int, val key: String, var count: Int, val at: Long, var gained: Boolean = false)
    private val losses = mutableListOf<Loss>()
    private val clicks = mutableListOf<Click>()
    private val synced = mutableSetOf<String>()
    private var page = 0L
    private var title: String? = null
    private var stock = emptyMap<String, Int>()

    fun click(container: Int, slot: Int, key: String, count: Int, now: Long) {
        clicks.removeAll { now - it.at > WINDOW || (it.container == container && it.slot == slot) }
        clicks.add(Click(container, slot, key, count, now))
    }

    /** A completed scan with neither side changing cancels a failed move or
     * an in-page rearrangement. Do not restore it from the final stock on Esc. */
    fun unchangedScan(previous: Map<String, Int>, current: Map<String, Int>, container: Map<String, Int>, now: Long) {
        if (clicks.isEmpty()) return
        if (current != previous) {
            clicks.forEach { if ((current[it.key] ?: 0) > (previous[it.key] ?: 0)) it.gained = true }
            return
        }
        clicks.removeAll {
            if (!it.gained && now - it.at >= 200L && stock[it.key] == container[it.key]) {
                synced.add(it.key)
                true
            } else false
        }
    }

    fun scan(name: String?, changed: Boolean, current: Map<String, Int>, now: Long) {
        losses.removeAll { now - it.at > 2 * WINDOW }
        clicks.removeAll { now - it.at > WINDOW }
        val switched = changed || title != name
        if (title != null) {
            for ((key, count) in stock) {
                if (switched) {
                    // No final slot packet. A matching click is stronger than a whole-stack coincidence.
                    val clicked = clicks.filter { it.key == key }.sumOf { it.count }
                    if (clicked > 0 || (clicks.isEmpty() && key !in synced)) {
                        losses.add(Loss(page, key, if (clicked > 0) minOf(count, clicked) else count, now, fallback = true, clicked = clicked > 0))
                    }
                } else {
                    val lost = count - (current[key] ?: 0)
                    if (lost > 0) {
                        losses.add(Loss(page, key, lost, now, false))
                        synced.add(key)
                        var remaining = lost
                        // A later slot can sync first. Prefer an exact stack over consuming
                        // two clicks for a single observed loss.
                        val exact = clicks.indexOfFirst { it.key == key && it.count == lost }
                        if (exact >= 0) {
                            clicks.removeAt(exact)
                            continue
                        }
                        val single = clicks.count { it.key == key } == 1
                        val pending = clicks.iterator()
                        while (remaining > 0 && pending.hasNext()) {
                            val click = pending.next()
                            if (click.key != key) continue
                            val used = minOf(remaining, click.count)
                            click.count -= used
                            remaining -= used
                            // A single partial click can leave stock in place. For a
                            // combined update retain the unsynchronized part of the next click.
                            if (click.count == 0 || single) pending.remove()
                        }
                    }
                }
            }
            if (switched) {
                clicks.clear()
                synced.clear()
            }
        }
        if (switched) page++
        title = name
        stock = if (name == null) emptyMap() else current
    }

    fun candidate(key: String, now: Long): Long? {
        if (title != null || losses.any { it.key == key && now - it.at in 0..WINDOW }) return page
        return page.takeIf { coveredProducts(key, now, page) > 0 }
    }

    /** Decompose only the product units supported by actual container losses.
     * The recursive parent gain spends the same page balances through take(). */
    fun coveredProducts(key: String, at: Long, sourcePage: Long): Int {
        if (losses.isEmpty()) return 0
        var current = key
        var ratio = 1L
        var total = 0L
        repeat(5) {
            val (parent, units) = recipe(current) ?: return total.toInt()
            if (units <= 1 || ratio > Int.MAX_VALUE / units) return total.toInt()
            ratio *= units
            val available = losses.sumOf {
                if (!it.fallback && it.key == parent && it.at - at in -WINDOW..WINDOW &&
                    (it.page == sourcePage || (it.page < sourcePage && it.at <= at))) it.count.toLong() else 0L
            }
            total += (available + ratio - 1) / ratio
            current = parent
        }
        return total.toInt()
    }

    fun take(key: String, quantity: Int, at: Long, sourcePage: Long): Int {
        var left = quantity
        for (loss in losses) {
            if (loss.key != key || loss.count == 0 || loss.at - at !in -WINDOW..WINDOW) continue
            if (loss.page != sourcePage && (loss.page > sourcePage || loss.at > at)) continue
            if (loss.fallback && (at - loss.at !in -600L..600L || left < loss.count ||
                    (!loss.clicked && left != loss.count))) continue
            val used = minOf(left, loss.count)
            if (loss.fallback) journal.flag(PickupJournal.ReviewReason.TRANSFER, item = key,
                detail = "page closed without final slot update, matching stack x$used")
            left -= used
            loss.count -= used
            journal.add(PickupJournal.Kind.NOT_CREDITED, key, used.toLong(), detail = "container page ${loss.page}")
            if (left == 0) break
        }
        return quantity - left
    }

    companion object { const val WINDOW = 2_000L }
}
