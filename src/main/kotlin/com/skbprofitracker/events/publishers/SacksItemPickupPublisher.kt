package com.skbprofitracker.events.publishers

import com.skbprofitracker.capture.PickupJournal.Kind
import com.skbprofitracker.capture.PickupJournal.ReviewReason
import com.skbprofitracker.environment.TrackingEnvironment
import com.skbprofitracker.environment.TrackingScope
import com.skbprofitracker.events.EventBus
import com.skbprofitracker.events.models.ChatEvent
import com.skbprofitracker.items.ItemTable
import com.skbprofitracker.tracker.ActivityBucket
import com.skbprofitracker.tracker.BucketLedger
import com.skbprofitracker.utils.ChatUtils.getUnformattedString
import com.skbprofitracker.utils.ChatUtils.removeFormatting
import com.skbprofitracker.utils.CommonUtils
import com.skbprofitracker.utils.Debug
import com.skbprofitracker.utils.GuiUtils
import com.skbprofitracker.utils.ItemUtils
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.HoverEvent

/**
 * Credits items that went straight into a sack.
 *
 * Hypixel batches sack changes into a single `[Sacks] +N ...` line whose hover lists the
 * per item deltas, and that line may arrive up to ~35 seconds after the drop. Anything
 * taken out of a sack is reported the same way but as a negative delta, and those are
 * ignored: the sack is a storage container, not a source of loot.
 *
 * The tricky part is the player moving existing stacks into a sack by hand while a drop is
 * still in flight: the server reports `+1 mined + 50 moved` as a single `+51`, and crediting
 * that would invent 50 items. The inventory scanner therefore reports those manual moves
 * here as [noteManualDeposit], and they are subtracted from the chat delta before it counts.
 */
object SacksItemPickupPublisher {
    private val SACKS_TRIGGER = Regex("^\\[Sacks\\] \\+.*")
    private val SACKS_WITHDRAW_TRIGGER = Regex("^\\[Sacks\\] -.*")
    private val SACK_COUNT = Regex("""^\[Sacks] [+-]([\d,]+)""")
    private val ITEM_LINE_REGEX = Regex("(\\+[\\d,]+) (.+) \\((.+)\\)")
    private val REMOVED_LINE_REGEX = Regex("(-[\\d,]+) (.+) \\((.+)\\)")

    /** `(Last 18s.)` tells us which stretch of time the batch covers. */
    private val LAST_WINDOW = Regex("\\(Last (\\d+)s\\.\\)")

    private const val STASH_TO_SACKS_MESSAGE =
        "You have successfully transferred your items from this stash to your sacks!"


    data class SackPickup(val itemName: String, val amount: Int, val sackName: String) {
        val entry = ItemTable.get(ItemUtils.getCleanItemName(itemName))
    }

    fun init() {
        EventBus.subscribeCapture(ChatEvent::class, ::onChat)
    }

    internal data class SackBatch(
        val items: List<SackPickup>,
        val withdrawals: List<SackPickup>,
        val windowMs: Long,
        val receivedAtMs: Long,
        val scope: TrackingScope,
        val journalBatch: Long,
    )

    private fun onChat(event: ChatEvent) {
        val scope = TrackingEnvironment.captureScope ?: return

        CommonUtils.runWithCatching("Failed to handle chat message in sacks item pickup publisher") {
            val text = event.unformattedText
            when {
                SACKS_TRIGGER.matches(text) || SACKS_WITHDRAW_TRIGGER.matches(text) -> {
                    val hovers = sackHovers(event.message)
                    val items = parseItems(hovers, "Added items:", ITEM_LINE_REGEX)
                    val withdrawals = parseItems(hovers, "Removed items:", REMOVED_LINE_REGEX)
                    val settlement = PickupSettlement.session(scope)
                    val journal = settlement.reconciliation.journal
                    val hover = hovers.take(3).joinToString(" | ") { it.take(120).replace('\n', ' ') }
                    val batchId = journal.newBatch(text.take(100) + " | hover excerpt: " + hover.ifEmpty { "(none)" })

                    if (items.isEmpty() && withdrawals.isEmpty()) {
                        val count = SACK_COUNT.find(text)?.groupValues?.get(1)?.replace(",", "")?.toLongOrNull() ?: 0L
                        if (count > 0 || hovers.any { it.isNotBlank() }) {
                            val detail = if (hovers.isEmpty()) "no supported text hover" else "text hover produced no item rows"
                            journal.flag(ReviewReason.SACK_DETAILS, batchId, detail = detail)
                        }
                    }

                    if (items.isNotEmpty() || withdrawals.isNotEmpty()) {
                        // Give the inventory scan a moment to record the matching
                        // decrease as a deposit, otherwise a quick "put it back" is credited
                        // as fresh loot before the deposit exists. Both halves travel together
                        // so a compaction line can cancel its own raw materials.
                        val windowMs = LAST_WINDOW.find(text)
                            ?.groupValues?.get(1)?.toLongOrNull()?.times(1_000L) ?: 0L
                        val now = System.currentTimeMillis()
                        // Hypixel can send a batch after the environment lock that covers time before it.
                        if (now - windowMs >= TrackingEnvironment.confirmedAt) {
                            settlement.queueSack(SackBatch(items, withdrawals, windowMs, now, scope, batchId))
                        }
                    }
                }

                text == STASH_TO_SACKS_MESSAGE -> PickupSettlement.session(scope).let {
                    it.transferStash(System.currentTimeMillis())
                }
            }
        }
    }

