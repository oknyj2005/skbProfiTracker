package com.skbprofitracker.events.publishers

import com.skbprofitracker.capture.ContainerTransferTracker
import com.skbprofitracker.capture.ForgeClaimTracker
import com.skbprofitracker.capture.NonLootDeliveries
import com.skbprofitracker.capture.PickupJournal.Kind
import com.skbprofitracker.capture.PickupJournal.ReviewReason
import com.skbprofitracker.capture.PickupReconciliation
import com.skbprofitracker.capture.PickupSettlementEngine
import com.skbprofitracker.capture.SlayerDrop
import com.skbprofitracker.capture.SlayerDropSettlement
import com.skbprofitracker.tracker.Activity
import com.skbprofitracker.capture.StashRecovery
import com.skbprofitracker.capture.StashTransfers
import com.skbprofitracker.environment.ConnectionState
import com.skbprofitracker.environment.TrackingEnvironment
import com.skbprofitracker.environment.TrackingScope
import com.skbprofitracker.environment.TrackingScopeChanged
import com.skbprofitracker.environment.TrackingScopeClosing
import com.skbprofitracker.events.models.GameClosedEvent
import com.skbprofitracker.events.EventBus
import com.skbprofitracker.events.models.ClientTickEvent
import com.skbprofitracker.events.models.WorldChangedEvent
import com.skbprofitracker.items.ItemTable
import com.skbprofitracker.tracker.ActivityBucket
import com.skbprofitracker.tracker.BucketLedger
import com.skbprofitracker.utils.CommonUtils
import com.skbprofitracker.utils.Debug
import com.skbprofitracker.utils.ItemUtils
import com.skbprofitracker.utils.data.BucketData

/** Applies the engine's ordered work to the Minecraft-side activity and ledger. */
internal object PickupSettlement {
    private val sessions = ConnectionState { Session(checkNotNull(TrackingEnvironment.captureScope)) }
    private val inventoryScanner = InventoryItemPickupPublisher::scanTick

    /** Install before the persistent ledger takes its final snapshot. */
    fun registerFinalSettlement() {
        EventBus.subscribe(GameClosedEvent::class) {
            val scope = TrackingEnvironment.closingScope ?: return@subscribe
            CorpseLootPublisher.finish(scope)
            sessions.get(scope)?.finish(System.currentTimeMillis())
        }
        EventBus.subscribe(TrackingScopeClosing::class) {
            CorpseLootPublisher.finish(it.scope)
            sessions.get(it.scope)?.finish(System.currentTimeMillis())
        }
    }

    fun init() {
        EventBus.subscribe(TrackingScopeChanged::class) { sessions.clear() }
        EventBus.subscribe(WorldChangedEvent::class) {
            sessions.get(TrackingEnvironment.scope)?.onWorldChanged(System.currentTimeMillis())
        }
        EventBus.subscribe(ClientTickEvent::class) {
            val scope = TrackingEnvironment.captureScope
            if (scope == null) InventoryItemPickupPublisher.onCaptureUnavailable()
            else session(scope).tick(System.currentTimeMillis())
        }
    }

    fun session(scope: TrackingScope): Session {
        check(TrackingEnvironment.captureScope == scope)
        return sessions.forScope(scope)
    }

    fun current(): Session? = sessions.get(TrackingEnvironment.captureScope)

    internal class Session(private val scope: TrackingScope) {
        internal data class RecordedCredit(
            val item: BucketLedger.ItemCredit, val journalId: Long, val observed: Long,
            val sack: Boolean = false, val sackCandidate: Boolean = false,
        ) : PickupSettlementEngine.LedgerEvidence {
            override val unmatched get() = item.remaining + item.edited
        }
        private sealed interface Batch {
            data class Sack(val data: SacksItemPickupPublisher.SackBatch) : Batch
            data class Stash(
                val key: String,
                val gain: StashRecovery.Recovered<ActivityBucket.PickupTarget>,
                val journalId: Long,
                val evidenceRevision: Long,
            ) : Batch
        }

