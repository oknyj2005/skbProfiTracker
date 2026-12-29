package com.skbprofitracker.capture

/** Diagnostic records on one connection. No formatting or file I/O on the capture path. */
internal class PickupJournal(private val capacity: Int = 256) {
    enum class Kind {
        SACK_INPUT, STASH_INPUT, SLAYER_INPUT, INVENTORY, PENDING, ADDED, REMOVED, INVENTORY_DELIVERY, SACK_DELIVERY, DEPOSIT, RETURN, REWARD, SALE, CRAFT_INPUT,
        COMPACTION, CREDIT, REVERSE, NOT_CREDITED, AMBIGUOUS,
    }

    enum class ReviewReason(val label: String, val invariant: Boolean = false) {
        EVIDENCE_BALANCE("Evidence balance inconsistent", true),
        REVERSAL_LINK("Reversal link or amount invalid", true),
        DROP("Unresolved Slayer drop"),
        TRANSFER("Uncertain inventory transfer"),
        SACK_DETAILS("Sack details unavailable"),
        FORGE_NO_REMOVALS("Sack additions near Forge confirmation, no removals parsed"),
        DELIVERY("Ambiguous Bazaar or Stash delivery"),
        STASH_MIXED("Stash batch with unresolved additions"),
        STASH_OVERFLOW("Stash overflow, no per-item quantities in the notice"),
        STASH_PICKUP_UNRESOLVED("Stash pickup could not be attributed"),
        UNRESOLVED_CONSUMPTION("Sack decrease may be consumption"),
    }

    data class ReviewEntry(
        val atMs: Long,
        val reason: ReviewReason,
        val batch: Long,
        val item: String?,
        val detail: String?,
        val source: String?,
    )

    data class Entry(
        val atMs: Long,
        val kind: Kind,
        val item: String?,
        val amount: Long,
        val batch: Long,
        val evidence: Long,
        val remaining: Int?,
        val detail: String?,
        val credit: Long,
        val sessionDelta: Long?,
        val totalDelta: Long?,
    )

    private val entries = ArrayDeque<Entry>()
    private val reviewEntries = ArrayDeque<ReviewEntry>()
    private val reviewCounts = LongArray(ReviewReason.entries.size)
    private val evidenceBalances = LinkedHashMap<Long, Int>()
    private var batchSequence = 0L
    private var evidenceSequence = 0L
    private var creditSequence = 0L

    fun nextEvidence(): Long = ++evidenceSequence

    fun newBatch(summary: String, kind: Kind = Kind.SACK_INPUT): Long = (++batchSequence).also {
        add(kind, batch = it, detail = summary)
    }

    fun add(
        kind: Kind, item: String? = null, amount: Long = 0, batch: Long = 0,
        evidence: Long = 0, remaining: Int? = null, detail: String? = null,
        credit: Long = 0, sessionDelta: Long? = null, totalDelta: Long? = null,
    ) {
        if (evidence != 0L && remaining != null) checkBalance(evidence, amount, remaining, batch, item)
        if (kind == Kind.REVERSE && (
                amount <= 0 || credit !in 1L..creditSequence ||
                    sessionDelta == null || sessionDelta !in -amount..0L ||
                    totalDelta == null || totalDelta !in -amount..0L
            )
        ) {
            flag(ReviewReason.REVERSAL_LINK, batch, item, "credit #$credit, consumed $amount, S $sessionDelta, T $totalDelta")
        }
        if (entries.size == capacity) entries.removeFirst()
        entries.addLast(Entry(
            System.currentTimeMillis(), kind, item, amount, batch, evidence, remaining, detail?.take(320),
            credit, sessionDelta, totalDelta,
        ))
    }

    private fun checkBalance(evidence: Long, amount: Long, remaining: Int, batch: Long, item: String?) {
        val previous = evidenceBalances.remove(evidence)
        if (amount <= 0 || remaining < 0 || (previous != null && amount > previous.toLong() - remaining)) {
            flag(ReviewReason.EVIDENCE_BALANCE, batch, item,
                "evidence #$evidence, previously known $previous, used $amount, remaining $remaining")
        }
        evidenceBalances[evidence] = remaining
        if (evidenceBalances.size > MAX_EVIDENCE_BALANCES) {
            evidenceBalances.remove(evidenceBalances.keys.first())
        }
    }

    fun flag(reason: ReviewReason, batch: Long = 0, item: String? = null, detail: String? = null) {
        if (batch != 0L && !reason.invariant && reviewEntries.any { it.batch == batch && it.reason == reason }) return
        val source = if (batch == 0L) null else
            entries.lastOrNull { it.batch == batch && isBatchInput(it.kind) }?.detail
        reviewCounts[reason.ordinal]++
        if (reviewEntries.size == MAX_REVIEW_ENTRIES) reviewEntries.removeFirst()
        reviewEntries.addLast(ReviewEntry(System.currentTimeMillis(), reason, batch, item, detail?.take(160), source))
    }

    fun reviewSummary(): List<Pair<ReviewReason, Long>> = ReviewReason.entries.mapNotNull { reason ->
        reviewCounts[reason.ordinal].takeIf { it != 0L }?.let { reason to it }
    }

    fun recentReview(count: Int = 4): List<ReviewEntry> = reviewEntries.takeLast(count)

    fun credit(item: String, amount: Long, inSession: Boolean, detail: String, batch: Long = 0): Long =
        (++creditSequence).also { id ->
            add(Kind.CREDIT, item, amount, batch, detail = detail, credit = id,
                sessionDelta = if (inSession) amount else 0, totalDelta = amount)
        }

    fun recent(keys: Set<String>, count: Int = 8): List<Entry> {
        if (keys.isEmpty()) return entries.takeLast(count)
        val matched = entries.indices.filter { index ->
            val item = entries[index].item
            item != null && item in keys
        }.takeLast(count).toHashSet()
        val batches = matched.mapTo(HashSet()) { entries[it].batch }
        val credits = matched.mapTo(HashSet()) { entries[it].credit }.apply { remove(0L) }
        for (entry in entries) {
            if (entry.kind == Kind.CREDIT && entry.credit in credits) batches.add(entry.batch)
        }
        return entries.filterIndexed { index, entry ->
            index in matched || (isBatchInput(entry.kind) && entry.batch in batches) ||
                (entry.kind == Kind.CREDIT && entry.credit in credits)
        }
    }

    private fun isBatchInput(kind: Kind): Boolean =
        kind == Kind.SACK_INPUT || kind == Kind.STASH_INPUT || kind == Kind.SLAYER_INPUT

    private companion object {
        const val MAX_REVIEW_ENTRIES = 32
        const val MAX_EVIDENCE_BALANCES = 256
    }
}
