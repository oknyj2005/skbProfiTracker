package com.skbprofitracker.capture

import com.skbprofitracker.capture.PickupJournal.Kind
import com.skbprofitracker.capture.PickupJournal.ReviewReason
import com.skbprofitracker.capture.SlayerDropAnnouncements.Outcome

/** Per-connection receipts. A filtered delivery can stand in for a missing announcement only in its own Slayer slice. */
internal class SlayerDropSettlement<C : Any>(
    private val journal: PickupJournal,
    private val book: (SlayerDrop, Long, Long) -> C?,
    private val undo: (C, Long) -> Unit,
    private val bookArrival: (SlayerDrop, Long, Long, String) -> C? = { drop, at, batch, _ -> book(drop, at, batch) },
) {
    private enum class State { WAITING, BOOKED, AMBIGUOUS, DELETED, REJECTED }
    private class Event<C>(val drop: SlayerDrop, val at: Long, val batch: Long, val helmet: Boolean) {
        val expected: Long get() = when {
            outcome?.deleted != false -> drop.amount
            // The multi-Dice announcement already includes the jackpot. Use
            // the same quantity for matching split arrivals and for booking.
            drop.key == "HIGH_CLASS_ARCHFIEND_DICE" && drop.amount > 1 -> drop.amount
            else -> maxOf(drop.amount.coerceAtMost(Long.MAX_VALUE / 2) * 2, outcome?.amount ?: 0L)
        }
        var received = 0L
        var outcome: Outcome? = null
        var booked = 0L
        val credits = mutableListOf<C>()
        var state = State.WAITING
        val closed get() = state == State.DELETED || state == State.REJECTED
        var dirty = true
        var worldEnded: Long? = null
        var arrivalSource: String? = null
    }

    private data class Fact(
        val key: String, val at: Long, val quantity: Long, val result: Outcome?,
        val source: String = "", val slice: String? = null, val observedAt: Long = at,
        val sackStart: Long? = null,
    )
    private val ignoredWhilePaused = mutableMapOf<String, Long>()
    private val events = mutableListOf<Event<C>>()
    private val early = mutableListOf<Fact>()

    private var nextWake = Long.MAX_VALUE
    private var wasPaused = false

    private fun changed(event: Event<C>) {
        event.dirty = true
        nextWake = Long.MIN_VALUE
    }

    fun announce(drop: SlayerDrop, at: Long, helmet: Boolean, text: String) {
        val batch = journal.newBatch(text, Kind.SLAYER_INPUT)
        journal.add(Kind.ADDED, drop.key, drop.amount, batch, detail = "announcement, helmet=$helmet")
        ignoredWhilePaused.remove(drop.key)
        // A late announcement can confirm an already accepted arrival once.
        val arrived = events.filter { !it.closed && it.worldEnded == null && it.arrivalSource != null && it.drop.key == drop.key &&
            at - it.at in 0..ANNOUNCEMENT_GRACE && it.drop.slayer == drop.slayer && it.received >= drop.amount }
        if (arrived.isNotEmpty()) {
            if (arrived.size == 1) arrived.single().arrivalSource = null
            else journal.flag(ReviewReason.DROP, batch, drop.key, "multiple unannounced deliveries")
            return
        }
        val event = Event<C>(drop, at, batch, helmet)
        events.add(event)
        changed(event)
        val waiting = early.filter { it.key == drop.key && at - it.at in 0..WAIT }
        val results = waiting.filter { it.result != null }
        early.removeAll(results)
        if (results.size > 1) journal.flag(ReviewReason.DROP, batch, drop.key, "conflicting helmet notices")
        else results.singleOrNull()?.let { attach(event, it) }
        for (fact in waiting) {
            if (fact.result != null || event.received >= event.expected) continue
            early.remove(fact)
            attach(event, fact)
        }
    }

    fun ignorePausedAnnouncement(key: String, at: Long) {
        ignoredWhilePaused[key] = at
    }

    fun outcome(result: Outcome, at: Long, paused: Boolean = false) {
        if (ignoredWhilePaused[result.key]?.let { at - it in 0..TTL } == true) return
        val fact = Fact(result.key, at, 0, result)
        if (!paused) {
            accept(fact, WAIT)
            return
        }
        // Never queue an unmatched paused packet for a future drop.
        val booked = events.filter { !it.closed && it.worldEnded == null && it.drop.key == result.key && it.outcome == null &&
            at - it.at in 0..ANNOUNCEMENT_GRACE }
        if (booked.size == 1) attach(booked.single(), fact)
        else if (booked.isNotEmpty()) journal.flag(ReviewReason.DROP, item = result.key, detail = "ambiguous paused result")
    }

    fun delivery(
        key: String, count: Int, at: Long, source: String, window: Long = TTL,
        slice: String? = null, observedAt: Long = at, sackStart: Long? = null,
    ): Boolean {
        if (!SlayerDropAnnouncements.usesAnnouncement(key)) return false
        journal.add(Kind.ADDED, key, count.toLong(), detail = source)
        accept(Fact(key, at, count.toLong(), null, source, slice, observedAt, sackStart), window.coerceIn(WAIT, TTL))
        return true
    }

    private fun accept(fact: Fact, window: Long) {
        if (fact.result == null && events.any { !it.closed && it.worldEnded == null &&
                it.drop.key == fact.key && it.received == 0L && fact.at - it.at > TTL } &&
            events.none { !it.closed && it.drop.key == fact.key && fact.at - it.at in -WAIT..TTL }) {
            journal.flag(ReviewReason.DROP, item = fact.key, detail = "arrival outside correlation window")
            return
        }
        val possible = events.filter {
            !it.closed && it.drop.key == fact.key && fact.at - it.at in -WAIT..TTL &&
                (if (fact.result != null) it.outcome == null && it.worldEnded == null && fact.at - it.at <= window else
                    (it.worldEnded == null || (fact.sackStart != null && fact.sackStart <= it.at &&
                        fact.at - it.worldEnded!! in 0..NonLootDeliveries.SACK_DELAY_MS &&
                        (it.drop.slayer.questName == fact.slice || (fact.slice == null && fact.source == "sack")))) &&
                    it.outcome?.deleted != true &&
                    fact.at - it.at <= window && it.received < it.expected)
        }
        if (possible.size > 1 && fact.sackStart != null && possible.any { it.worldEnded != null }) {
            if (possible.all { it.worldEnded == possible.first().worldEnded } &&
                possible.sumOf { it.expected - it.received } == fact.quantity) {
                fill(possible)
                return
            }
            journal.flag(ReviewReason.DROP, item = fact.key, detail = "Sack spans multiple matching drops")
            return
        }
        // A combined Sack report can include an older kill and one inside WAIT.
        // Match the exact batch before proximity can assign both to the newest kill.
        if (fact.sackStart != null && possible.size > 1) {
            val batch = possible.filter { it.at in fact.sackStart..fact.at }
            if (batch.size > 1 && batch.sumOf { it.expected - it.received } == fact.quantity) {
                fill(batch)
                return
            }
        }
        val nearby = possible.filter { fact.at - it.at in -WAIT..WAIT }
        val eligible = nearby.ifEmpty { possible }
        // A result beside an unfilled announcement must not replace a separate completed drop.
        val candidates = if (fact.result != null) eligible.filter { it.received == 0L }.ifEmpty { eligible } else eligible
        if (fact.result == null && candidates.size > 1 &&
            candidates.sumOf { it.expected - it.received } == fact.quantity) {
            fill(candidates)
            return
        }
        // Inventory evidence matures later. Prefer the unique notice already present at scan time.
        if (fact.result == null && candidates.size > 1) {
            val preceding = candidates.singleOrNull { it.at <= fact.at }
            if (preceding != null && fact.quantity <= preceding.expected - preceding.received) {
                attach(preceding, fact)
                return
            }
        }
        when (candidates.size) {
            0 -> {
                if (fact.result != null && events.any { it.worldEnded == null && it.drop.key == fact.key && it.outcome == fact.result &&
                        fact.at - it.at in 0..WAIT }) {
                    journal.flag(ReviewReason.DROP, item = fact.key, detail = "repeated result without a distinct announcement")
                } else early.add(fact)
            }
            1 -> attach(candidates.single(), fact)
            else -> journal.flag(ReviewReason.DROP, item = fact.key, detail = "multiple matching announcements")
        }
    }

    private fun fill(candidates: List<Event<C>>) {
        for (event in candidates) {
            event.received = event.expected
            changed(event)
        }
    }

    private fun attach(event: Event<C>, fact: Fact) {
        changed(event)
        if (fact.result == null) {
            event.received += fact.quantity
        } else if (event.outcome == null) {
            event.outcome = fact.result
            // A second unit may already be waiting for a missing announcement.
            if (!fact.result.deleted && event.worldEnded == null && event.received > 0) {
                val pending = early.singleOrNull {
                    it.result == null && it.key == fact.key && it.at - event.at in -WAIT..WAIT &&
                        fact.at - it.at in 0..WAIT && it.quantity == event.expected - event.received &&
                        (it.slice == null || it.slice == event.drop.slayer.questName)
                }
                if (pending != null) {
                    early.remove(pending)
                    event.received += pending.quantity
                }
            }
            journal.add(Kind.REWARD, fact.key, fact.result.amount ?: 0, event.batch,
                detail = if (fact.result.deleted) "helmet deleted" else "helmet doubled")
        }
    }

    /** The signed Sack decrease may arrive after the inventory scanner handed a
     * candidate to this queue, but before the missing-announcement wait elapses. */
    fun matchWithdrawal(key: String, quantity: Int, at: Long, eligible: (String, Long) -> Boolean): Int {
        if (quantity <= 0 || !SlayerDropAnnouncements.usesAnnouncement(key)) return 0
        val fact = early.singleOrNull {
            it.key == key && it.source == "inventory" && it.slice != null &&
                at - it.at in -NonLootDeliveries.INVENTORY_WAIT_MS..WAIT && eligible(it.slice, it.at)
        } ?: return 0
        val used = minOf(quantity.toLong(), fact.quantity)
        if (used == fact.quantity) early.remove(fact)
        else early[early.indexOf(fact)] = fact.copy(quantity = fact.quantity - used)
        return used.toInt()
    }

    fun reversed(matches: (C) -> Boolean) {
        events.removeAll { event -> event.arrivalSource != null && event.credits.any(matches) }
    }

    fun worldChanged(now: Long = Long.MAX_VALUE) {
        for (fact in early) journal.flag(ReviewReason.DROP, item = fact.key, detail = "unmatched evidence at world change")
        early.clear()
        events.forEach { if (it.worldEnded == null) it.worldEnded = now }
    }

    // A named item-stash retrieval can confirm one existing ambiguous drop only.
    fun confirmStash(key: String, count: Int, at: Long) {
        val candidate = events.singleOrNull { !it.closed && it.worldEnded == null && it.drop.key == key &&
            it.helmet && it.received == 0L && it.outcome == null && it.booked == 0L &&
            it.drop.amount == count.toLong() && at - it.at in 0..TTL } ?: return
        attach(candidate, Fact(key, at, count.toLong(), null, "stash confirmation"))
    }

    private fun settleArrival(fact: Fact) {
        // Give a reordered next announcement its full WAIT before considering a
        // genuinely late correction to the only previously announced drop.
        if (fact.result != null) {
            val older = events.singleOrNull { !it.closed && it.worldEnded == null && it.drop.key == fact.key &&
                it.outcome == null && it.arrivalSource == null && fact.at - it.at in (WAIT + 1)..ANNOUNCEMENT_GRACE }
            if (older != null && events.none { it.drop.key == fact.key && it.at > older.at }) {
                attach(older, fact)
                return
            }
            journal.flag(ReviewReason.DROP, item = fact.key, detail = "unmatched helmet result")
            return
        }
        val slayer = SlayerDropAnnouncements.verifiedSource(fact.key, fact.slice)
        var remaining = fact.quantity
        // A new-world announcement has had its chance to claim the batch.
        // Without a verified slice, only an exact one-world match is safe.
        if (fact.source == "sack") {
            val prior = events.filter { event ->
                val end = event.worldEnded
                end != null && fact.at - end in 0..NonLootDeliveries.SACK_DELAY_MS && fact.at - event.at in 0..TTL &&
                    !event.closed && event.drop.key == fact.key && event.expected > event.received &&
                    event.outcome?.deleted != true && (fact.slice == null || event.drop.slayer == slayer)
            }
            if (prior.isNotEmpty() && prior.all { it.worldEnded == prior.first().worldEnded } &&
                prior.sumOf { it.expected - it.received } == fact.quantity &&
                events.none { it.drop.key == fact.key && it.worldEnded == null }) {
                fill(prior)
                return
            }
            if (prior.isNotEmpty()) {
                journal.flag(ReviewReason.DROP, item = fact.key, detail = "possible delayed sack across worlds")
                if (slayer == null || prior.any { it.worldEnded != prior.first().worldEnded }) return
                if (prior.size > 1 && prior.sumOf { it.expected - it.received } > remaining) return
                for (event in prior) {
                    val used = minOf(remaining, event.expected - event.received)
                    attach(event, fact.copy(quantity = used))
                    remaining -= used
                    if (remaining == 0L) return
                }
            }
        }
        if (slayer == null) {
            journal.flag(ReviewReason.DROP, item = fact.key, detail = "unmatched ${fact.source} x${fact.quantity}")
            return
        }
        // A second announcement has had its normal chance to claim the arrival.
        // Consume a nearby deletion only once and only up to its missing quantity.
        for (event in events) {
            if (event.worldEnded != null || event.outcome?.deleted != true || event.drop.key != fact.key ||
                fact.at - event.at !in -WAIT..WAIT) continue
            val missing = (event.drop.amount - event.received).coerceAtLeast(0)
            val echo = minOf(remaining, missing)
            if (echo == 0L) continue
            event.received += echo
            remaining -= echo
            journal.add(Kind.NOT_CREDITED, fact.key, echo, event.batch, detail = "deleted drop arrival")
            if (remaining == 0L) return
        }
        val drop = SlayerDrop(slayer, fact.key, remaining)
        val batch = journal.newBatch("verified ${fact.source} without announcement", Kind.SLAYER_INPUT)
        val credit = bookArrival(drop, fact.observedAt, batch, fact.source)
        if (credit == null) {
            journal.flag(ReviewReason.DROP, batch, fact.key, "unannounced arrival rejected")
            return
        }
        val event = Event<C>(drop, fact.at, batch, false)
        event.arrivalSource = fact.source
        event.credits.add(credit)
        event.received = remaining
        event.booked = remaining
        event.state = State.BOOKED
        event.dirty = false
        events.add(event)
        nextWake = Long.MIN_VALUE
    }

    fun tick(now: Long, paused: Boolean) {
        if (!paused && early.isNotEmpty()) {
            // Attaching a late jackpot may also consume a waiting second delivery.
            val due = early.filter { now - it.at > WAIT }
            for (fact in due) if (early.remove(fact)) settleArrival(fact)
        }
        if (events.isEmpty() || (paused == wasPaused && now < nextWake)) return
        wasPaused = paused
        nextWake = Long.MAX_VALUE
        for (event in events) {
            val expiry = event.at + TTL + WAIT + 1
            if (expiry > now) nextWake = minOf(nextWake, expiry)
            if (event.closed || !event.dirty) continue
            if (paused) continue
            val result = event.outcome
            if (result?.deleted == true) {
                event.credits.forEach { undo(it, event.batch) }
                event.state = State.DELETED
                journal.add(Kind.NOT_CREDITED, event.drop.key, event.drop.amount, event.batch, detail = "deleted")
                continue
            }
            if (now - event.at < WAIT) {
                nextWake = minOf(nextWake, event.at + WAIT)
                continue
            }
            event.dirty = false
            val announced = event.drop.amount
            val received = event.received.coerceAtMost(announced.coerceAtMost(Long.MAX_VALUE / 2) * 2)
            val final = when {
                result != null -> maxOf(event.expected, received)
                received > 0 -> maxOf(announced, received)
                !event.helmet || announced > 1 -> announced
                else -> {
                    if (event.state != State.AMBIGUOUS) journal.flag(ReviewReason.DROP, event.batch, event.drop.key, "helmet outcome unknown")
                    event.state = State.AMBIGUOUS
                    continue
                }
            }
            if (final <= event.booked) continue
            val credit = book(event.drop.copy(amount = final - event.booked), event.at, event.batch)
            if (credit == null) {
                event.state = State.REJECTED
                journal.flag(ReviewReason.DROP, event.batch, event.drop.key, "ledger rejected")
            } else {
                event.credits.add(credit)
                event.booked = final
                event.state = State.BOOKED
            }
        }
        // A scan at the edge of the window may still be waiting in the inventory queue.
        events.removeAll { now - it.at > TTL + WAIT && !(paused && it.dirty) }
    }

    companion object {
        private const val WAIT = 2_000L
        private const val ANNOUNCEMENT_GRACE = 5_000L
        private const val TTL = 65_000L
    }
}