        val reconciliation = PickupReconciliation().apply { recipe = ItemTable::compactionRecipe }
        var containers = ContainerTransferTracker(reconciliation.journal, ItemTable::compactionRecipe)
            private set
        val drops: SlayerDropSettlement<RecordedCredit> = SlayerDropSettlement<RecordedCredit>(reconciliation.journal, { drop, at, batch ->
            post(ActivityBucket.PickupTarget(Activity.SLAYER, drop.slayer.questName, scope),
                drop.key, drop.amount, at, batch, drop = drop)
        }, { receipt, batch -> reverse(receipt, receipt.item.amount, "helmet deleted", batch) },
            { drop, at, batch, source ->
                val receipt = post(ActivityBucket.PickupTarget(Activity.SLAYER, drop.slayer.questName, scope),
                    drop.key, drop.amount, at, batch, drop = drop, recovery = source == "stash recovery")
                if (receipt != null && source != "stash recovery") {
                    engine.rememberCredit(drop.key, drop.amount, receipt.item.atMs, receipt.copy(sack = source == "sack"))
                }
                receipt
            })
        val forge = ForgeClaimTracker()
        private val stash = StashRecovery<ActivityBucket.PickupTarget>()
        private var stashEvidenceRevision = 0L
        private val engine = PickupSettlementEngine<ActivityBucket.PickupTarget, Batch, RecordedCredit>(BucketLedger::deliveryCutoff)
        val transfers = StashTransfers(reconciliation.journal::nextEvidence)
        private val carriedSplitCredits = ArrayDeque<RecordedCredit>()
        init {
            transfers.onUnknownIcon = { key, amount ->
                reconciliation.journal.flag(ReviewReason.STASH_MIXED, item = key, detail = "Unmeasured icon +$amount")
            }
            reconciliation.deliveries.correctSplit = { key, at, amount, sack, observed ->
                val live = engine.reverseUnique(key, amount.toLong(), observed, {
                    it.item.isCurrentForDelivery(settlingClose) && it.sack == sack && it.observed == at && it.item.amount == amount.toLong()
                }, windowMs = NonLootDeliveries.SACK_DELAY_MS) { credit, n -> reverse(credit, n, "split Forge claim") } == amount.toLong()
                if (live) true else {
                    carriedSplitCredits.removeAll { observed - it.item.atMs > NonLootDeliveries.SACK_DELAY_MS || it.unmatched <= 0L }
                    val carried = carriedSplitCredits.singleOrNull {
                        it.item.key == key && it.unmatched == amount.toLong() &&
                            it.item.isCurrentForDelivery(settlingClose) && it.sack == sack &&
                            it.observed == at && it.item.amount == amount.toLong()
                    }
                    if (carried != null && reverse(carried, amount.toLong(), "split Forge claim") == amount.toLong()) {
                        carriedSplitCredits.remove(carried)
                        true
                    } else false
                }
            }
        }
        private val deliveries = DeliveryBook(engine, reconciliation.deliveries, transfers, reconciliation.journal, ::onReversed)
        private var stashPage: Map<String, Int> = emptyMap()
        private var measuredStash: Set<String>? = null
        private var multiplePages = false
        @JvmOverloads
        fun observeStash(items: Map<String, Int>, now: Long, pageChanged: Boolean,
                         measured: Set<String>? = null, paged: Boolean = false) {
            measuredStash = measured
            multiplePages = paged
            if (!pageChanged) for ((key, count) in stashPage) {
                val decrease = count - (items[key] ?: 0)
                if (decrease > 0) transfers.observeDecrease(key, decrease, now)
            }
            stashPage = items
        }

        fun transferStash(now: Long) {
            val known = stashPage.filterKeys { measuredStash?.contains(it) == true }
            transfers.toSacks(now, known, stashPage.filter { it.value == 1 && it.key !in known }.keys, multiplePages)
            // The next slot update must not add the same measured quantity again.
            if (known.isNotEmpty()) stashPage = stashPage - known.keys
            // Keep the page baseline for a slot packet arriving after the chat line.
            stashEvidenceRevision++
            stash.invalidate()
        }

