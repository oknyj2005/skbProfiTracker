package com.skbprofitracker.capture

/** A completed delivery, as announced by the server. Order setup and fill notices are not deliveries. */
internal data class PurchaseDelivery(val name: String, val amount: Int, val canEnterSack: Boolean, val sackOnly: Boolean = false) {
    companion object {
        private val bazaar = Regex(
            """^\[Bazaar] (?:Bought ([\d,]+)x (.+?) for [\d,.]+ coins|Claimed ([\d,]+)x (.+?) worth [\d,.]+ coins bought for [\d,.]+ each|Cancelled! Refunded ([\d,]+)x (.+?) from cancelling Sell Offer)(?:!|!? (?:to|into) your sacks!)$""",
        )
        private val auction = Regex("""^You (?:purchased (.+?) for [\d,.]+ coins!|claimed (.+?) from .+'s auction!)$""")
        private val stack = Regex("""^([\d,]+)x (.+)$""")
        private val suffixStack = Regex("""^(.+?) x([\d,]+)$""")
        private val npc = Regex("""^You bought (?:back )?(.+?)(?: for [\d,.]+ [Cc]oins)?!$""")
        fun parse(text: String): PurchaseDelivery? {
            val message = withoutChatRepeat(text)
            bazaar.matchEntire(message)?.let { match ->
                val (bought, boughtName, claimed, claimedName, refunded, refundedName) = match.destructured
                return delivery(
                    bought.ifEmpty { claimed }.ifEmpty { refunded },
                    boughtName.ifEmpty { claimedName }.ifEmpty { refundedName },
                    true,
                    sackOnly = message.endsWith(" your sacks!"),
                )
            }
            auction.matchEntire(message)?.let { match ->
                val (purchased, claimed) = match.destructured
                val name = purchased.ifEmpty { claimed }
                val sized = stack.matchEntire(name) ?: return PurchaseDelivery(name, 1, false)
                return delivery(sized.groupValues[1], sized.groupValues[2], false)
            }
            npc.matchEntire(message)?.let { match ->
                val name = match.groupValues[1]
                stack.matchEntire(name)?.let { return delivery(it.groupValues[1], it.groupValues[2], false) }
                suffixStack.matchEntire(name)?.let { return delivery(it.groupValues[2], it.groupValues[1], false) }
                return delivery("1", name, false)
            }
            return null
        }

        private fun delivery(quantity: String, name: String, canEnterSack: Boolean, sackOnly: Boolean = false): PurchaseDelivery? {
            val count = quantity.replace(",", "").toIntOrNull()?.takeIf { it > 0 } ?: return null
            return PurchaseDelivery(name.trim(), count, canEnterSack, sackOnly)
        }
    }
}

private val chatRepeat = Regex("""(?<=[!.])\s+\(x[\d,]+\)$""")

private fun withoutChatRepeat(text: String): String = text.trim().replace(chatRepeat, "")

internal data class ItemQuantity(val name: String, val amount: Int) {
    companion object {
        private val sale = Regex("""^\[Bazaar] (?:Sold |Sell Offer Setup! )([\d,]+)x (.+?) for [\d,.]+ coins[.!]$""")
        private val bulkSale = Regex(
            """^\[Bazaar] Sold ([\d,]+) items?(?: from (?:your )?(sacks|inventory))? for [\d,.]+ coins(?: from (?:your )?(sacks|inventory))?[.!]$""",
            RegexOption.IGNORE_CASE,
        )
        private val craft = Regex("""^You Supercrafted (.+?)(?: x([\d,]+))?!$""")

        fun sale(text: String): ItemQuantity? {
            val (amount, name) = sale.matchEntire(withoutChatRepeat(text))?.destructured ?: return null
            return quantity(name, amount)
        }

        fun bulkSale(text: String): BulkSale? {
            val (amount, before, after) = bulkSale.matchEntire(withoutChatRepeat(text))?.destructured ?: return null
            val count = amount.replace(",", "").toIntOrNull()?.takeIf { it > 0 } ?: return null
            val source = when (before.ifEmpty { after }.lowercase()) {
                "sacks" -> BulkSaleSource.SACK
                "inventory" -> BulkSaleSource.INVENTORY
                else -> null
            }
            return BulkSale(count, source)
        }

        fun craft(text: String): ItemQuantity? {
            val (name, amount) = craft.matchEntire(withoutChatRepeat(text))?.destructured ?: return null
            return quantity(name, amount.ifEmpty { "1" })
        }

        private fun quantity(name: String, amount: String): ItemQuantity? =
            amount.replace(",", "").toIntOrNull()?.takeIf { it > 0 }?.let { ItemQuantity(name.trim(), it) }
    }
}

