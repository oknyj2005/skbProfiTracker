package com.skbprofitracker.events.publishers

import com.skbprofitracker.environment.ConnectionState
import com.skbprofitracker.environment.TrackingEnvironment
import com.skbprofitracker.environment.TrackingScope
import com.skbprofitracker.environment.TrackingScopeChanged
import com.skbprofitracker.capture.SlayerCoinFlow
import com.skbprofitracker.capture.CommerceScreens
import com.skbprofitracker.capture.SnapshotBaseline
import com.skbprofitracker.events.EventBus
import com.skbprofitracker.events.models.ChatEvent
import com.skbprofitracker.events.models.ClientTickEvent
import com.skbprofitracker.events.models.GuiClosedEvent
import com.skbprofitracker.events.models.WorldChangedEvent
import com.skbprofitracker.tracker.Activity
import com.skbprofitracker.tracker.ActivityBucket
import com.skbprofitracker.tracker.BucketLedger
import com.skbprofitracker.utils.ChatUtils.removeFormatting
import com.skbprofitracker.utils.Debug
import com.skbprofitracker.utils.GuiUtils
import java.math.BigDecimal

/** Tracks the net coin cost of Slayer, and wallet gains from combat in other tracked activities. */
object PurseWatcher {
    private const val QUEST_STARTED = "SLAYER QUEST STARTED!"
    private const val QUEST_COMPLETE = "SLAYER QUEST COMPLETE!"
    private const val QUEST_FAILED = "SLAYER QUEST FAILED!"
    private val questCancelled = Regex("^(?:SLAYER QUEST CANCEL(?:L)?ED!|You (?:have )?cancel(?:l)?ed your Slayer Quest[.!])$", RegexOption.IGNORE_CASE)
    private const val RIFT_SLAYER = "Riftstalker Bloodfiend"
    private val MAX_SINGLE_GAIN = BigDecimal("1000000")
    private val commerceTitles = listOf("Bank", "Trade")

    private val coinFlows = ConnectionState(::SlayerCoinFlow)
    private val wallet = SnapshotBaseline<BigDecimal>()
    private var lastWalletAt = 0L
    private var lastExternalMovement = 0L
    private var lastSlayerScreenAt = 0L

    private val externalCoinMessage = Regex(
        "^(?:\\[Bazaar]|\\[Auction]|\\[Bank]|(?:You (?:have )?)?(?:deposited|withdrew|purchased|sold)\\b|You claimed\\b.*\\b(?:coins|auction)\\b|You (?:died|were killed)\\b|You lost [\\d,.]+ coins\\b)",
        RegexOption.IGNORE_CASE,
    )

    fun init() {
        EventBus.subscribe(ClientTickEvent::class, ::onClientTick)
        EventBus.subscribe(WorldChangedEvent::class) { wallet.clear() }
        EventBus.subscribe(TrackingScopeChanged::class) { clear() }
        EventBus.subscribeCapture(GuiClosedEvent::class) {
            if (isCommerceScreen(it.guiName) || (it.signEditor && InventoryItemPickupPublisher.isBazaarSignOpen())) {
                markExternalMovement(System.currentTimeMillis())
            }
        }
        EventBus.subscribeCapture(ChatEvent::class) {
            if (it.unformattedText.contains("You uncovered a treasure chest!")) ActivityBucket.onTreasureChestOpened()
        }
    }

    /** Receives server chat directly so local copies of a bank notice cannot count as a payment. */
    fun onServerChat(message: String) {
        val scope = TrackingEnvironment.captureScope ?: return
        if (ActivityBucket.current == Activity.RIFT || ActivityBucket.isInRift()) return
        val slayer = coinFlows.forScope(scope)
        val text = message.removeFormatting().trim()
        val now = System.currentTimeMillis()
        when (text) {
            QUEST_STARTED -> {
                slayer.start(now, trackCost = !ActivityBucket.isPaused)
                return
            }
            QUEST_COMPLETE -> {
                if (slayer.questEnded()) ActivityBucket.onBossSlain()
                return
            }
            QUEST_FAILED -> {
                slayer.questEnded()
                return
            }
        }
        if (questCancelled.matches(text)) {
            slayer.questEnded()
            return
        }
        if (ActivityBucket.isPaused) return
        val bank = SlayerCoinFlow.readBankCharge(text)
        when {
            bank != null -> slayer.bankCharge(bank, now)
            externalCoinMessage.containsMatchIn(text) -> markExternalMovement(now)
        }
    }