        private class MeasuredPickup(val recovery: StashRecovery.Recovered<ActivityBucket.PickupTarget>, val revision: Long)
        private val pendingRecovery = mutableMapOf<String, MeasuredPickup>()
        private var pendingNameAt: Long? = null
        private val namedBeforeReset = mutableMapOf<String, Long>()
        private var finished = false
        private var settlingClose = false
        private val inventoryApplied = ::applyInventory
        private val delayedBatchApplied = ::applyDelayedBatch

        private fun canWriteScope(allowClosing: Boolean = settlingClose): Boolean =
            if (allowClosing) TrackingEnvironment.canSettle(scope) else TrackingEnvironment.captureScope == scope

        fun tick(now: Long, scanInventory: () -> Boolean = inventoryScanner) =
            runTick(now, allowClosing = false, scanInventory = scanInventory)

        private fun runTick(now: Long, allowClosing: Boolean, scanInventory: () -> Boolean) {
            if (finished || !canWriteScope(allowClosing)) return
            val previousClosing = settlingClose
            settlingClose = allowClosing
            try {
                stash.expire(now)
                if (!allowClosing && stash.hasOverflow) stash.validateTarget(stashTarget(now))
                val scanned = engine.tick(now, inventoryApplied, delayedBatchApplied, scanInventory)
                deliveries.tick(now, allowClosing)
                drops.tick(now, ActivityBucket.isPaused)
                if (scanned) reconciliation.deliveries.prune(now)
            } finally {
                settlingClose = previousClosing
            }
        }

        private fun applyDelayedBatch(batch: Batch, now: Long) {
            CommonUtils.runWithCatching("Failed to settle a delayed pickup batch") {
                when (batch) {
                    is Batch.Sack -> SacksItemPickupPublisher.applySettledBatch(batch.data, this, now, allowClosing = settlingClose)
                    is Batch.Stash -> applyStash(batch)
                }
            }
        }

        fun queueSack(batch: SacksItemPickupPublisher.SackBatch) = engine.queueSack(
            Batch.Sack(batch), batch.receivedAtMs, batch.withdrawals.mapNotNullTo(mutableSetOf()) {
                it.entry?.key
            },
        )

        fun queueInventory(
            key: String, amount: Int, at: Long, target: ActivityBucket.PickupTarget?,
            stashScreen: Boolean = false, matchRemovals: Boolean = false, parentDecrease: Int = 0,
        ) {
            val page = containers.candidate(key, at)
            val wait = if (page != null || stashScreen || reconciliation.deliveries.hasInventoryReceipt(key, at))
                NonLootDeliveries.TRANSACTION_MS else NonLootDeliveries.INVENTORY_WAIT_MS
            val deferMatch = (page != null && !stashScreen) || deliveries.awaitingExactSplit(key)
            val moved = if (deferMatch) 0 else transfers.matchIncoming(key, amount, at, stashScreen) { id, used, left ->
                reconciliation.journal.add(Kind.NOT_CREDITED, key, used.toLong(), evidence = id, remaining = left, detail = "stash arrival")
            }
            val reserved = moved > 0 && deliveries.mixedArrival(key, amount - moved, at)
            engine.queueInventory(key, amount - moved, at, target, stashScreen, matchRemovals, parentDecrease, page, wait,
                matchedStash = moved, reserved = reserved)
        }

        @JvmOverloads
        fun queueTransaction(key: String, amount: Int, at: Long, target: ActivityBucket.PickupTarget?,
                             matchRemovals: Boolean = true, parentDecrease: Int = 0) {
            engine.queueInventory(key, amount, at, target, matchRemovals = matchRemovals,
                parentDecrease = parentDecrease, waitMs = NonLootDeliveries.TRANSACTION_MS, transaction = true)
        }

        fun queueSackCandidate(key: String, amount: Int, at: Long, target: ActivityBucket.PickupTarget?) {
            engine.queueInventory(key, amount, at, target, waitMs = NonLootDeliveries.TRANSACTION_MS, sackCandidate = true)
        }

        fun settleInventory(now: Long) = engine.settleInventory(now, inventoryApplied)