internal enum class BulkSaleSource { SACK, INVENTORY }

internal data class BulkSale(val amount: Int, val source: BulkSaleSource?)

internal object CommerceScreens {
    private val bazaarTitles = listOf(
        "Bazaar", "Order options", "Instant Buy", "Buy Order", "Instant Sell", "Sell Offer", "Manage Orders",
    )

    fun isBazaarTitle(title: String?): Boolean = title != null && !ForgeClaimTracker.isForgeScreenTitle(title) &&
        (bazaarTitles.any { title.contains(it, ignoreCase = true) } || " ➜ " in title)

    fun isAuctionTitle(title: String): Boolean = title.contains("Auction", ignoreCase = true)

    fun isStashTitle(title: String?): Boolean = title?.contains("Stash", ignoreCase = true) == true

    fun isStashPickup(text: String): Boolean = text.startsWith("From stash:") ||
        (text.startsWith("You picked up ") && " stash!" in text)
}

/** Tracks the inventory rewrite around Bazaar menus and the server's sell confirmation. */
internal class BazaarInventoryContext(private val graceMs: Long) {
    private var closedAt: Long? = null
    private var sellAt: Long? = null

    fun onClose(now: Long) {
        closedAt = now
    }

    fun onChat(message: String, now: Long) {
        if (message == "[Bazaar] Putting goods in escrow..." || message == "[Bazaar] Submitting sell offer..." ||
            message.startsWith("[Bazaar] Sell Offer Setup!") || message.startsWith("[Bazaar] Sold ")
        ) sellAt = now
    }

    fun justClosed(now: Long): Boolean = withinGrace(closedAt, now)

    fun protectsInventory(screenOpen: Boolean, now: Long): Boolean =
        screenOpen || justClosed(now) || withinGrace(sellAt, now)

    private fun withinGrace(observedAt: Long?, now: Long): Boolean =
        observedAt != null && now - observedAt in 0 until graceMs

    fun clear() {
        closedAt = null
        sellAt = null
    }
}

internal class ForgeClaimTracker {
    private var activeContainerId = -1
    data class Click(val key: String, val at: Long)
    private val claimedSlots = mutableMapOf<Int, Click>()

    fun releaseFailed(click: Click) {
        val slot = claimedSlots.entries.singleOrNull { it.value == click }?.key ?: return
        claimedSlots.remove(slot)
    }
    private var closedAtMs: Long? = null
    private val processConfirmations = ArrayDeque<Long>()

    /** Read the displayed result before vanilla's click prediction moves it around. */
    fun onSlotClick(
        containerId: Int,
        slotId: Int,
        title: String?,
        isTopSlot: Boolean,
        itemKey: String?,
        count: Int,
        loreLines: List<String>,
        now: Long,
    ): Pair<String, Int>? {
        if (!isForgeMainTitle(title) || !isTopSlot || itemKey.isNullOrBlank() || count <= 0) return null
        if (loreLines.any { it.contains("Time Remaining:", ignoreCase = true) }) return null
        if (containerId != activeContainerId) {
            activeContainerId = containerId
            claimedSlots.clear()
        }
        if (claimedSlots[slotId]?.let { now - it.at <= NonLootDeliveries.CLAIM_MS } == true) return null
        claimedSlots[slotId] = Click(itemKey, now)
        return itemKey to count
    }

    fun noteProcessConfirmed(now: Long) {
        while (processConfirmations.firstOrNull()?.let { now - it > MAX_CONSUMPTION_LOOKBACK_MS } == true) {
            processConfirmations.removeFirst()
        }
        processConfirmations.addLast(now)
    }

    fun processJustConfirmed(now: Long): Boolean =
        processConfirmations.lastOrNull()?.let { now - it in 0..CLOSE_GRACE_MS } == true

    fun lastConfirmation(at: Long): Long? = processConfirmations.lastOrNull { it <= at }