    /** Records a stack the player moved into a sack by hand, so it is not read as loot later. */
    internal fun applyBatch(batch: SackBatch, settlement: PickupSettlement.Session, now: Long) =
        applySettledBatch(batch, settlement, now, allowClosing = false)

    internal fun applySettledBatch(batch: SackBatch, settlement: PickupSettlement.Session, now: Long, allowClosing: Boolean) {
        val scope = batch.scope
        val allowed = if (allowClosing) TrackingEnvironment.canSettle(scope) else TrackingEnvironment.captureScope == scope
        if (!allowed) return
        // Even with the sack screen open this line still carries real loot mined earlier, so it
        // is not dropped wholesale: the observed moves are netted against the batch.
        // The message's window is relative to receipt, even if processing waits for an inventory scan.
        val observedAt = batch.receivedAtMs - batch.windowMs
        val target = ActivityBucket.pickupTargetForSettlement(scope, observedAt, allowClosing)
        val reconciliation = settlement.reconciliation
        val journal = reconciliation.journal
        val nonLootDeliveries = reconciliation.deliveries
        val buffer = reconciliation.buffer
        val forgeConsumption = settlement.forge.wasRecentConsumption(batch.receivedAtMs, batch.windowMs)
        if (forgeConsumption && batch.items.isNotEmpty() && batch.withdrawals.isEmpty()) {
            journal.flag(ReviewReason.FORGE_NO_REMOVALS, batch.journalBatch)
        }

        val removed = batch.withdrawals
            .mapNotNull { pickup ->
                val entry = pickup.entry ?: return@mapNotNull null
                journal.add(Kind.REMOVED, entry.key, pickup.amount.toLong(), batch.journalBatch)
                entry.key to pickup.amount
            }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, amounts) -> amounts.sum() }
            .toMutableMap()
        for (entry in removed.entries) {
            val sold = reconciliation.matchSale(entry.key, entry.value, batch.receivedAtMs, batch.windowMs, batch.journalBatch)
            val crafted = reconciliation.matchCraftInput(entry.key, entry.value - sold, batch.receivedAtMs, batch.windowMs, batch.journalBatch)
            if (sold + crafted == 0) continue
            entry.setValue(entry.value - sold - crafted)
            nonLootDeliveries.removeSack(entry.key, sold + crafted)
            if (sold > 0) Debug.decision("[sacks] sale ${entry.key} -$sold")
            if (crafted > 0) Debug.decision("[sacks] crafted input ${entry.key} -$crafted")
        }

        val additions = batch.items.mapNotNull { pickup ->
            if (pickup.amount <= 0) return@mapNotNull null
            val entry = pickup.entry ?: return@mapNotNull null
            journal.add(Kind.ADDED, entry.key, pickup.amount.toLong(), batch.journalBatch)
            settlement.prepareSack(entry.key, now)
            val gain = reconciliation.matchGain(entry.key, pickup.amount, batch.receivedAtMs, batch.windowMs, now, batch.journalBatch)
            entry to gain
        }
        val available = additions.groupingBy { it.first.key }.fold(0) { sum, item -> sum + item.second }
        val stashTransfer = if (additions.isEmpty()) null else
            settlement.transfers.consumeSackBatch(batch.receivedAtMs, batch.windowMs, available)
        val movedByKey = stashTransfer?.moved?.toMutableMap()
        val gains = additions.map { (entry, gain) ->
            // The stash notice carries no item quantities. Keep processing the removals and
            // settle known positive matches even when the remaining positive amount is ambiguous.
            val stored = movedByKey?.get(entry.key) ?: 0
            val moved = minOf(stored, gain)
            if (moved > 0) {
                movedByKey!![entry.key] = stored - moved
                journal.add(Kind.NOT_CREDITED, entry.key, moved.toLong(), batch.journalBatch, detail = "stash page transfer")
            }
            val uncertain = stashTransfer?.includesUnknown == true
            val excess = gain - moved
            if (uncertain && excess > 0) {
                Debug.decision("[sacks] ambiguous stash batch ${entry.key} +$excess")
                journal.add(Kind.NOT_CREDITED, entry.key, excess.toLong(), batch.journalBatch, detail = "ambiguous stash")
                journal.flag(ReviewReason.STASH_MIXED, batch.journalBatch, entry.key)
            }
            entry to if (uncertain) 0 else excess
        }

        val bucket = target?.takeIf { !ActivityBucket.isPaused }
            ?.let { BucketLedger.storage(it.activity, it.slice, it.scope) }
        val poolPrefix = if (target != null && bucket != null && BucketLedger.acceptsTotal(target, observedAt)) {
            "${target.activity.bucketKey}/${target.slice.orEmpty()}/${bucket.totalRevision}/"
        } else null
        var compactionHappened = false
        fun creditGain(entry: ItemTable.Entry, amount: Int) {
            if (amount <= 0) return
            var fresh = amount
            val parent = entry.compactsFrom?.let { ItemTable.get(ItemUtils.getCleanItemName(it)) }
            if (parent != null) {
                var rawRemoved = removed[parent.key] ?: 0
                val excluded = nonLootDeliveries.excludedCompaction(parent.key, entry.key, rawRemoved, fresh, entry.compactRatio)
                if (excluded.inputs > 0) {
                    rawRemoved -= excluded.inputs
                    removed[parent.key] = rawRemoved
                    fresh -= excluded.products
                    compactionHappened = true
                    Debug.decision("[non-loot] compaction ${entry.key} -${excluded.products} (excluded input)")
                    journal.add(Kind.COMPACTION, entry.key, excluded.products.toLong(), batch.journalBatch, detail = "excluded input")
                }

                if (poolPrefix != null) {
                    val conversion = buffer.reconcileSackCompaction(
                        poolPrefix + parent.key, fresh, entry.compactRatio, rawRemoved, now,
                    )
                    if (conversion.directRemoval > 0) {
                        removed[parent.key] = rawRemoved - conversion.directRemoval
                        nonLootDeliveries.removeSack(parent.key, conversion.directRemoval)
                        compactionHappened = true
                    }
                    if (conversion.remainingProducts != fresh) {
                        journal.add(Kind.COMPACTION, entry.key, (fresh - conversion.remainingProducts).toLong(), batch.journalBatch,
                            detail = "${parent.key}: ${conversion.directRemoval} direct, ${conversion.pooledRemoval} pooled")
                        Debug.decision(
                            "[sacks] compaction ${fresh - conversion.remainingProducts} ${entry.key} " +
                                "from -${conversion.directRemoval} ${parent.key}, ${conversion.pooledRemoval} pooled, " +
                                "+${conversion.newlyAddedInputs} new input",
                        )
                    }
                    fresh = conversion.remainingProducts
                    // A single Sack notification can skip the intermediate gem tier.
                    // Expand only products supported by lower-tier removals.
                    val lower = ItemTable.compactionRecipe(parent.key)
                    val lowerUnits = lower?.let {
                        (removed[it.first] ?: 0).toLong() + buffer.pooledInputs(poolPrefix + it.first, now)
                    } ?: 0L
                    val rawPerProduct = (lower?.second ?: 0).toLong() * entry.compactRatio
                    val lowerLeft = lowerUnits - conversion.newlyAddedInputs.toLong() * (lower?.second ?: 0)
                    val expand = when {
                        lowerLeft > 0 && rawPerProduct > 0 ->
                            minOf(fresh.toLong(), (lowerLeft + rawPerProduct - 1) / rawPerProduct).toInt()
                        fresh > 0 && conversion.newlyAddedInputs == 0 &&
                            reconciliation.hasRewardInput(entry.key, batch.receivedAtMs, batch.windowMs) -> 1
                        else -> 0
                    }
                    fresh -= expand
                    val inputs = conversion.newlyAddedInputs + expand * entry.compactRatio
                    if (inputs > 0) {
                        val raw = reconciliation.matchGain(
                            parent.key, inputs, batch.receivedAtMs, batch.windowMs, now, batch.journalBatch,
                        )
                        creditGain(parent, raw)
                    }
                } else if (entry.compactRatio > 0) {
                    // Walk down the compaction chain in this same batch without touching cross-batch pools.
                    // Subtract only the exact lower-tier deficit left after higher-tier removals.
                    var tierKey = entry.key
                    var needed = fresh.toLong()
                    repeat(5) {
                        val recipe = ItemTable.compactionRecipe(tierKey) ?: return@repeat
                        val (parentKey, ratio) = recipe
                        if (ratio <= 0 || needed <= 0L) return@repeat
                        val required = if (needed > Long.MAX_VALUE / ratio) Long.MAX_VALUE else needed * ratio
                        val available = (removed[parentKey] ?: 0).toLong().coerceAtLeast(0L)
                        val direct = minOf(available, required)
                        if (direct > 0L) {
                            removed[parentKey] = (available - direct).toInt()
                            nonLootDeliveries.removeSack(parentKey, direct.toInt())
                        }
                        needed = required - direct
                        tierKey = parentKey
                    }
                }
            }

            if (fresh <= 0) return
            if (target == null || bucket == null) {
                // Evidence for an existing announcement only. A null slice cannot create loot.
                if (target == null && !ActivityBucket.isPaused && settlement.drops.delivery(
                        entry.key, fresh, batch.receivedAtMs, "sack", batch.windowMs + 15_000L,
                        observedAt = observedAt, sackStart = observedAt.takeIf { batch.windowMs > 0 })) return
                journal.add(Kind.NOT_CREDITED, entry.key, fresh.toLong(), batch.journalBatch, detail = "no eligible activity")
                return
            }

            settlement.settleSack(target, entry.key, fresh, batch)
        }
        for ((entry, amount) in gains) creditGain(entry, amount)

        val unknownCraft = reconciliation.mayHaveUnknownCraftInput(batch.receivedAtMs, batch.windowMs)
        val forgeAt = if (forgeConsumption && !unknownCraft) settlement.forge.lastConfirmation(batch.receivedAtMs) else null
        val spansPostTotal = target != null && BucketLedger.acceptsTotal(target, batch.receivedAtMs)
        for ((key, amount) in removed) {
            if (amount <= 0) continue
            nonLootDeliveries.removeSack(key, amount)
            if (bucket == null || !spansPostTotal) {
                buffer.takeSkipped(key, amount, now)
                continue
            }
            // A leftover removal is either a stack the player pulled out, or the raw half of a
            // compaction whose product has not been reported yet. Neither may be counted again.
            // When poolPrefix == null (batch spans Total reset), only match already-observed withdrawals
            // without reserving a speculative future pendingWithdrawal that could eat fresh post-reset loot.
            val unbound = settlement.noteWithdrawal(
                key, amount, bucket, unknownCraft || forgeConsumption,
                batch.journalBatch, batch.receivedAtMs, forgeAt, reservePending = poolPrefix != null,
            )
            if (poolPrefix != null && unbound > 0 && ItemTable.isCompactionParent(key)) {
                buffer.notePossibleConversion(poolPrefix + key, key, unbound, batch.receivedAtMs, compactionHappened)
            }
        }
    }

    private fun sackHovers(message: Component): List<String> =
        message.siblings.mapNotNull { part ->
            val hover = part.style.hoverEvent as? HoverEvent.ShowText ?: return@mapNotNull null
            if (!part.getUnformattedString().contains(" item")) return@mapNotNull null
            hover.value.getUnformattedString()
        }

    private fun parseItems(hovers: List<String>, heading: String, line: Regex): List<SackPickup> =
        buildList {
            for (text in hovers) {
                if (!text.contains(heading)) continue
                for (match in line.findAll(text)) {
                    val amount = match.groupValues[1].trimStart('+', '-').replace(",", "").toIntOrNull() ?: continue
                    val itemName = match.groupValues[2].trim().removeFormatting()
                    if (amount > 0 && itemName.isNotBlank()) {
                        add(SackPickup(itemName, amount, match.groupValues[3].removeFormatting()))
                    }
                }
            }
        }
}