        fun finish(now: Long) {
            if (finished || !TrackingEnvironment.canSettle(scope)) return
            val previousClosing = settlingClose
            settlingClose = true
            try {
                // No further client scans. Do not fast-forward time to turn unconfirmed inputs into loot.
                runTick(now, allowClosing = true) { false }
                onWorldChanged(now)
                drops.tick(now, ActivityBucket.isPaused)
                finished = true
            } finally {
                settlingClose = previousClosing
            }
        }

        fun onWorldChanged(now: Long) {
            if (finished || TrackingEnvironment.scope != scope) return
            val previousClosing = settlingClose
            settlingClose = true
            try {
                // Resolve old snapshots against their own pages and receipts. The next
                // world's baseline is never compared to this inventory.
                deliveries.tick(now, allowClosing = true)
                carriedSplitCredits.removeAll {
                    now - it.item.atMs > NonLootDeliveries.SACK_DELAY_MS || it.unmatched <= 0L ||
                        it.item.amount !in 1..Int.MAX_VALUE ||
                        !reconciliation.deliveries.hasProvisional(it.item.key, it.observed, it.item.amount.toInt(), it.sack)
                }
                engine.drainWorld(onCreditCleared = { credit ->
                    if (credit.item.amount in 1..Int.MAX_VALUE &&
                        reconciliation.deliveries.hasProvisional(credit.item.key, credit.observed, credit.item.amount.toInt(), credit.sack)) {
                        carriedSplitCredits.addLast(credit)
                    }
                }) { gain ->
                    if (!gain.sackCandidate) settleGain(gain, now, closing = true)
                }
                deliveries.worldChanged(now)
                containers = ContainerTransferTracker(reconciliation.journal, ItemTable::compactionRecipe)
                reconciliation.buffer.clear()
                drops.worldChanged(now)
                transfers.clear()
                pendingNameAt = null
                reconciliation.onWorldChanged(now)
                invalidateStash()
            } finally {
                settlingClose = previousClosing
            }
        }

        fun invalidateStash(keepPickupName: Boolean = false) {
            stashEvidenceRevision++
            pendingRecovery.clear()
            if (!keepPickupName) namedBeforeReset.clear()
            stashPage = emptyMap()
            measuredStash = null
            multiplePages = false
            stash.invalidate(keepPickupName)
        }

        private fun stashUnits(product: String, raw: String): Long {
            var key = product
            var units = 1L
            repeat(5) {
                if (key == raw) return units
                val recipe = ItemTable.compactionRecipe(key) ?: return 0
                if (recipe.second <= 1 || units > Int.MAX_VALUE / recipe.second) return 0
                units *= recipe.second
                key = recipe.first
            }
            return 0
        }

        // A command can finish after the ordinary 600 ms inventory settlement.
        // Only reverse an unambiguous recent inventory row. A numbered raw pickup
        // uses DeliveryBook as usual unless its exact compacted form is visible.
        private fun lateStash(raw: String, amount: Int?, now: Long, recovered: Boolean): Boolean {
            if (engine.pendingStash(now) { stashUnits(it, raw) > 0 }) return false
            val (credit, units) = engine.stashCredits(now) {
                !it.sack && !it.sackCandidate && it.item.currentForDelivery &&
                    now - it.observed in NonLootDeliveries.INVENTORY_WAIT_MS..NonLootDeliveries.TRANSACTION_MS &&
                    stashUnits(it.item.key, raw) > 0
            }.singleOrNull() ?: return false
            val key = credit.item.key
            if (amount != null && (key == raw || units * stashUnits(key, raw) != amount.toLong())) return false
            if (amount == null && recovered) return true // Already credited once.
            return engine.reverseUnique(key, units, now, { it === credit }) { row, count ->
                reverse(row, count, "late stash pickup")
            } == units
        }