    fun wasRecentConsumption(receivedAtMs: Long, windowMs: Long): Boolean {
        val lookback = (windowMs + SACK_DELIVERY_SLOP_MS).coerceIn(SACK_CONSUMPTION_MS, MAX_CONSUMPTION_LOOKBACK_MS)
        return processConfirmations.any { it in (receivedAtMs - lookback)..receivedAtMs }
    }

    fun onClosed(now: Long) {
        closedAtMs = now
    }

    fun justClosed(now: Long): Boolean = closedAtMs?.let { now - it in 0..CLOSE_GRACE_MS } == true

    companion object {
        const val CLOSE_GRACE_MS = 5_000L
        private const val SACK_CONSUMPTION_MS = 35_000L
        private const val MAX_CONSUMPTION_LOOKBACK_MS = 120_000L

        fun isForgeMainTitle(title: String?): Boolean = title?.trim()?.equals("The Forge", ignoreCase = true) == true

        fun isConfirmTitle(title: String?): Boolean = title?.contains("Confirm Process", ignoreCase = true) == true

        fun isForgeScreenTitle(title: String?): Boolean = isForgeMainTitle(title) || isConfirmTitle(title) ||
            title?.contains("Select Process", ignoreCase = true) == true
    }
}

/** Shared quantities for rewards and purchases that don't belong to the active tracker. */
internal class NonLootDeliveries(private val nextEvidence: (() -> Long)? = null) {
    enum class ClaimState { PENDING, CONFIRMED, CANCELLED }

    private class Receipt(
        val id: Long,
        val keys: Set<String>,
        var amount: Int,
        val at: Long,
        val canEnterSack: Boolean,
        val sackOnly: Boolean = false,
        val origin: String,
        var disputed: Boolean = false,
        var claim: ClaimState? = if (origin == "forge") ClaimState.PENDING else null,
    ) {
        var provisional: Part? = null
        var started = false
    }
    private val receipts = ArrayDeque<Receipt>()
    private var receiptSequence = 0L
    private fun nextReceiptId(): Long = nextEvidence?.invoke() ?: ++receiptSequence
    // A partial first arrival is provisional until the other channel corroborates it.
    private class Part(val at: Long, val amount: Int, val sack: Boolean)
    var correctSplit: (String, Long, Int, Boolean, Long) -> Boolean = { _, _, _, _, _ -> false }
    private val inventoryStock = mutableMapOf<String, Int>()
    private val sackStock = mutableMapOf<String, Int>()

    fun record(keys: Set<String>, amount: Int, at: Long, canEnterSack: Boolean, origin: String = "delivery", sackOnly: Boolean = false): Long {
        if (keys.isEmpty() || amount <= 0) return 0
        prune(at)
        val id = nextReceiptId()
        receipts.addLast(Receipt(id, keys, amount, at, canEnterSack, sackOnly, origin = origin))
        return id
    }

    fun balance(id: Long): Int = receipts.firstOrNull { it.id == id }?.amount ?: 0

    // Neither a delayed Sack batch nor an inventory scan may spend a disputed balance.
    fun dispute(id: Long, disputed: Boolean) {
        receipts.firstOrNull { it.id == id }?.disputed = disputed
    }

    /** Settle this receipt only. Do not draw from a neighbouring Forge or purchase receipt. */
    fun settleReceipt(id: Long, amount: Int): Int {
        val receipt = receipts.first { it.id == id }
        require(amount in 1..receipt.amount)
        receipt.amount -= amount
        if (receipt.amount == 0) receipts.remove(receipt)
        return receipt.amount
    }

    // The first portion may have already been credited while the slot still looked full.
    // Only a successful reversal reduces the number of units owed by this claim.
    private fun confirm(receipt: Receipt, key: String, now: Long, requirePart: Boolean = false): Boolean {
        val part = receipt.provisional
        if (part != null && correctSplit(key, part.at, part.amount, part.sack, now)) {
            receipt.amount -= part.amount
            receipt.started = true
        } else if (requirePart) return false
        receipt.provisional = null
        receipt.claim = ClaimState.CONFIRMED
        return true
    }

