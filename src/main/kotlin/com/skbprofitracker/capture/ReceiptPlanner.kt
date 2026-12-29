package com.skbprofitracker.capture

/**
 * Plans one item's corrections, without touching the ledger or the live receipt balances.
 * Only receipts and credits from a single connection are passed in. All units are integral.
 * A credit may be split; an unresolved historical demand is never partially committed.
 */
internal object ReceiptPlanner {
    enum class Source { BAZAAR, DIRECT_SACK, STASH }

    data class Claim(
        val id: Long,
        val source: Source,
        val start: Long,
        val at: Long,
        val amount: Long,
        val reserved: Long = 0,
        val partial: Boolean = false,
    ) {
        fun accepts(row: Row): Boolean =
            row.at in start..at && when (source) {
                Source.STASH -> !row.sack && at - row.at >= NonLootDeliveries.INVENTORY_WAIT_MS
                Source.DIRECT_SACK -> row.sack
                Source.BAZAAR -> true
            }
    }

    data class Row(val id: Long, val at: Long, val amount: Long, val sack: Boolean)
    data class Match(val receipt: Long, val credit: Long, val amount: Long)

    /** All rows in this call must have the same ledger, revisions and channel. */
    fun plan(claims: List<Claim>, rows: List<Row>, now: Long, stashPresent: Boolean): List<Match> {
        if (claims.isEmpty() || rows.isEmpty()) return emptyList()
        val ordered = rows.sortedWith(compareBy(Row::at, Row::id))
        val requests = claims.sortedWith(compareBy(Claim::at, Claim::id))
        val capacity = ordered.sumOf { it.amount }
        val demand = requests.sumOf { it.amount }
        val reserved = requests.sumOf { it.reserved }

        // With several independent receipts the net change is known even if two identical
        // stacks cannot be told apart. Never pool across buckets or borrow from future gains.
        val ready = requests.none { it.source == Source.STASH &&
            now - it.at < (if (it.partial) STASH_WINDOW else NonLootDeliveries.INVENTORY_WAIT_MS) }
        val mixedInventory = requests.any { it.source == Source.BAZAAR } &&
            requests.any { it.source == Source.STASH } && ordered.none { it.sack } &&
            requests.none { it.partial }
        // Allow incoming stacks to settle before inferring a mixed transfer from older loot.
        if (mixedInventory && !ready && capacity == demand) return emptyList()
        val atDeadline = now - requests.first().at >= STASH_WINDOW
        val recentMixed = mixedInventory && atDeadline && capacity > demand && ordered.all { row ->
            requests.any { it.accepts(row) && it.at - row.at <= NonLootDeliveries.TRANSACTION_MS }
        }
        if (requests.size > 1 && reserved == 0L && ready && (capacity == demand || recentMixed)) {
            val group = allocate(requests, ordered)
            if (group.isNotEmpty()) return group
        }

        // Prefer pending deliveries to correcting prior loot. A Stash claim can reassign
        // part of a previously pending purchase; the snapshot is rebuilt on every notice.
        for (request in requests) {
            val eligible = ordered.filter(request::accepts)
            val total = eligible.sumOf { it.amount }
            val required = request.amount - request.reserved
            val stash = request.source == Source.STASH
            // Do not steal a partial transfer's missing units from a larger, unrelated
            // credit. Give the rest of the transfer its full delivery window.
            if (stash && request.partial && (now - request.at < STASH_WINDOW || total != request.amount)) continue
            if (stash && now - request.at < NonLootDeliveries.INVENTORY_WAIT_MS) continue
            if (!stash && stashPresent && request.reserved == 0L) {
                val exact = eligible.singleOrNull { it.amount == request.amount }
                if (exact != null) return listOf(Match(request.id, exact.id, request.amount))
            }
            if (required <= 0 || total < required) continue
            if (stash && requests.size == 1 && !request.partial && eligible.size > 1) {
                val exact = eligible.singleOrNull { it.amount == required }
                if (exact != null && request.at - exact.at <= NonLootDeliveries.TRANSACTION_MS)
                    return listOf(Match(request.id, exact.id, required))
            }
            if (total != required) {
                if (request.source == Source.DIRECT_SACK || (requests.size > 1 && capacity > demand)) continue
                // One receipt cannot identify which of several historical gains to cut.
                if (eligible.size != 1 || request.reserved > 0) continue
                if (stash && now - request.at < STASH_WINDOW) continue
                if (!stash && request.at - eligible.first().at > NonLootDeliveries.TRANSACTION_MS) continue
            }
            return allocate(listOf(request.copy(amount = required)), eligible)
        }
        return emptyList()
    }

    // Earliest deadline first on an ordered series of eligible time intervals. Failed
    // attempts discard their private working copy, leaving the next plan unaffected.
    private fun allocate(requests: List<Claim>, rows: List<Row>): List<Match> {
        val left = LongArray(rows.size) { rows[it].amount }
        val matches = mutableListOf<Match>()
        for (request in requests.sortedBy { it.at - if (it.source == Source.STASH) NonLootDeliveries.INVENTORY_WAIT_MS else 0L }) {
            var remaining = request.amount
            for ((index, row) in rows.withIndex()) {
                if (left[index] == 0L || !request.accepts(row)) continue
                val used = minOf(remaining, left[index])
                matches.add(Match(request.id, row.id, used))
                left[index] -= used
                remaining -= used
                if (remaining == 0L) break
            }
            if (remaining != 0L) return emptyList()
        }
        return matches
    }

    const val STASH_WINDOW = 3_000L
}
