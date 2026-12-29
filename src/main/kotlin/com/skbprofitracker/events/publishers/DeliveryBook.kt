package com.skbprofitracker.events.publishers

import com.skbprofitracker.capture.NonLootDeliveries
import com.skbprofitracker.capture.PickupJournal
import com.skbprofitracker.capture.PickupJournal.Kind
import com.skbprofitracker.capture.PickupJournal.ReviewReason
import com.skbprofitracker.capture.PickupSettlementEngine
import com.skbprofitracker.capture.ReceiptPlanner
import com.skbprofitracker.capture.ReceiptPlanner.Claim
import com.skbprofitracker.capture.ReceiptPlanner.Source
import com.skbprofitracker.capture.StashTransfers
import com.skbprofitracker.events.publishers.PickupSettlement.Session.RecordedCredit
import com.skbprofitracker.tracker.BucketLedger

/**
 * Per-connection window of independent delivery facts. Normal arrivals, Sack reports
 * and late corrections spend the same receipt IDs. This index never owns a second
 * spendable balance. Corrections operate on snapshots and commit only the delta.
 */
internal class DeliveryBook(
    private val engine: PickupSettlementEngine<*, *, RecordedCredit>,
    private val purchases: NonLootDeliveries,
    private val stash: StashTransfers,
    private val journal: PickupJournal,
    private val onReversed: (RecordedCredit) -> Unit,
) {
    private class Receipt(
        val id: Long, val source: Source, val start: Long, val at: Long, val original: Int,
    ) {
        var disputed = false
        var incompatible = false
        var incoming = false
        val isStash get() = source == Source.STASH
    }

    private class Window {
        var awaitingExactSplit = false
        val receipts = mutableListOf<Receipt>()
        var wake = Long.MAX_VALUE
    }

    private val windows = mutableMapOf<String, Window>()
    private var marketStart = Long.MIN_VALUE

    fun awaitingExactSplit(key: String) = windows[key]?.awaitingExactSplit == true

    // A Stash transfer and an exact outstanding purchase arrived in one scan.
    // The queued gain will spend the receipt through the normal inventory path.
    fun mixedArrival(key: String, excess: Int, at: Long): Boolean {
        if (excess <= 0) return false
        val receipt = windows[key]?.receipts?.singleOrNull {
            it.source == Source.BAZAAR && it.disputed && !it.incompatible &&
                at - it.at in 0..ReceiptPlanner.STASH_WINDOW && purchases.balance(it.id) == excess
        } ?: return false
        receipt.incoming = true
        receipt.disputed = false
        purchases.dispute(receipt.id, false)
        return true
    }

    fun beginMarket(now: Long) {
        if (marketStart == Long.MIN_VALUE) marketStart = now
    }

    fun endMarket() { marketStart = Long.MIN_VALUE }

    fun purchase(key: String, id: Long, now: Long, sackOnly: Boolean) {
        val amount = purchases.balance(id)
        if (amount <= 0) return
        val source = if (sackOnly) Source.DIRECT_SACK else Source.BAZAAR
        register(key, Receipt(id, source, maxOf(marketStart, now - NonLootDeliveries.INVENTORY_LAG_MS), now, amount))
    }

    fun pickup(key: String, amount: Int, now: Long, namedAt: Long? = null) {
        val pending = engine.matchStash(key, amount, now, namedAt)
        if (pending > 0) journal.add(Kind.NOT_CREDITED, key, pending.toLong(), detail = "stash transfer")
        val id = stash.pickup(key, amount, now, pending)
        // A fully matched pickup can still release a pending reservation on a purchase.
        register(key, Receipt(id, Source.STASH, now - ReceiptPlanner.STASH_WINDOW, now, amount))
    }

    private fun register(key: String, receipt: Receipt) {
        val window = windows.getOrPut(key) { Window() }
        if (receipt.at >= window.wake) advance(key, window, receipt.at)
        window.receipts.add(receipt)
        advance(key, window, receipt.at)
    }

    fun tick(now: Long, allowClosing: Boolean = false) {
        if (windows.isEmpty()) return
        val iterator = windows.iterator()
        while (iterator.hasNext()) {
            val (key, window) = iterator.next()
            if (now < window.wake) continue
            advance(key, window, now, allowClosing = allowClosing)
            if (window.receipts.isEmpty()) iterator.remove()
        }
    }

    fun worldChanged(now: Long) {
        for ((key, window) in windows) advance(key, window, now, closing = true, allowClosing = true)
        windows.clear()
        marketStart = Long.MIN_VALUE
    }

    private fun balance(key: String, receipt: Receipt) =
        if (receipt.isStash) stash.balance(key, receipt.id) else purchases.balance(receipt.id)

    // A reset or a withdrawal can resolve an overlap before the next scheduled wake.
    // Recheck before spending, including a Sack arriving in the very same tick.
    fun refreshDisputes(key: String, now: Long, allowClosing: Boolean = false) {
        val window = windows[key] ?: return
        if (window.receipts.none { it.disputed }) return
        val live = engine.availableCredits(key, now) { !it.sackCandidate && it.item.isCurrentForDelivery(allowClosing) }
        for (receipt in window.receipts) {
            if (!receipt.disputed) continue
            val claim = Claim(receipt.id, receipt.source, receipt.start, receipt.at, receipt.original.toLong())
            val available = live.sumOf { (credit, amount) ->
                if (claim.accepts(ReceiptPlanner.Row(credit.journalId, credit.observed, amount, credit.sack))) amount else 0L
            }
            if (available < balance(key, receipt) || available == 0L) {
                receipt.incompatible = false
                receipt.disputed = false
                if (!receipt.isStash) purchases.dispute(receipt.id, false)
            }
        }
    }

    private fun advance(key: String, window: Window, now: Long, closing: Boolean = false, allowClosing: Boolean = false) {
        // Clearing world state drops evidence, it does not resolve an outstanding dispute.
        if (!closing) refreshDisputes(key, now, allowClosing)
        window.wake = Long.MAX_VALUE
        window.awaitingExactSplit = false
        // Only observations in the original receipt interval can be used, even on a late tick.
        val active = window.receipts
        val claims = mutableListOf<Claim>()
        var reserved = 0L
        for (receipt in active) {
            val left = balance(key, receipt)
            if (left <= 0 || receipt.incoming) continue
            val pending = if (receipt.source == Source.BAZAAR) {
                val start = maxOf(receipt.start, receipt.at - NonLootDeliveries.TRANSACTION_MS)
                val available = engine.pendingQuantity(key, start, receipt.at)
                minOf(left.toLong(), (available - reserved).coerceAtLeast(0))
            } else 0L
            reserved += pending
            claims.add(Claim(receipt.id, receipt.source, receipt.start, receipt.at, left.toLong(), pending,
                partial = left < receipt.original))
        }
        if (claims.isNotEmpty()) reconcile(key, active, claims, now, allowClosing)

        val iterator = window.receipts.iterator()
        while (iterator.hasNext()) {
            val receipt = iterator.next()
            val due = receipt.at + if (receipt.incompatible) NonLootDeliveries.TRANSACTION_MS else ReceiptPlanner.STASH_WINDOW
            val left = balance(key, receipt)
            // A spent Stash receipt has zero capacity but still identifies the origin of
            // the pending excess when another receipt arrives in the same operation.
            val retainOrigin = receipt.isStash && now - receipt.at < NonLootDeliveries.TRANSACTION_MS
            if (closing || now >= due || (left == 0 && !retainOrigin)) {
                if (left > 0 && receipt.disputed) {
                    if (receipt.isStash) stash.discard(key, receipt.id) else purchases.settleReceipt(receipt.id, left)
                    journal.flag(ReviewReason.DELIVERY, item = key, detail = "${receipt.source} x$left, overlapping credits")
                }
                iterator.remove()
            } else {
                val first = receipt.at + NonLootDeliveries.INVENTORY_WAIT_MS
                window.wake = minOf(window.wake, if (now < first) first else due)
            }
        }
    }

    private fun reconcile(key: String, receipts: List<Receipt>, claims: List<Claim>, now: Long, allowClosing: Boolean = false) {
        // Only Bazaar can consume either channel. Directed receipts form disjoint sets.
        if (claims.none { it.source == Source.BAZAAR } && claims.any { it.source == Source.STASH } &&
            claims.any { it.source == Source.DIRECT_SACK }) {
            for (group in claims.groupBy { it.source }.values) {
                reconcile(key, receipts.filter { it.source == group.first().source }, group, now, allowClosing)
            }
            return
        }
        val credits = engine.availableCredits(key, now) { !it.sackCandidate }
        if (credits.isEmpty()) return
        val byId = credits.associate { it.first.journalId to it.first }
        val candidates = credits.map { (credit, amount) ->
            ReceiptPlanner.Row(credit.journalId, credit.observed, amount, credit.sack)
        }.filter { row -> claims.any { it.accepts(row) } }
        if (candidates.isEmpty()) return
        val single = claims.singleOrNull()
        // A disputed receipt already rejected the original evidence. A later Sack
        // credit can share its timestamp, but must not become a retroactive exact match.
        val rows = if (single != null && single.source == Source.BAZAAR && !single.partial &&
            receipts.none { it.id == single.id && it.disputed } &&
            single.reserved == 0L && candidates.any { it.sack } && candidates.any { !it.sack } &&
            candidates.all { byId.getValue(it.id).item.isCurrentForDelivery(allowClosing) &&
                byId.getValue(it.id).item.bucket === byId.getValue(candidates.first().id).item.bucket }) {
            val exact = candidates.singleOrNull { it.amount == single.amount }
            if (exact != null && single.at - exact.at <= NonLootDeliveries.TRANSACTION_MS) listOf(exact) else candidates
        } else candidates

        // Never infer a correction across a reset, activity or channel. Stale-only history
        // cannot disqualify a real future delivery. Mixed generations require review.
        val first = byId.getValue(rows.first().id)
        if (rows.none { byId.getValue(it.id).item.isCurrentForDelivery(allowClosing) }) return
        val compatible = rows.all {
            val c = byId.getValue(it.id)
            c.item.isCurrentForDelivery(allowClosing) && c.item.bucket === first.item.bucket && c.sack == first.sack
        }
        val stashPresent = receipts.any { it.isStash && now - it.at <= NonLootDeliveries.TRANSACTION_MS }
        // A balanced historical group must survive the Stash wait intact. Defer the
        // eager inventory match only; the normal settlement rechecks all evidence.
        if (compatible && claims.any { it.source == Source.BAZAAR } &&
            claims.any { it.source == Source.STASH && now - it.at < NonLootDeliveries.INVENTORY_WAIT_MS } &&
            claims.none { it.partial || it.reserved != 0L } && rows.sumOf { it.amount } == claims.sumOf { it.amount }) {
            windows.getValue(key).awaitingExactSplit = true
        }
        val plan = if (compatible) ReceiptPlanner.plan(claims, rows, now, stashPresent) else emptyList()
        val applied = if (plan.isEmpty() || commit(key, receipts, byId, plan, allowClosing)) plan else {
            journal.flag(ReviewReason.DELIVERY, item = key, detail = "credit no longer available")
            emptyList()
        }
        val spent = applied.groupingBy { it.credit }.fold(0L) { sum, match -> sum + match.amount }
        val sources = receipts.associateBy { it.id }
        for (claim in claims) {
            val receipt = sources.getValue(claim.id)
            val left = balance(key, receipt)
            if (left == 0) continue
            val available = rows.sumOf { if (claim.accepts(it)) it.amount - (spent[it.id] ?: 0L) else 0L }
            val need = left - claim.reserved
            receipt.incompatible = !compatible
            // A larger prior Sack notification alone cannot prove a directed purchase.
            val excessSack = compatible && claim.source == Source.DIRECT_SACK && available > need
            receipt.disputed = !excessSack && need > 0 && available >= need
            if (!receipt.isStash) purchases.dispute(receipt.id, receipt.disputed)
        }
    }

    private fun commit(
        key: String, receipts: List<Receipt>, credits: Map<Long, RecordedCredit>, plan: List<ReceiptPlanner.Match>,
        allowClosing: Boolean = false,
    ): Boolean {
        val parts = plan.groupingBy { credits.getValue(it.credit) }.fold(0L) { sum, match -> sum + match.amount }
        val spent = plan.groupingBy { it.receipt }.fold(0L) { sum, match -> sum + match.amount }
        val sources = receipts.associateBy { it.id }
        for ((id, amount) in spent) {
            val source = sources.getValue(id)
            val left = balance(key, source).toLong()
            if (amount !in 1..left || (source.isStash && amount != left)) return false
        }
        val debits = parts.mapValues { (credit, amount) -> credit.item.debitFor(amount) }.toMutableMap()
        if (!engine.commitCorrections(key, parts) {
                BucketLedger.reverseSettledDeliveryGroup(parts.mapKeys { it.key.item }, allowClosing)
            }) return false
        // Only invalidate evidence after the atomic ledger reversal succeeds.
        parts.keys.forEach(onReversed)
        for ((id, amount) in spent) {
            val source = sources.getValue(id)
            val remaining = if (source.isStash) {
                stash.discard(key, id)
                0
            } else purchases.settleReceipt(id, amount.toInt())
            journal.add(Kind.NOT_CREDITED, key, amount, evidence = id, remaining = remaining, detail = source.source.name)
        }
        for (match in plan) {
            val credit = credits.getValue(match.credit)
            val left = debits.getValue(credit)
            val debit = minOf(left, match.amount)
            debits[credit] = left - debit
            journal.add(Kind.REVERSE, key, match.amount, evidence = match.receipt, credit = match.credit,
                detail = "delivery correction", sessionDelta = -debit, totalDelta = -debit)
        }
        return true
    }
}