    private fun onClientTick(event: ClientTickEvent) {
        val scope = TrackingEnvironment.captureScope
        if (scope == null) {
            wallet.clear()
            return
        }
        val slayer = coinFlows.forScope(scope)
        val now = System.currentTimeMillis()
        if (GuiUtils.getCurrentChestName()?.let(::isSlayerScreen) == true) lastSlayerScreenAt = now
        observeWallet(scope, slayer, event.scoreboardLines, now)
        if (!ActivityBucket.isInRift()) {
            ActivityBucket.slayerTypeName?.takeUnless { it == RIFT_SLAYER }?.let(slayer::observeSlice)
        }
        slayer.settle(now) { settlement ->
            val charge = settlement.charge
            BucketLedger.recordSlayerCoinCost(scope, settlement.slice, charge.coins.toDouble(), charge.estimated, settlement.startedAt)
        }
    }

    private fun observeWallet(scope: TrackingScope, slayer: SlayerCoinFlow, lines: List<String>, now: Long) {
        if (ActivityBucket.isInRift()) {
            wallet.clear()
            return
        }
        val purse = lines.firstNotNullOfOrNull(SlayerCoinFlow::readPurse)
        if (purse == null) {
            if (ActivityBucket.isPaused || now - lastWalletAt > SlayerCoinFlow.WINDOW_MS) wallet.clear()
            return
        }
        if (now - lastWalletAt !in 0..SlayerCoinFlow.WINDOW_MS) wallet.clear()
        lastWalletAt = now
        val previous = wallet.advance(purse)
        if (previous == null || ActivityBucket.isPaused) return
        val delta = purse - previous
        if (delta.signum() == 0) return

        val hasBlockingScreen = GuiUtils.getBlockingScreen() != null
        val title = GuiUtils.getCurrentChestName()
        if (FossilExcavation.isOpen(title)) return
        if ((title != null && isCommerceScreen(title)) || InventoryItemPickupPublisher.isBazaarSignOpen()) {
            markExternalMovement(now)
            return
        }
        if (now - lastExternalMovement <= SlayerCoinFlow.WINDOW_MS) return

        if (delta.signum() < 0) {
            // Manual starts may debit the wallet while the Slayer menu is still open.
            val fromSlayerMenu = title != null && (isSlayerScreen(title) ||
                (title.equals("Confirm", ignoreCase = true) && now - lastSlayerScreenAt <= SlayerCoinFlow.WINDOW_MS))
            if (ActivityBucket.current != Activity.RIFT &&
                (!hasBlockingScreen || fromSlayerMenu)
            ) {
                slayer.walletDebit(delta.negate(), now)
            }
            return
        }

        val activity = ActivityBucket.bucketForPickup() ?: return
        if (hasBlockingScreen || delta > MAX_SINGLE_GAIN || !ActivityBucket.attackedRecently()) return
        if (activity == Activity.SLAYER) {
            val slice = ActivityBucket.slayerPickupSlice ?: return
            BucketLedger.recordSlayerCoinCost(scope, slice, -delta.toDouble(), estimated = false, receivedAtMs = now)
        } else {
            BucketLedger.add(activity, BucketLedger.COINS_KEY, delta.toLong(), scope = scope)
        }
        if (Debug.verbose) Debug.trace("[purse] combat gain $delta -> ${activity.bucketKey}")
    }

    private fun isSlayerScreen(title: String): Boolean =
        title.contains("Slayer", ignoreCase = true) || title.contains("Maddox", ignoreCase = true) ||
            ActivityBucket.slayerTypeNames.any { title.contains(it, ignoreCase = true) }

    private fun isCommerceScreen(title: String): Boolean =
        CommerceScreens.isBazaarTitle(title) || CommerceScreens.isAuctionTitle(title) ||
            commerceTitles.any { title.contains(it, ignoreCase = true) }

    private fun markExternalMovement(now: Long) {
        lastExternalMovement = now
        coinFlows.get(TrackingEnvironment.captureScope)?.discardRecentWalletDebits(now)
    }

    private fun clear() {
        wallet.clear()
        lastExternalMovement = 0L
        lastSlayerScreenAt = 0L
        coinFlows.clear()
    }
}