        fun onStashChat(message: String, now: Long) {
            when {
                message.startsWith("One or more items didn't fit") -> {
                    val storage = StashRecovery.overflowStorage(message) ?: return
                    val target = stashTarget(now)
                    stash.onOverflow(storage, target, now)
                    if (target != null) {
                        val journal = reconciliation.journal
                        val batch = journal.newBatch(message, Kind.STASH_INPUT)
                        journal.flag(ReviewReason.STASH_OVERFLOW, batch, detail = target.slice ?: target.activity.name)
                    }
                }
                message.startsWith("From stash: ") -> {
                    pendingNameAt = now
                    StashRecovery.retrievedName(message)?.let { name ->
                        stash.onRetrievedName(name, now)
                        ItemTable.getChatKeys(ItemUtils.getCleanItemName(name)).singleOrNull()?.let {
                            namedBeforeReset[it] = now
                        }
                    }
                }
                message.startsWith("You picked up ") -> {
                    val pickup = StashRecovery.pickup(message)
                    if (pickup == null) {
                        if (" stash!" in message) transfers.unresolved(now)
                        return
                    }
                    pendingNameAt = null
                    stash.validateTarget(stashTarget(now))
                    val names = stash.recentNames(now)
                    val proof = if (pickup.emptied) stash.pendingRecovery(pickup.storage, now) else null
                    var matchedKey: String? = null
                    val recovered = stash.onPickup(pickup, now) { name, amount ->
                        matchedKey = ItemTable.getChatKeys(ItemUtils.getCleanItemName(name)).singleOrNull()
                        matchedKey?.let {
                            val namedAt = namedBeforeReset.remove(it)
                            if (!lateStash(it, amount, now, false)) deliveries.pickup(it, amount, now, namedAt)
                        }
                    }
                    val journal = reconciliation.journal
                    val batch = journal.newBatch(message, Kind.STASH_INPUT)
                    val key = matchedKey
                    if (key == null) {
                        val keys = names.mapNotNull { ItemTable.getChatKeys(ItemUtils.getCleanItemName(it)).singleOrNull() }
                        if (keys.isEmpty() || keys.size < names.size) transfers.unresolved(now)
                        for (named in keys) {
                            namedBeforeReset.remove(named)
                            pendingRecovery.remove(named)
                            if (pickup.emptied && lateStash(named, null, now, proof != null)) continue
                            transfers.unknown(named, now, pickup.storage == StashRecovery.Storage.ITEM)
                            if (proof != null) pendingRecovery[named] = MeasuredPickup(proof, stashEvidenceRevision)
                        }
                        journal.flag(ReviewReason.STASH_PICKUP_UNRESOLVED, batch)
                    } else if (recovered != null) {
                        // This proof is complete now. Bind it to the original drop before a
                        // world change can invalidate the unconfirmed Stash baseline.
                        val slice = recovered.target.takeIf { it.activity == Activity.SLAYER }?.slice
                        if (!drops.delivery(key, recovered.amount, recovered.observedAt, "stash recovery", slice = slice)) {
                            engine.queueSack(Batch.Stash(key, recovered, batch, stashEvidenceRevision), now)
                        }
                    } else if (!ActivityBucket.isPaused && pickup.storage == StashRecovery.Storage.ITEM) {
                        drops.confirmStash(key, pickup.amount ?: return, now)
                    }
                }
            }
        }

        private fun stashTarget(now: Long): ActivityBucket.PickupTarget? =
            if (ActivityBucket.bucketForPickup() == null) null else ActivityBucket.pickupTargetAt(scope, now)

        private fun applyStash(batch: Batch.Stash) {
            if (ActivityBucket.isPaused) return
            val journal = reconciliation.journal
            if (batch.evidenceRevision != stashEvidenceRevision) {
                journal.flag(ReviewReason.STASH_PICKUP_UNRESOLVED, batch.journalId, batch.key, "intervening delivery or context change")
                return
            }
            val gain = batch.gain
            post(gain.target, batch.key, gain.amount.toLong(), gain.observedAt, batch.journalId, recovery = true)
        }