    fun confirmRemovedClaims(key: String, removed: Int, now: Long) {
        var left = removed
        for (receipt in receipts) {
            if (receipt.claim != ClaimState.PENDING || key !in receipt.keys || now - receipt.at !in 0..CLAIM_MS) continue
            if (receipt.amount > left) break
            left -= receipt.amount
            confirm(receipt, key, now)
            if (left == 0) break
        }
    }

    fun resolveClaim(key: String?, success: Boolean, now: Long): ForgeClaimTracker.Click? {
        val candidates = receipts.filter { it.claim == ClaimState.PENDING && now - it.at in 0..CLAIM_MS &&
            (key == null || key in it.keys) }
        // Positive slot updates are FIFO. A failure before the next scan belongs
        // to the latest pending attempt when all candidates are the same product.
        if (success && candidates.any { it.keys != candidates.first().keys }) return null
        val claim = (if (success) candidates.firstOrNull() else candidates.lastOrNull()) ?: return null
        if (success) confirm(claim, key ?: claim.keys.first(), now)
        else claim.claim = ClaimState.CANCELLED
        return claim.keys.singleOrNull()?.let { ForgeClaimTracker.Click(it, claim.at) }
    }

    fun confirmSplitClaim(key: String, firstAt: Long, available: Long) {
        var left = available
        for (claim in receipts) {
            if (claim.claim != ClaimState.PENDING || key !in claim.keys || firstAt - claim.at !in 0..CLAIM_MS) continue
            if (left < claim.amount) break
            left -= claim.amount
            confirm(claim, key, firstAt)
        }
    }

    /** Match a possible transfer to the sack before adding the units to its tracked stock. */
    fun recordSackTransfer(key: String, amount: Int, at: Long) {
        if (amount <= 0) return
        prune(at)
        receipts.addLast(Receipt(nextReceiptId(), setOf(key), amount, at, canEnterSack = true, sackOnly = true, origin = "transfer"))
    }

    fun takeInventory(key: String, amount: Int, observedAt: Long, through: Long = Long.MAX_VALUE, onMatch: ((Long, Int, Int, String) -> Unit)? = null): Int {
        val excluded = take(key, amount, observedAt - CLAIM_MS, observedAt + TRANSACTION_MS, false, onMatch, through)
        if (excluded > 0) inventoryStock.merge(key, excluded, Int::plus)
        return excluded
    }

    fun hasInventoryReceipt(key: String, observedAt: Long, through: Long = Long.MAX_VALUE): Boolean = receipts.any {
        it.at <= through && !it.disputed && !it.sackOnly && key in it.keys && it.claim != ClaimState.CANCELLED &&
            observedAt - it.at in -TRANSACTION_MS..(if (it.claim != null) CLAIM_MS else INVENTORY_LAG_MS)
    }

    fun takeSack(key: String, amount: Int, observedAt: Long, batchWindowMs: Long, onMatch: ((Long, Int, Int, String) -> Unit)? = null): Int {
        // The advertised window can be shorter than the notification delay. A 5s batch
        // containing 834 purchased items reached the client 7s after the claim.
        val lookback = (batchWindowMs + SACK_DELIVERY_SLOP_MS).coerceIn(SACK_DELIVERY_SLOP_MS, SACK_DELAY_MS)
        val excluded = take(key, amount, observedAt - lookback, observedAt + TRANSACTION_MS, true, onMatch)
        if (excluded > 0) sackStock.merge(key, excluded, Int::plus)
        return excluded
    }