        private fun afterTransfers(gain: PickupSettlementEngine.InventoryGain<ActivityBucket.PickupTarget>): Int {
            val journal = reconciliation.journal
            val moved = gain.page?.let { containers.take(gain.key, gain.amount, gain.at, it) } ?: 0
            if (moved == gain.amount) return 0
            val withdrawn = reconciliation.buffer.takePendingWithdrawal(gain.key, gain.amount - moved, gain.at)
            if (withdrawn > 0) journal.add(Kind.NOT_CREDITED, gain.key, withdrawn.toLong(), detail = "sack withdrawal")
            val through = engine.evidenceThrough(gain)
            val unknown = transfers.consumeUnknown(gain.key, gain.at, ItemTable::compactionRecipe)
            if (unknown != null) {
                val amount = gain.amount - moved - withdrawn
                val proof = pendingRecovery[unknown.first]
                if (proof != null && proof.revision == stashEvidenceRevision && !ActivityBucket.isPaused &&
                    proof.recovery.target == gain.target && amount > 0) {
                    val original = proof.recovery
                    if (!drops.delivery(gain.key, amount, original.observedAt, "stash recovery", slice = original.target.slice))
                        post(original.target, gain.key, amount.toLong(), original.observedAt, recovery = true)
                } else if (unknown.second.itemStash && !ActivityBucket.isPaused) {
                    drops.confirmStash(gain.key, amount, gain.at)
                }
                return 0
            }
            val pending = pendingNameAt?.let { gain.at - it in -NonLootDeliveries.INVENTORY_WAIT_MS..3_000L } == true
            val left = transfers.remainder(gain.key, gain.amount - moved - withdrawn, gain.at, gain.stashScreen || pending,
                engine.evidenceThrough(gain)) { id, used, left ->
                journal.add(Kind.NOT_CREDITED, gain.key, used.toLong(), evidence = id, remaining = left, detail = "stash transfer")
            } ?: run {
                journal.flag(ReviewReason.STASH_PICKUP_UNRESOLVED, item = gain.key)
                0
            }
            return left - transfers.compacted(gain.key, left, gain.at, through, ItemTable::compactionRecipe)
        }

        private fun applyInventory(gain: PickupSettlementEngine.InventoryGain<ActivityBucket.PickupTarget>, now: Long) =
            settleGain(gain, now, closing = false)

        private fun settleGain(gain: PickupSettlementEngine.InventoryGain<ActivityBucket.PickupTarget>, now: Long, closing: Boolean) {
            val buffer = reconciliation.buffer
            val journal = reconciliation.journal
            var available = afterTransfers(gain)
            if (available <= 0) return
            val transferred = gain.matchedStash > 0 || available < gain.amount
            if (gain.matchRemovals && !reconciliation.deliveries.hasInventoryReceipt(gain.key, gain.at, engine.evidenceThrough(gain))) {
                val recipe = InventoryItemPickupPublisher.compactionRecipe(gain.key)
                if (recipe != null) {
                    val (parent, ratio) = recipe
                    val products = buffer.takeCredit(gain.key, available, gain.at)
                    val result = buffer.reconcileInventoryCompaction(parent, products, ratio, gain.parentDecrease, gain.at)
                    if (result.directRemoval > 0) journal.add(Kind.COMPACTION, gain.key,
                        (products - result.remainingProducts).toLong(), detail = "$parent existing ${result.directRemoval}, new ${result.newlyAddedInputs}")
                    if (result.newlyAddedInputs > 0) {
                        settleGain(PickupSettlementEngine.InventoryGain(parent, result.newlyAddedInputs, gain.at, gain.target, page = gain.page), now, closing)
                    }
                    available = result.remainingProducts
                }
                available = buffer.takeCredit(gain.key, available, gain.at) { recipe }
                if (available <= 0) return
            }
            if (gain.waitMs == NonLootDeliveries.TRANSACTION_MS && gain.deliveryCandidate) {
                val pending = engine.pendingQuantity(gain.key, gain.at, gain.at + NonLootDeliveries.TRANSACTION_MS)
                if (pending > 0) reconciliation.deliveries.confirmSplitClaim(gain.key, gain.at, pending + available)
            }
            val excluded = excludeDelivery(gain, available)
            val reward = reconciliation.matchInventoryReward(gain.key, available - excluded, gain.at)
            var remaining = available - excluded - reward
            if (remaining <= 0 || ActivityBucket.isPaused) return
            val covered = gain.page?.let { containers.coveredProducts(gain.key, gain.at, it) } ?: 0
            if (covered > 0 || reconciliation.hasRewardInput(gain.key, gain.at)) {
                val (parent, ratio) = ItemTable.compactionRecipe(gain.key) ?: return
                val expand = minOf(remaining, maxOf(covered, 1), Int.MAX_VALUE / ratio)
                settleGain(PickupSettlementEngine.InventoryGain(parent, expand * ratio, gain.at, gain.target,
                    page = gain.page), now, closing)
                remaining -= expand
                if (remaining == 0) return
            }
            if (!canWriteScope(closing || settlingClose)) return
            val eligible = gain.target?.takeIf { it.activity == Activity.SLAYER && gain.deliveryCandidate &&
                gain.matchRemovals && !closing && gain.matchedStash == 0 }?.slice
            if (drops.delivery(gain.key, remaining, gain.at, "inventory", slice = eligible)) return
            if (closing && now - gain.at < gain.waitMs && !transferred && excluded == 0 && reward == 0) {
                journal.flag(ReviewReason.TRANSFER, item = gain.key, detail = "unconfirmed inventory at world boundary x$remaining")
                return
            }
            val target = gain.target ?: run {
                journal.add(Kind.NOT_CREDITED, gain.key, remaining.toLong(), detail = "no eligible inventory target")
                return
            }
            post(target, gain.key, remaining.toLong(), gain.at, sackCandidate = gain.sackCandidate)
        }

        fun settleSack(target: ActivityBucket.PickupTarget, key: String, amount: Int, batch: SacksItemPickupPublisher.SackBatch) {
            val start = batch.receivedAtMs - batch.windowMs
            if (drops.delivery(key, amount, batch.receivedAtMs, "sack", batch.windowMs + 15_000L,
                    slice = target.takeIf { it.activity == Activity.SLAYER }?.slice, observedAt = start,
                    sackStart = start.takeIf { batch.windowMs > 0 })) return
            post(target, key, amount.toLong(), batch.receivedAtMs - batch.windowMs, batch.journalBatch,
                sackReceived = batch.receivedAtMs)
        }

        /** The only place ordinary pickup sources post confirmed quantities. Attribution
         * uses observation time; delayed Sack matching uses packet arrival time. */
        private fun post(
            target: ActivityBucket.PickupTarget, key: String, quantity: Long, observed: Long, batch: Long = 0,
            sackReceived: Long? = null, sackCandidate: Boolean = false, recovery: Boolean = false, drop: SlayerDrop? = null,
        ): RecordedCredit? {
            if (quantity <= 0 || target.scope != scope || !canWriteScope() || ActivityBucket.isPaused) return null
            val journal = reconciliation.journal
            val item = if (drop != null) BucketLedger.addSettledSlayerDrop(drop, observed, scope, allowClosing = settlingClose)
                else BucketLedger.addSettled(target.activity, key, quantity, target.slice, observed, scope, allowClosing = settlingClose)
            if (item == null) {
                journal.add(Kind.NOT_CREDITED, key, quantity, batch, detail = "ledger rejected")
                return null
            }
            val label = target.slice ?: target.activity.name
            val id = journal.credit(key, item.amount, item.bookedInSession, if (recovery) "stash · $label" else label, batch)
            val receipt = RecordedCredit(item, id, sackReceived ?: observed, sackReceived != null, sackCandidate)
            if (!recovery) ActivityBucket.onWeakSignal(target.activity, observed)
            if (drop == null && !recovery) engine.rememberCredit(key, item.amount, item.atMs, receipt)
            return receipt
        }

        fun beginBazaar(now: Long) = deliveries.beginMarket(now)
        fun endBazaar() = deliveries.endMarket()

        fun latePurchase(key: String, id: Long, now: Long, sackOnly: Boolean) = deliveries.purchase(key, id, now, sackOnly)

        private fun reverse(credit: RecordedCredit, quantity: Long, reason: String, batch: Long = 0): Long {
            val reversed = BucketLedger.reverseSettledCredit(credit.item, quantity, allowClosing = settlingClose)
            if (reversed.consumed > 0) reconciliation.journal.add(Kind.REVERSE, credit.item.key,
                reversed.consumed, batch, detail = reason, credit = credit.journalId,
                sessionDelta = -reversed.session, totalDelta = -reversed.total)
            if (reversed.consumed > 0 && reason != "helmet deleted") onReversed(credit)
            return reversed.consumed
        }