    private fun take(
        key: String, amount: Int, oldest: Long, newest: Long, sack: Boolean,
        onMatch: ((Long, Int, Int, String) -> Unit)?, through: Long = Long.MAX_VALUE,
    ): Int {
        if (amount <= 0 || receipts.isEmpty()) return 0
        var outstanding = amount
        var tentative: Receipt? = null
        val iterator = receipts.iterator()
        while (iterator.hasNext() && outstanding > 0) {
            val receipt = iterator.next()
            if (receipt.disputed || receipt.at > through || receipt.at > newest || key !in receipt.keys) continue
            val part = receipt.provisional
            // An already split Forge claim can outlive the advertised Sack batch.
            if (receipt.at < oldest && !(sack && (receipt.started || part?.sack == false))) continue
            if (if (sack) !receipt.canEnterSack else receipt.sackOnly) continue
            val age = newest - TRANSACTION_MS - receipt.at
            if (receipt.claim == ClaimState.CANCELLED) continue
            if (receipt.claim != null) {
                if (age !in 0..CLAIM_MS && !(sack && age in 0..SACK_DELAY_MS)) continue
                if (receipt.claim == ClaimState.PENDING) {
                    // Same-channel inventory needs an exact, distinct second scan in
                    // the close grace period, without a competing same-item receipt.
                    val complementary = part != null && if (part.sack != sack) {
                        outstanding >= receipt.amount - part.amount
                    } else {
                        !sack && age <= ForgeClaimTracker.CLOSE_GRACE_MS && newest - TRANSACTION_MS > part.at &&
                            outstanding == receipt.amount - part.amount && receipts.none {
                                it !== receipt && !it.sackOnly && it.claim != ClaimState.CANCELLED && key in it.keys
                            }
                    }
                    if (!complementary || !confirm(receipt, key, newest - TRANSACTION_MS, requirePart = true)) {
                        if (receipt.at < oldest) continue
                        if (outstanding < receipt.amount && age > INVENTORY_WAIT_MS) {
                            if (tentative == null && part == null) tentative = receipt
                            continue
                        }
                        receipt.provisional = null
                        receipt.claim = ClaimState.CONFIRMED
                    }
                }
                receipt.started = true
            } else if (!sack && age > INVENTORY_LAG_MS) continue
            val used = minOf(outstanding, receipt.amount)
            outstanding -= used
            receipt.amount -= used
            onMatch?.invoke(receipt.id, used, receipt.amount, receipt.origin)
            if (receipt.amount == 0) iterator.remove()
        }
        // A later receipt may already have explained some or all of this stack.
        if (outstanding > 0 && tentative != null) {
            tentative.provisional = Part(newest - TRANSACTION_MS, outstanding, sack)
        }
        return amount - outstanding
    }

    fun hasProvisional(key: String, at: Long, amount: Int, sack: Boolean): Boolean =
        receipts.any {
            it.claim == ClaimState.PENDING && key in it.keys &&
                it.provisional?.let { part -> part.at == at && part.amount == amount && part.sack == sack } == true
        }

    fun prune(now: Long) {
        while (receipts.firstOrNull()?.let { now - it.at > SACK_DELAY_MS + INVENTORY_WAIT_MS * 2 } == true) {
            receipts.removeFirst()
        }
    }

    fun removeInventory(key: String, quantity: Int, transferredToSack: Boolean = false): Int {
        val removed = removeStock(inventoryStock, key, quantity)
        if (transferredToSack && removed > 0) sackStock.merge(key, removed, Int::plus)
        return removed
    }

    fun removeSack(key: String, quantity: Int) {
        removeStock(sackStock, key, quantity)
    }

    internal data class ExcludedCompaction(val products: Int, val inputs: Int)

    /**
     * An observed removal paired with its output can explain excluded input. If the last output
     * combines excluded and mined units, leave that product out and preserve the mined raw
     * credit. There is no fractional item row or reliable ordering inside a signed sack batch.
     */
    fun excludedCompaction(key: String, product: String, removed: Int, products: Int, ratio: Int): ExcludedCompaction {
        if (ratio <= 0 || products <= 0) return ExcludedCompaction(0, 0)
        val pairedInputs = minOf(removed / ratio, products) * ratio
        val excluded = removeStock(sackStock, key, pairedInputs)
        if (excluded <= 0) return ExcludedCompaction(0, 0)
        val suppressed = 1 + (excluded - 1) / ratio
        sackStock.merge(product, suppressed, Int::plus)
        return ExcludedCompaction(suppressed, suppressed * ratio)
    }

    private fun removeStock(stock: MutableMap<String, Int>, key: String, quantity: Int): Int {
        val existing = stock[key] ?: return 0
        val removed = minOf(existing, quantity.coerceAtLeast(0))
        val left = existing - removed
        if (left == 0) stock.remove(key) else stock[key] = left
        return removed
    }

    fun clear() {
        receipts.clear()
        inventoryStock.clear()
        sackStock.clear()
    }

    companion object {
        const val TRANSACTION_MS = 2_000L
        const val CLAIM_MS = 10_000L
        const val INVENTORY_WAIT_MS = 600L
        const val INVENTORY_LAG_MS = 5_000L
        internal const val SACK_DELAY_MS = 35_000L
    }
}