        private fun onReversed(credit: RecordedCredit) {
            if (credit.item.remaining == 0L) drops.reversed { it.journalId == credit.journalId }
        }

        private fun excludeDelivery(gain: PickupSettlementEngine.InventoryGain<ActivityBucket.PickupTarget>, amount: Int): Int {
            deliveries.refreshDisputes(gain.key, gain.at, settlingClose)
            return reconciliation.deliveries.takeInventory(gain.key, amount, gain.at, engine.evidenceThrough(gain)) { id, used, left, origin ->
                reconciliation.journal.add(Kind.INVENTORY_DELIVERY, gain.key, used.toLong(), evidence = id, remaining = left, detail = origin)
            }
        }

        fun prepareSack(key: String, now: Long) {
            deliveries.refreshDisputes(key, now, settlingClose)
            consumePendingDelivery(key, Int.MAX_VALUE)
        }

        fun consumePendingDelivery(key: String, amount: Int) {
            engine.matchDeliveries(key, amount) { gain, used -> excludeDelivery(gain, used) }
        }

        fun noteWithdrawal(
            key: String, amount: Int, bucket: BucketData, mayBeConsumption: Boolean,
            batch: Long, now: Long, forgeAt: Long?, reservePending: Boolean = true,
        ): Int {
            if (key.isBlank() || amount <= 0) return 0
            val buffer = reconciliation.buffer
            val journal = reconciliation.journal
            val explained = buffer.takeSkipped(key, amount, now)
            val cancelled = engine.matchWithdrawal(key, amount - explained, now)
            if (cancelled > 0) {
                journal.add(Kind.NOT_CREDITED, key, cancelled.toLong(), batch, detail = "withdrawal matched pending gain")
            }
            val unmatched = amount - explained - cancelled
            val bound = engine.reverseRecent(key, unmatched.toLong(), now, {
                it.sackCandidate && it.item.bucket === bucket && now - it.observed in 0..15_000L
            }) { credit, quantity -> reverse(credit, quantity, "late Sack withdrawal", batch) }.toInt()
            val unexplained = unmatched - bound
            if (unexplained <= 0) return 0
            fun reverseExact(outstanding: Int) = if (outstanding != amount) 0 else engine.reverseUnique(key, outstanding.toLong(), now, {
                !it.sack && !it.sackCandidate && it.item.isCurrentForDelivery(settlingClose) && it.item.bucket === bucket &&
                    now - it.observed in 0..7_000L && (forgeAt == null || it.observed > forgeAt)
            }) { credit, quantity -> reverse(credit, quantity, "sack withdrawal", batch) }.toInt()
            if (mayBeConsumption) {
                // A post-confirmation withdrawal can still be matched, but never
                // reverse earlier mining or reserve future arrivals as Forge input.
                if (forgeAt != null && reverseExact(unexplained) == unexplained) return 0
                journal.add(Kind.AMBIGUOUS, key, unexplained.toLong(), batch, detail = "forge or unrecognized craft consumption")
                journal.flag(ReviewReason.UNRESOLVED_CONSUMPTION, batch, key, "unresolved decrease: $unexplained")
                return 0
            }
            val waiting = drops.matchWithdrawal(key, unexplained, now) { slice, observed ->
                val target = ActivityBucket.PickupTarget(Activity.SLAYER, slice, scope)
                now <= BucketLedger.deliveryCutoff(target, observed) &&
                    BucketLedger.storage(Activity.SLAYER, slice, scope) === bucket
            }
            if (waiting > 0) {
                journal.add(Kind.NOT_CREDITED, key, waiting.toLong(), batch, detail = "withdrawal before Slayer notice")
            }
            val outstanding = unexplained - waiting
            if (outstanding <= 0) return 0
            val undone = reverseExact(outstanding)
            if (undone > 0) Debug.decision("[sacks] undo +$undone $key (withdrawn right after it was credited)")
            if (outstanding > undone) journal.flag(ReviewReason.TRANSFER, batch, key, "unmatched withdrawal x${outstanding - undone}")
            if (reservePending) buffer.notePendingWithdrawal(key, outstanding - undone, now)
            return outstanding - undone
        }

    }
}
