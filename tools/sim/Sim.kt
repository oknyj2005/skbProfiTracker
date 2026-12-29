import com.google.gson.JsonParser
import com.skbprofitracker.capture.ContainerTransferTracker
import com.skbprofitracker.capture.SlayerDrop
import com.skbprofitracker.capture.SlayerDropAnnouncements
import com.skbprofitracker.capture.SlayerDropSettlement
import com.skbprofitracker.capture.ReceiptPlanner
import com.skbprofitracker.capture.CaptureBuffer
import com.skbprofitracker.capture.BazaarInventoryContext
import com.skbprofitracker.capture.BulkSale
import com.skbprofitracker.capture.BulkSaleSource
import com.skbprofitracker.capture.CombatActions
import com.skbprofitracker.capture.CommerceScreens
import com.skbprofitracker.capture.ForgeClaimTracker
import com.skbprofitracker.capture.ItemQuantity
import com.skbprofitracker.capture.EssenceDeduper
import com.skbprofitracker.capture.ExcavationRewardBlock
import com.skbprofitracker.capture.ConfirmedConsumableUses
import com.skbprofitracker.capture.ConsumableClick
import com.skbprofitracker.capture.NonLootDeliveries
import com.skbprofitracker.capture.PickupReconciliation
import com.skbprofitracker.capture.PickupJournal
import com.skbprofitracker.capture.PickupSettlementEngine
import com.skbprofitracker.capture.PurchaseDelivery
import com.skbprofitracker.capture.RemovalVerdict
import com.skbprofitracker.capture.RiftBossRun
import com.skbprofitracker.capture.RiftBossTier
import com.skbprofitracker.capture.SackDeposits
import com.skbprofitracker.capture.SlayerCoinFlow
import com.skbprofitracker.capture.SlayerConsumableCosts
import com.skbprofitracker.capture.StashRecovery
import com.skbprofitracker.capture.StashTransfers
import com.skbprofitracker.capture.ScanRules
import com.skbprofitracker.capture.ScreenKind
import com.skbprofitracker.environment.Environment
import com.skbprofitracker.environment.TrackingScope
import com.skbprofitracker.items.LootSources
import com.skbprofitracker.tracker.ActivitySignals
import com.skbprofitracker.tracker.CrystalHollowsGate
import com.skbprofitracker.tracker.GlaciteTravel
import com.skbprofitracker.tracker.PickupHistory
import com.skbprofitracker.tracker.ResetConfirmation
import com.skbprofitracker.tracker.ResetConfirmation.Method
import com.skbprofitracker.tracker.SlayerType
import com.skbprofitracker.utils.enums.Alignment
import com.skbprofitracker.utils.data.SkbData
import com.skbprofitracker.utils.gui.OverlayHitbox
import com.skbprofitracker.utils.gui.RowViewport
import com.skbprofitracker.utils.gui.alignedRowLeft
import java.io.File

/**
 * Replays the scanner's pure rules with fake data, so the riskiest decisions can be checked
 * without launching the game. Run with tools/sim/run.sh.
 */
private var failures = 0
private var checks = 0

private fun check(name: String, actual: Any?, expected: Any?) {
    checks++
    if (actual == expected) {
        println("  ok   $name")
    } else {
        failures++
        println("  FAIL $name  expected=$expected actual=$actual")
    }
}

private enum class ActivityKind { MINING, SLAYER, OTHER }

fun main() {
    qaRegressionChecks()
    for ((stock, mined) in listOf(140 to 30, 160 to 0, 150 to 170, 0 to 160)) {
        val buffer = CaptureBuffer()
        val final = stock + mined
        val decrease = stock - final % 160
        buffer.addRemoval("ore", decrease, 100L)
        val result = buffer.reconcileInventoryCompaction("ore", final / 160, 160, decrease, 100L)
        check("inventory compaction $stock + $mined", stock + result.newlyAddedInputs + 160 * result.remainingProducts, final)
    }
    runEnvironmentChecks(::check)
    settlementChecks()

    println("Rift boss tracking")
    run {
        val run = RiftBossRun()
        val data = SkbData()
        run.start()
        run.observe(listOf("Slayer Quest", "Riftstalker Bloodfiend IV", "Slay the boss!"))
        run.observe(emptyList())
        check("Rift retains the tier after the sidebar disappears", run.complete(10_000)?.also(data.rift::recordRiftBoss), RiftBossTier.IV)
        check("a repeated Rift completion cannot count twice", run.complete(10_001), null)

        run.start()
        check("a stale completion after auto-start cannot count twice", run.complete(10_002), null)
        run.observe(listOf("Slayer Quest", "Riftstalker Bloodfiend V", "Slay the boss!"))
        check("Rift records the second tier independently", run.complete(20_000)?.also(data.rift::recordRiftBoss), RiftBossTier.V)
        run.start()
        run.observe(listOf("Boss slain!", "Slayer Quest", "Riftstalker Bloodfiend V"))
        run.end()
        check("a cancelled Rift quest does not count as a kill", run.complete(30_000), null)
        check("Rift counts one IV and one V", data.rift.sessionRiftBossTiers, mapOf("IV" to 1L, "V" to 1L))
        check("Rift counts never touch the ordinary Slayer ledger", data.slayer.totalBosses to data.slayerTypes.size, 0L to 0)

        val unknown = RiftBossRun()
        unknown.start()
        check("a completion with no known tier is still a Rift kill", unknown.complete(50_000)?.also(data.rift::recordRiftBoss), RiftBossTier.UNKNOWN)
        data.clearSessions()
        check("Rift reset clears session kills and preserves totals", data.rift.sessionBosses to data.rift.totalBosses, 0L to 3L)
        check("Rift reset clears only the session tier counts",
            data.rift.sessionRiftBossTiers.toMap() to data.rift.totalRiftBossTiers.toMap(),
            emptyMap<String, Long>() to mapOf("IV" to 1L, "V" to 1L, "UNKNOWN" to 1L))
    }

    println("Slayer regions")
    run {
        val sven = SlayerType.SVEN
        check("Sven matches Hub Ruins with case and whitespace variants", sven.matchesLocation("Hub", "  rUiNs  "), true)
        check("Sven does not match Hub Graveyard", sven.matchesLocation("Hub", "Graveyard"), false)
        for (cave in listOf("Howling Cave", "Soul Cave", "Spirit Cave", "New Wolves cave")) {
            check("Sven matches The Park $cave", sven.matchesLocation("the park", cave), true)
        }
        check("Sven does not match Birch Park", sven.matchesLocation("The Park", "Birch Park"), false)
        check("The new cave name does not match outside The Park", sven.matchesLocation("Hub", "New Wolves cave"), false)
        check("Sven matches the Moonglade Marsh zone", sven.matchesLocation("", "Moonglade Marsh"), true)
        check("Sven matches Moonglade's Edge", sven.matchesLocation("Moonglade Marsh", "Moonglade's Edge"), true)
        check("Sven matches Ancient Ruins", sven.matchesLocation("moonglade marsh", "Ancient Ruins"), true)
        check("Sven accepts the Galatea area alias", sven.matchesLocation("GALATEA", "Ancient Ruins"), true)
        check("Revenant does not match Ancient Ruins", SlayerType.REVENANT.matchesLocation("Moonglade Marsh", "Ancient Ruins"), false)
        check("Voidgloom does not match Moonglade's Edge", SlayerType.VOIDGLOOM.matchesLocation("Moonglade Marsh", "Moonglade's Edge"), false)
        check("Revenant still matches Graveyard", SlayerType.REVENANT.matchesLocation("Hub", " graveyard "), true)
        check("Voidgloom still matches Void Sepulture", SlayerType.VOIDGLOOM.matchesLocation("The End", "Void Sepulture"), true)
    }

    runSlayerDropReplay(::check)

    println("Bazaar inventory and loot source validation")
    run {
        val sourceFile = File("src/main/resources/assets/skbprofitracker/items.json")
        val sources = sourceFile.reader(Charsets.UTF_8).use { LootSources(JsonParser.parseReader(it).asJsonObject) }
        val blue = "GOBLIN_EGG_BLUE"
        val sven = SlayerType.SVEN.questName
        val spider = SlayerType.TARANTULA.questName
        val bazaar = BazaarInventoryContext(1_500L)
        val deliveries = NonLootDeliveries()
        val refund = "[Bazaar] Cancelled! Refunded 10x Blue Goblin Egg from cancelling Sell Offer!"

        // Dec 9, 16:51:19–16:51:21: refund, inventory receipt, escrow and re-list.
        val receipt = checkNotNull(PurchaseDelivery.parse(refund))
        deliveries.record(setOf(blue), receipt.amount, 19_000, receipt.canEnterSack)
        check("withdrawn sell offer's ten eggs are excluded from inventory loot",
            deliveries.takeInventory(blue, 10, 20_000), 10)
        check("the same refund has no second receipt to consume", deliveries.takeSack(blue, 10, 20_100, 5_000), 0)
        bazaar.onChat("[Bazaar] Putting goods in escrow...", 20_500)
        bazaar.onChat("[Bazaar] Sell Offer Setup! 10x Blue Goblin Egg for 22,014,862 coins.", 21_000)
        check("server sell confirmation protects the slot rewrite without an open menu", bazaar.protectsInventory(false, 21_100), true)
        check("Bazaar-removal cannot become Nucleus costs or a Sack deposit",
            ScanRules.removalVerdict(ScreenKind.BAZAAR, leavingSackGui = true), RemovalVerdict.IGNORE)
        check("sell confirmation is not an incoming receipt",
            PurchaseDelivery.parse("[Bazaar] Sell Offer Setup! 10x Blue Goblin Egg for 22,014,862 coins."), null)
        check("post-sale guard expires before ordinary inventory tracking resumes", bazaar.protectsInventory(false, 22_500), false)
        check("Sell Offer menu is recognized", CommerceScreens.isBazaarTitle("Confirm Sell Offer"), true)
        check("Instant Sell menu is recognized", CommerceScreens.isBazaarTitle("Confirm Instant Sell"), true)
        check("Bazaar menu protects even before server chat", bazaar.protectsInventory(CommerceScreens.isBazaarTitle("Confirm Sell Offer"), 23_000), true)
        bazaar.onClose(23_100)
        check("cancelling the offer preview protects late slot rewrites", bazaar.protectsInventory(false, 23_300), true)
        check("closing the preview does not block the next normal pickup", bazaar.protectsInventory(false, 24_600), false)
        bazaar.clear()
        check("world change clears Bazaar inventory context", bazaar.protectsInventory(false, 23_300), false)

        check("Blue Goblin Egg cannot become Sven loot even if an inventory change escapes Bazaar", sources.allows(blue, sven), false)
        check("Blue Goblin Egg remains normal Mining loot", sources.allows(blue, "Mining"), true)
        check("verified Corpse reward can contain Blue Goblin Egg", sources.allowsMiningReward(blue, "Corpse"), true)
        check("Wolf Tooth remains valid Sven loot", sources.allows("WOLF_TOOTH", sven), true)
        check("Wolf Tooth cannot leak into normal Mining", sources.allows("WOLF_TOOTH", "Mining"), false)
        check("Sven announcement items retain their source", sources.allows("SHARD_PACKMASTER", sven), true)
        check("a shared item retains both source memberships", sources.allows("BONE", sven) to sources.allows("BONE", spider), true to true)
        check("Golden Ghoul gold and its compact remain Revenant loot",
            listOf("GOLD_INGOT", "ENCHANTED_GOLD").all { sources.allows(it, SlayerType.REVENANT.questName) }, true)
        check("Inferno Opal drops and their compaction remain attributable",
            listOf("FLAWED_OPAL_GEM", "FINE_OPAL_GEM", "FLAWLESS_OPAL_GEM").all { sources.allows(it, SlayerType.INFERNO.questName) }, true)
        check("Bal's Blaze Rod is valid Mining and Inferno loot",
            sources.allows("BLAZE_ROD", "Mining") to sources.allows("BLAZE_ROD", SlayerType.INFERNO.questName), true to true)
        check("Littlefoot Fluff has both the mob and Corpse routes",
            sources.allows("LITTLEFOOT_FLUFF", "Mining") to sources.allows("LITTLEFOOT_FLUFF", "Corpse"), true to true)
        check("Inferno book remains Inferno loot", sources.allows("ENCHANTMENT_SMOLDERING_2", SlayerType.INFERNO.questName), true)
        check("Rift The One remains Rift loot", sources.allows("ENCHANTED_BOOK_BUNDLE_THE_ONE", SlayerType.RIFTSTALKER.questName), true)
        check("dedicated Corpse books require a Corpse reward", sources.allows("ENCHANTMENT_ICE_COLD_1", "Mining") to
            sources.allowsMiningReward("ENCHANTMENT_ICE_COLD_1", "Corpse"), false to true)
        for (type in SlayerType.entries.filter { it != SlayerType.RIFTSTALKER }) {
            val key = "${type.name}_FRAGMENT"
            check("$key belongs only to ${type.questName}", SlayerType.entries.filter { sources.allows(key, it.questName) }, listOf(type))
        }
    }

    println("Slayer net coin costs")
    run {
        val flow = SlayerCoinFlow()
        val settled = mutableListOf<SlayerCoinFlow.Settlement>()
        val slice = "Revenant Horror"
        val bank = SlayerCoinFlow.readBankCharge("Took 45.6k coins from your bank for auto-slayer...")!!
        check("bank text preserves the rounded amount", bank, SlayerCoinFlow.Charge("45600".toBigDecimal(), true))
        check("unabbreviated bank fees are exact", SlayerCoinFlow.readBankCharge("Took 45,602 coins from your bank for auto-slayer..."), SlayerCoinFlow.Charge("45602".toBigDecimal()))
        check("a wallet line includes decimal balances and gain annotations", SlayerCoinFlow.readPurse("Purse: 54,600.25 (+56)"), "54600.25".toBigDecimal())
        check("wallet coalescing preserves the net cost", SlayerCoinFlow.readPurse("Piggy: 100,000")!! - SlayerCoinFlow.readPurse("Piggy: 54,600")!!, "45400".toBigDecimal())

        flow.walletDebit("45400".toBigDecimal(), 3_000L)
        flow.start(3_100L)
        flow.start(3_140L)
        flow.observeSlice(slice)
        flow.settle(5_650L, settled::add)
        check("a wallet debit before a start is recorded once", settled.map { it.charge }, listOf(SlayerCoinFlow.Charge("45400".toBigDecimal())))
        check("settlement carries the original slice and start time", settled.single().slice to settled.single().startedAt, slice to 3_100L)

        flow.questEnded()
        flow.bankCharge(bank, 6_000L)
        flow.bankCharge(bank, 6_010L)
        flow.start(6_100L)
        flow.observeSlice(slice)
        flow.walletDebit("20".toBigDecimal(), 6_120L)
        flow.settle(8_700L, settled::add)
        check("bank confirmation takes precedence over a coincident debit", settled.last().charge, bank)
        check("combat income reduces bank fees without changing the bank amount", settled.last().charge.coins - "200".toBigDecimal(), "45400".toBigDecimal())

        flow.questEnded()
        flow.walletDebit("600".toBigDecimal(), 9_000L)
        flow.discardRecentWalletDebits(9_100L)
        flow.start(9_200L)
        flow.observeSlice(slice)
        flow.settle(11_800L, settled::add)
        check("disqualified wallet movement is not a summons fee", settled.size, 2)
        flow.walletDebit("100".toBigDecimal(), 12_000L)
        flow.settle(15_000L, settled::add)
        check("wallet movement without a successful start is never a fee", settled.size, 2)

        flow.questEnded()
        flow.start(16_000L)
        flow.observeSlice(slice)
        flow.walletDebit("1000".toBigDecimal(), 16_050L)
        flow.questEnded()
        flow.bankCharge(bank, 18_450L)
        flow.settle(18_500L, settled::add)
        flow.start(18_510L)
        flow.observeSlice("Inferno Demonlord")
        flow.settle(21_020L, settled::add)
        check("a bank notice after completion belongs to the next quest", settled.takeLast(2).map { it.slice to it.charge.coins }, listOf(slice to "1000".toBigDecimal(), "Inferno Demonlord" to bank.coins))
    }
    run {
        val flow = SlayerCoinFlow()
        val settled = mutableListOf<SlayerCoinFlow.Settlement>()
        flow.start(10_000L)
        flow.observeSlice("Revenant Horror")
        flow.walletDebit("45400".toBigDecimal(), 10_100L)
        flow.questEnded()
        flow.walletDebit("44900".toBigDecimal(), 12_450L)
        flow.settle(12_500L, settled::add)
        flow.start(12_510L)
        flow.observeSlice("Revenant Horror")
        flow.settle(15_020L, settled::add)
        check("back-to-back wallet debits before the next start keep both fees", settled.map { it.charge.coins }, listOf("45400".toBigDecimal(), "44900".toBigDecimal()))
    }
    run {
        val flow = SlayerCoinFlow()
        val settled = mutableListOf<SlayerCoinFlow.Settlement>()
        val bank = SlayerCoinFlow.Charge("45600".toBigDecimal(), estimated = true)
        check("attaching during an already active quest accepts its completion", flow.questEnded(), true)
        flow.bankCharge(bank, 10_010L)
        check("duplicate completion does not count another boss", flow.questEnded(), false)
        flow.start(10_030L)
        flow.observeSlice("Revenant Horror")
        check("a distinct boss can complete inside three seconds", flow.questEnded(), true)
        flow.settle(12_530L, settled::add)
        check("a repeated completion cannot detach the next bank fee", settled.map { it.charge }, listOf(bank))
    }

    run {
        val flow = SlayerCoinFlow()
        val settled = mutableListOf<SlayerCoinFlow.Settlement>()
        check("completion before a paused start counts", flow.questEnded(), true)
        flow.start(9_000L, trackCost = false)
        check("paused start still resets kill deduplication", flow.questEnded(), true)
        flow.start(10_000L)
        flow.walletDebit("50000".toBigDecimal(), 10_050L)
        flow.settle(12_500L, settled::add)
        check("unidentified start waits beyond the payment window", settled.size, 0)
        flow.observeSlice("Voidgloom Seraph")
        flow.settle(15_000L, settled::add)
        check("late slice can settle a timely debit", settled.single().charge.coins, "50000".toBigDecimal())
    }

    println("overlay controls")
    val hitbox = OverlayHitbox(20, 40, 100, 9, 0.5f, Alignment.RIGHT)
    val buttonLeft = alignedRowLeft(hitbox.alignment, hitbox.left, hitbox.width, 24)
    check("right-aligned button starts at its text", buttonLeft, 96)
    check("blank section beside short button misses", hitbox.containsX(47.9, buttonLeft, 24), false)
    check("first pixel of scaled button hits", hitbox.containsX(48.0, buttonLeft, 24), true)
    check("right edge of scaled button is excluded", hitbox.containsX(60.0, buttonLeft, 24), false)
    check("scaled hover resolves the second row", hitbox.rowAt(48.0, 25.5, 2), 1)
    check("scaled row padding cannot be clicked", hitbox.isOverText(24.5, 0), false)
    check("left-aligned row starts at the panel edge", alignedRowLeft(Alignment.LEFT, 20, 100, 24), 20)
    check("centered row has matching offset", alignedRowLeft(Alignment.CENTER, 20, 100, 24), 58)

    val resets = ResetConfirmation<String>()
    val miningReset = resets.request("Mining / Session", Method.OVERLAY_SESSION, 1_000L)
    check("session reset requires a second click", miningReset != null, true)
    check("a session button does not accept a chat token", resets.confirm(miningReset, 1_100L), null)
    check("switching slice needs a new confirmation", resets.request("Corpse / Session", Method.OVERLAY_SESSION, 1_200L) != miningReset, true)
    check("the same session target confirms on repeat", resets.request("Corpse / Session", Method.OVERLAY_SESSION, 1_300L), null)
    val corpseTotal = resets.request("Corpse / Total", Method.OVERLAY_TOTAL, 2_000L)
    check("repeating the Total button only shows its confirmation", resets.request("Corpse / Total", Method.OVERLAY_TOTAL, 2_100L), corpseTotal)
    val allTotal = resets.request("All / Total", Method.OVERLAY_TOTAL, 2_200L)
    check("old links cannot confirm a newer reset", resets.confirm(corpseTotal, 2_300L), null)
    check("chat confirmation returns its original scope", resets.confirm(allTotal, 2_400L), "All / Total")
    val expired = resets.request("Mining / Total", Method.OVERLAY_TOTAL, 0L)
    check("expired confirmation leaves the ledger alone", resets.confirm(expired, 15_001L), null)

    println("Glacite mining travel")
    val fromCamp = GlaciteTravel.Transfer(GlaciteTravel.Region.DWARVEN_MINES, 30_000L, 29_500L, 20_000L, "test", 60_000L)
    val fromShaft = GlaciteTravel.Transfer(GlaciteTravel.Region.MINESHAFT, 59_000L, 59_000L, 1_000L, "test", 60_000L)
    check("unknown destination waits", fromCamp.arrival("", "", 31_000L), GlaciteTravel.Arrival.WAITING)
    check("cached departure world waits", fromCamp.arrival("Dwarven Mines", "Dwarven Base Camp", 31_000L), GlaciteTravel.Arrival.WAITING)
    check("Camp to Mineshaft carries the window", fromCamp.arrival("Mineshaft", "", 32_000L), GlaciteTravel.Arrival.CONFIRMED)
    check("Mineshaft to Dwarven Mines waits for a blank zone", fromShaft.arrival("Dwarven Mines", "", 61_000L), GlaciteTravel.Arrival.WAITING)
    check("Mineshaft to Dwarven Mines waits for a placeholder zone", fromShaft.arrival("Dwarven Mines", "None", 61_000L), GlaciteTravel.Arrival.WAITING)
    check("Mineshaft to Camp resumes after the zone arrives", fromShaft.arrival("Dwarven Mines", "Dwarven Base Camp", 61_000L), GlaciteTravel.Arrival.CONFIRMED)
    check("Mineshaft to The Forge discards the timer transfer", fromShaft.arrival("Dwarven Mines", "The Forge", 61_000L), GlaciteTravel.Arrival.CANCELLED)
    check("Forge Basin is a separate area", GlaciteTravel.isForgeArea("Forge Basin"), false)
    check("The Forge is matched with normalized spacing and case", GlaciteTravel.isForgeArea(" the forge "), true)
    check("warp to Hub cancels even during grace", fromCamp.arrival("Hub", "", 32_000L), GlaciteTravel.Arrival.CANCELLED)
    check("slow loading can be confirmed within the grace window", fromCamp.arrival("Mineshaft", "", 50_000L), GlaciteTravel.Arrival.CONFIRMED)
    check("a gap longer than the entire grace cancels the transfer", fromCamp.arrival("Mineshaft", "", 90_001L), GlaciteTravel.Arrival.CANCELLED)
    check("confirmed load accounts for missed whole seconds", fromCamp.secondsToCredit(32_000L), 2L)
    check("time during a transfer ends at the original grace deadline", fromShaft.secondsToCredit(64_000L), 2L)
    check("large jumps within Base Camp are on the route", GlaciteTravel.includes("Dwarven Mines", "Dwarven Base Camp"), true)
    check("large jumps within Glacite Tunnels are on the route", GlaciteTravel.includes("Dwarven Mines", "Glacite Tunnels"), true)
    check("Crystal Hollows is outside the Camp route", GlaciteTravel.includes("Crystal Hollows", "Crystal Nucleus"), false)

    println("scrollable rows")
    val viewport = RowViewport()
    viewport.resize(25, 10)
    check("long lists show ten rows", viewport.visibleCount, 10)
    check("long lists can scroll", viewport.canScroll, true)
    check("fractional input leaves the current row visible", viewport.scroll(-0.5), false)
    check("fractional input accumulates into a row", viewport.scroll(-0.5), true)
    check("wheel down advances the window", viewport.offset, 1)
    viewport.scroll(-100.0)
    check("scrolling stops at the last full window", viewport.offset, 15)
    check("scrolling beyond the end leaves the window in place", viewport.scroll(-1.0), false)
    viewport.scroll(2.0)
    check("wheel up moves toward the first row", viewport.offset, 13)
    viewport.resize(12, 10)
    check("shrinking data clamps the window", viewport.offset, 2)
    viewport.reset()
    check("switching views resets the scroll position", viewport.offset, 0)
    viewport.resize(3, 10)
    check("short lists display every row", viewport.visibleCount, 3)
    check("short lists do not need scrolling", viewport.canScroll, false)

    run {
        val queue = PickupSettlementEngine<String, Int, String>()
        queue.queueInventory("A", 5, 100, "stash", stashScreen = true)
        queue.queueInventory("A", 4, 110, "sack", sackCandidate = true)
        queue.queueInventory("A", 7, 120, "storage", page = 1)
        queue.queueInventory("A", 10, 130, "market")
        queue.queueInventory("A", 8, 140, "ordinary")
        check("only eligible inventory backs a receipt", queue.pendingQuantity("A", 0, 200), 18L)
        check("prefer visible stash", queue.matchStash("A", 5, 200), 5)
        check("command reserves latest gain", queue.matchStash("A", 5, 200), 5)
        check("stash cannot back a purchase", queue.pendingQuantity("A", 0, 200), 13L)
        check("withdraw only sack", queue.matchWithdrawal("A", 6, 200), 4)
        check("purchase consumes oldest", queue.matchDeliveries("A", 10) { _, n -> n }, 10)
        val ready = mutableListOf<Pair<String?, Int>>()
        queue.settleInventory(500) { g, _ -> ready.add(g.target to g.amount) }
        check("before deadline", ready.size, 0)
        queue.settleInventory(3000) { g, _ -> ready.add(g.target to g.amount) }
        check("storage and excess survive", ready, listOf("storage" to 7, "ordinary" to 3))
        var residual = 0
        queue.drainWorld { residual += it.amount }
        check("drained", residual, 0)
    }

    println("removal verdicts")
    check("no screen -> cost and credit", ScanRules.removalVerdict(ScreenKind.NONE), RemovalVerdict.COST_AND_CREDIT)
    check("sack screen -> deposit", ScanRules.removalVerdict(ScreenKind.SACK), RemovalVerdict.DEPOSIT)
    check("chest -> ignore", ScanRules.removalVerdict(ScreenKind.CONTAINER), RemovalVerdict.IGNORE)
    check("drill anvil -> ignore", ScanRules.removalVerdict(ScreenKind.CUSTOM_MENU), RemovalVerdict.IGNORE)
    check("crafting -> ignore", ScanRules.removalVerdict(ScreenKind.CONVERSION), RemovalVerdict.IGNORE)
    check("inventory clear 200ms after a sack closed -> deposit",
        ScanRules.removalVerdict(ScreenKind.NONE, msSinceSackClosed = 200), RemovalVerdict.DEPOSIT)
    check("sack close grace ends at 2 seconds",
        ScanRules.removalVerdict(ScreenKind.NONE, msSinceSackClosed = 2_000), RemovalVerdict.COST_AND_CREDIT)
    check("using a hand-held sack without a screen -> deposit",
        ScanRules.removalVerdict(ScreenKind.NONE, handSackUsedRecently = true), RemovalVerdict.DEPOSIT)
    check("sack grace does not treat subsequent forge consumption as a deposit",
        ScanRules.removalVerdict(ScreenKind.CONVERSION, msSinceSackClosed = 200, handSackUsedRecently = true), RemovalVerdict.IGNORE)

    println("activity signals")
    run {
        val signals = ActivitySignals()
        check("a first accepted contact arms the clock", signals.acceptsMiningContact(1L, 1_000L) && signals.canStart(1_000L), false)
        check("overlapping hooks on the same block are coalesced", signals.acceptsMiningContact(1L, 1_010L), false)
        check("sustained mining supplies a second signal", signals.acceptsMiningContact(1L, 1_250L) && signals.canStart(1_250L), true)
        check("reopening after inactivity needs a first signal again", signals.canStart(70_000L), false)
        check("a first signal more than three seconds ago expires", signals.canStart(73_001L), false)
        check("another block can qualify without waiting 250ms", signals.acceptsMiningContact(2L, 73_050L) && signals.canStart(73_050L), true)
        signals.clear()
        check("reset forgets the previous block", signals.acceptsMiningContact(2L, 73_100L), true)
    }

    println("mining consumable confirmation")
    run {
        val uses = ConfirmedConsumableUses()
        val potato = "CHILLED_PRISTINE_POTATO"
        val filet = "FILET_O_FORTUNE"
        val flask = "FIESTA_FLASK"
        check("an untouched flask slot cannot produce a cost", uses.serverUpdate(2, null, 0, 50L), null)
        val click = ConsumableClick()
        fun rightClick(now: Long) {
            click.begin()
            if (click.claim(true)) uses.attempt(8, potato, 3, now)
            if (click.claim(true)) uses.attempt(8, potato, 3, now + 1)
            check("offhand remains independent $now", click.claim(false), true)
            check("offhand duplicate blocked $now", click.claim(false), false)
            click.end()
        }
        rightClick(0)
        check("USE_BLOCK and USE_ITEM only charge one", uses.serverUpdate(8, potato, 2, 10), potato to 1)
        check("no ghost attempt", uses.hasPendingUse(8), false)
        check("later unrelated decrease", uses.serverUpdate(8, potato, 1, 20), null)
        rightClick(30)
        rightClick(32)
        check("separate fast clicks", uses.serverUpdate(8, potato, 1, 40), potato to 2)
        check("standalone use still supported", click.claim(true), true)
        uses.attempt(0, potato, 1, 100L)
        uses.attempt(1, filet, 5, 110L)
        check("a correction restoring the potato confirms nothing", uses.serverUpdate(0, potato, 1, 300L), null)
        check("a removal in another slot is ignored", uses.serverUpdate(2, null, 0, 310L), null)
        check("one true potato use is charged", uses.serverUpdate(0, null, 0, 350L), potato to 1)
        check("repeat confirmation cannot charge twice", uses.serverUpdate(0, null, 0, 360L), null)
        check("one filet from a stack of five is charged once", uses.serverUpdate(1, filet, 4, 370L), filet to 1)
        uses.attempt(1, filet, 4, 380L)
        uses.attempt(1, filet, 3, 390L)
        check("two quick uses can be confirmed separately", uses.serverUpdate(1, filet, 3, 400L), filet to 1)
        check("a repeat packet keeps the remaining confirmation pending", uses.serverUpdate(1, filet, 3, 410L), null)
        check("the second quick use is also charged", uses.serverUpdate(1, filet, 2, 420L), filet to 1)
        uses.attempt(2, flask, 5, 430L)
        check("losing a whole stack after one attempt is ignored", uses.serverUpdate(2, null, 0, 440L), null)
        uses.attempt(2, flask, 1, 450L)
        check("a replacement item does not confirm a use", uses.serverUpdate(2, filet, 1, 460L), null)
        uses.attempt(2, flask, 1, 470L)
        check("a delayed slot confirmation still charges once", uses.serverUpdate(2, null, 0, 6_470L), flask to 1)
        uses.attempt(2, flask, 1, 6_500L)
        check("an expired attempt does not charge", uses.serverUpdate(2, null, 0, 14_500L), null)
        uses.attempt(0, potato, 1, 15_000L)
        uses.attempt(2, flask, 3, 15_000L)
        uses.attempt(2, flask, 2, 15_200L)
        uses.cancel(0)
        check("a manually moved item is never charged", uses.serverUpdate(0, null, 0, 16_000L), null)
        check("a merged update confirms two uses on another slot", uses.serverUpdate(2, flask, 1, 21_000L), flask to 2)
        uses.attempt(2, flask, 1, 21_100L)
        uses.clear()
        check("world reset discards unconfirmed attempts", uses.serverUpdate(2, null, 0, 21_200L), null)
    }

    for ((loss, expected) in listOf(10 to 10, 25 to 10, -3 to 0, 0 to 0, 5 to 5)) {
        val tracker = ContainerTransferTracker(PickupJournal())
        tracker.scan("Chest", true, mapOf("A" to 30), 0)
        val page = checkNotNull(tracker.candidate("A", 100))
        tracker.scan("Chest", false, mapOf("A" to 30 - loss), 200)
        check("actual page loss $loss", tracker.take("A", 10, 100, page), expected)
        check("unused loss $loss", tracker.take("A", 30, 300, page), (loss - expected).coerceAtLeast(0))
    }

    println("Forge, Bazaar and Stash attribution")
    run {
        val refund = "[Bazaar] Cancelled! Refunded 160x Enchanted Tungsten from cancelling Sell Offer"
        val tungstenReceipt = PurchaseDelivery("Enchanted Tungsten", 160, true)
        check("sell offer refund to inventory", PurchaseDelivery.parse("$refund!"), tungstenReceipt)
        check("sell offer refund to sacks and display repeat", PurchaseDelivery.parse("$refund into your sacks! (x5)"), tungstenReceipt.copy(sackOnly = true))
        check("buy order coin refund creates no item receipt",
            PurchaseDelivery.parse("[Bazaar] Cancelled! Refunded 62,021,700 coins from cancelling Buy Order! (x2)"), null)
        check("NPC item without price and with a display repeat",
            PurchaseDelivery.parse("You bought Golden Fragment! (x2)"), PurchaseDelivery("Golden Fragment", 1, false))
        check("NPC buyback with suffix quantity and capitalized Coins",
            PurchaseDelivery.parse("You bought back Kelvin Inverter x8 for 200,000 Coins!"), PurchaseDelivery("Kelvin Inverter", 8, false))
        check("NPC purchase with prefix quantity",
            PurchaseDelivery.parse("You bought 2x Golden Fragment for 12,000 coins!"), PurchaseDelivery("Golden Fragment", 2, false))
        check("arrow product menu is Bazaar", CommerceScreens.isBazaarTitle("Mining ➜ Glacite Amalgamation"), true)
        check("order confirmation is Bazaar", CommerceScreens.isBazaarTitle("Confirm Buy Order"), true)
        check("Forge main menu is outside Bazaar", CommerceScreens.isBazaarTitle("The Forge"), false)
        check("Forge confirmation is outside Bazaar", CommerceScreens.isBazaarTitle("Confirm Process"), false)
        check("Forge recipe selection is part of Forge", ForgeClaimTracker.isForgeScreenTitle("Select Process"), true)
        check("Stash window is recognized", CommerceScreens.isStashTitle("Item Stash"), true)
        check("Stash pickup header is recognized", CommerceScreens.isStashPickup("From stash:"), true)
        check("Stash pickup confirmation is recognized", CommerceScreens.isStashPickup("You picked up 3 items from your stash!"), true)

        val forge = ForgeClaimTracker()
        val product = "GLACITE_AMALGAMATION"
        val tungsten = "ENCHANTED_TUNGSTEN"
        check("Forge ignores an incomplete slot", forge.onSlotClick(5, 10, "The Forge", true, product, 4,
            listOf("Time Remaining: 2h 10m"), 10_000), null)
        check("Forge ignores player slots", forge.onSlotClick(5, 10, "The Forge", false, product, 4,
            emptyList(), 10_100), null)
        val claim = forge.onSlotClick(5, 10, "The Forge", true, product, 4, emptyList(), 10_100)
        check("Forge confirms key and stack count", claim, product to 4)
        check("Forge repeated click is deduplicated", forge.onSlotClick(5, 10, "The Forge", true, product, 4,
            emptyList(), 10_150), null)
        check("same slot in new Forge menu can be claimed", forge.onSlotClick(6, 10, "The Forge", true, product, 4,
            emptyList(), 10_200), product to 4)
        forge.onClosed(10_500)
        check("Forge close grace covers delayed slot sync", forge.justClosed(15_500), true)
        check("Forge close grace expires", forge.justClosed(15_501), false)
        forge.noteProcessConfirmed(11_000)
        check("Forge confirmation accounts for a Sack decrease reported within 35s", forge.wasRecentConsumption(46_000, 5_000), true)
        check("Forge confirmation does not account for a later withdrawal", forge.wasRecentConsumption(46_001, 5_000), false)
        check("a later Forge click cannot explain an earlier Sack notification", forge.wasRecentConsumption(10_999, 5_000), false)
        forge.noteProcessConfirmed(47_000)
        check("a second click does not replace a confirmation needed by a deferred Sack report",
            forge.wasRecentConsumption(46_000, 5_000), true)

        val receipts = NonLootDeliveries()
        val buy = PurchaseDelivery.parse("[Bazaar] Bought 160x Enchanted Tungsten for 1,200 coins! (x2)")!!
        receipts.record(setOf(tungsten), buy.amount, 9_000, buy.canEnterSack)
        val (key, quantity) = checkNotNull(claim)
        receipts.record(setOf(key), quantity, 10_100, true)
        check("Forge inventory receipt stays eligible 5s after click", receipts.hasInventoryReceipt(key, 15_100), true)
        check("Forge inventory receipt eligibility expires after 5s", receipts.hasInventoryReceipt(key, 15_101), false)
        val scope = TrackingScope(Environment.MAIN, 1L)
        val buckets = PickupHistory<ActivityKind>()
        buckets.record(scope, ActivityKind.MINING, 1_000)
        buckets.record(scope, null, 8_500)
        val sackAt = 13_000L
        val sackWindow = 5_000L
        val target = buckets.targetAt(scope, sackAt - sackWindow) { null }
        check("a Sack report received in Forge is still routed to the preceding mining bucket", target, ActivityKind.MINING)
        check("a Sack report entirely within Forge has no mining bucket", buckets.targetAt(scope, sackAt) { ActivityKind.MINING }, null)
        val minedTungsten = 660 - receipts.takeSack(tungsten, 660, sackAt, sackWindow)
        val minedProduct = 4 - receipts.takeSack(key, 4, sackAt, sackWindow)
        check("mixed sack batch books only the 500 mined tungsten", target to minedTungsten, ActivityKind.MINING to 500)
        check("mixed sack batch excludes all 4 Forge products", minedProduct, 0)
        check("Forge quantity cannot be used for inventory after going directly to sacks", receipts.takeInventory(key, 4, 13_001), 0)

        receipts.record(setOf(key), 4, 50_000, true)
        check("Forge product delivered to inventory after Esc is recognized", receipts.takeInventory(key, 4, 54_900), 4)
        val stored = receipts.removeInventory(key, 4)
        receipts.recordSackTransfer(key, stored, 55_000)
        check("Forge product moved from inventory to sack keeps its exclusion", receipts.takeSack(key, 4, 62_000, 5_000), 4)
        check("the same Forge transfer does not exclude a later legitimate gain", receipts.takeSack(key, 4, 63_000, 5_000), 0)
    }

    println("purchase delivery reconciliation")
    run {
        val umber = "ENCHANTED_UMBER"
        val tungsten = "ENCHANTED_TUNGSTEN"
        val receipts = NonLootDeliveries()

        fun delivery(message: String, item: String, at: Long) {
            val parsed = checkNotNull(PurchaseDelivery.parse(message))
            receipts.record(setOf(item), parsed.amount, at, parsed.canEnterSack, sackOnly = parsed.sackOnly)
        }

        val buy = "[Bazaar] Bought 128x Enchanted Red Sand for 207,104 coins!"
        check("actual instant-buy receipt", PurchaseDelivery.parse(buy), PurchaseDelivery("Enchanted Red Sand", 128, true))
        check("instant-buy receipt with a sack suffix",
            PurchaseDelivery.parse("$buy to your sacks!"), PurchaseDelivery("Enchanted Red Sand", 128, true, sackOnly = true))
        check("Sharpness VII instant-buy receipt uses the enchantment name",
            PurchaseDelivery.parse("[Bazaar] Bought 1x Sharpness VII for 119,633,548 coins!"),
            PurchaseDelivery("Sharpness VII", 1, true))
        check("Big Brain III claim receipt uses the enchantment name",
            PurchaseDelivery.parse("[Bazaar] Claimed 1x Big Brain III worth 12,697,501 coins bought for 12,697,501 each!"),
            PurchaseDelivery("Big Brain III", 1, true))
        val setup = "[Bazaar] Buy Order Setup! 1,024x Enchanted Tungsten for 13,410,918 coins."
        check("placing an order is not a delivery", PurchaseDelivery.parse(setup), null)
        val filled = "[Bazaar] Your Buy Order for 1,024x Enchanted Tungsten was filled!"
        check("filling an order is not a delivery", PurchaseDelivery.parse(filled), null)
        val refund = "[Bazaar] Cancelled! Refunded 62,021,700 coins from cancelling Buy Order!"
        check("an order refund does not deliver items", PurchaseDelivery.parse(refund), null)
        val ah = "You claimed Wolf Talisman from someone's auction!"
        check("auction claim still fences one item", PurchaseDelivery.parse(ah), PurchaseDelivery("Wolf Talisman", 1, false))

        val sackClaim = "[Bazaar] Claimed 1,024x Enchanted Tungsten worth 13,411,328 coins bought for 13,097 each"
        check("sack claim parses the purchased item and quantity",
            PurchaseDelivery.parse("$sackClaim into your sacks!"), PurchaseDelivery("Enchanted Tungsten", 1_024, true, sackOnly = true))
        delivery("$sackClaim to your sacks!", tungsten, 0L)
        check("direct sack claim cannot block inventory", receipts.hasInventoryReceipt(tungsten, 100), false)
        check("independent inventory gain leaves directed claim intact", receipts.takeInventory(tungsten, 3, 100), 0)
        check("a direct sack claim excludes only its purchased quantity",
            receipts.takeSack(tungsten, 1_027, 1_000L, 5_000L), 1_024)

        delivery("[Bazaar] Claimed 834x Enchanted Tungsten worth 10,922,564 coins bought for 13,097 each!", tungsten, 2_000L)
        delivery("[Bazaar] Claimed 99x Enchanted Umber worth 1,494,959 coins bought for 15,101 each!", umber, 7_000L)
        check("archive replay: +834 tungsten reported 7s after delivery with a 5s window",
            receipts.takeSack(tungsten, 834, 9_000L, 5_000L), 834)
        check("archive replay: +99 umber reported 8s after delivery with a 5s window",
            receipts.takeSack(umber, 99, 15_000L, 5_000L), 99)
        check("the next independent tungsten drop is not consumed",
            receipts.takeSack(tungsten, 3, 16_000L, 5_000L), 0)
        val umberClaim = "[Bazaar] Claimed 64x Enchanted Umber worth 966,451 coins bought for 15,101 each!"
        delivery(umberClaim, umber, 20_000L)
        delivery(umberClaim, umber, 21_000L)
        check("identical separate receipts each deliver their own units",
            receipts.takeSack(umber, 128, 27_000L, 5_000L), 128)

        receipts.record(setOf(umber), 100, 30_200L, canEnterSack = true)
        check("inventory slot packet can arrive before the receipt",
            receipts.takeInventory(umber, 40, 30_000L), 40)
        check("inventory and sack share the purchase quota and leave 3 real drops",
            63 - receipts.takeSack(umber, 63, 40_000L, 5_000L), 3)
        check("sack cannot spend the receipt a second time",
            receipts.takeSack(umber, 100, 41_000L, 5_000L), 0)
        receipts.record(setOf(tungsten), 30, 50_000L, canEnterSack = true)
        check("a later receipt does not take already-observed loot",
            receipts.takeSack(tungsten, 30, 47_000L, 5_000L), 0)
        receipts.prune(90_000L)
        check("an unobserved receipt eventually expires",
            receipts.takeSack(tungsten, 30, 90_000L, 35_000L), 0)
        receipts.record(setOf("WOLF_TALISMAN"), 1, 91_000L, canEnterSack = false)
        check("an auction receipt cannot take sack loot",
            receipts.takeSack("WOLF_TALISMAN", 1, 91_100L, 5_000L), 0)
        check("auction receipt is still available for inventory",
            receipts.takeInventory("WOLF_TALISMAN", 2, 91_200L), 1)

        val sand = "RED_SAND"
        val compacted = "ENCHANTED_RED_SAND"
        receipts.record(setOf(sand), 240, 100_000L, canEnterSack = true)
        check("raw red sand is recognized as bought", receipts.takeSack(sand, 240, 102_000L, 5_000L), 240)
        check("a bought raw stack cannot create profit by compaction",
            receipts.excludedCompaction(sand, compacted, 160, 1, 160), NonLootDeliveries.ExcludedCompaction(1, 160))
        check("mixed compaction excludes only the product with bought inputs",
            receipts.excludedCompaction(sand, compacted, 320, 2, 160), NonLootDeliveries.ExcludedCompaction(1, 160))
        check("ordinary raw loot still compacts after bought inputs are exhausted",
            receipts.excludedCompaction(sand, compacted, 160, 1, 160), NonLootDeliveries.ExcludedCompaction(0, 0))
        receipts.clear()
        check("disconnect clears the remaining receipt and sack stock",
            receipts.excludedCompaction(compacted, "ENCHANTED_RED_SAND_CUBE", 2, 1, 2),
            NonLootDeliveries.ExcludedCompaction(0, 0))

        delivery("[Bazaar] Claimed 960x Enchanted Umber worth 14,496,768 coins bought for 15,101 each!", umber, 200_000L)
        delivery(umberClaim, umber, 210_000L)
        delivery("[Bazaar] Claimed 896x Enchanted Tungsten worth 11,750,771 coins bought for 13,115 each!", tungsten, 211_000L)
        delivery("[Bazaar] Claimed 128x Enchanted Tungsten worth 1,678,682 coins bought for 13,115 each!", tungsten, 218_000L)
        val tradedUmber = receipts.takeSack(umber, 960, 211_000L, 5_000L) +
            receipts.takeSack(umber, 64, 221_000L, 5_000L)
        val tradedTungsten = receipts.takeSack(tungsten, 896, 221_000L, 5_000L) +
            receipts.takeSack(tungsten, 128, 228_000L, 5_000L)
        check("four archived partial deliveries exclude all 2,048 bought items",
            (1_024 - tradedUmber) + (1_024 - tradedTungsten), 0)
    }

    println("shared inventory and Sack reconciliation")
    run {
        val ore = "MITHRIL_ORE"
        val product = "ENCHANTED_MITHRIL"
        val coinSale = ItemQuantity.sale("[Bazaar] Sold 500x Enchanted Mithril for 500,000 coins!")
        check("sale amount matches the confirmation", coinSale, ItemQuantity("Enchanted Mithril", 500))
        check("offer setup also removes stock", ItemQuantity.sale("[Bazaar] Sell Offer Setup! 50x Mithril for 4,000 coins."),
            ItemQuantity("Mithril", 50))
        check("craft receipt carries output quantity", ItemQuantity.craft("You Supercrafted Enchanted Mithril x600! (x2)"),
            ItemQuantity("Enchanted Mithril", 600))
        val pickup = PickupReconciliation()
        pickup.noteSale(product, 500, 10_000L)
        pickup.noteMarketRemoval(product, 200, 10_100L)
        check("split sale explains only the Sack share", pickup.matchSale(product, 450, 12_000L, 5_000L), 300)
        check("a second withdrawal cannot reuse the sale", pickup.matchSale(product, 150, 12_001L, 5_000L), 0)
        check("sales do not swallow the next sack gain", pickup.matchGain(product, 500, 12_100L, 5_000L, 12_700L), 500)

        pickup.noteCraft(setOf(product), 600, ore to 160, 20_000L)
        check("crafting excludes only the crafted units", pickup.matchGain(product, 1000, 20_300L, 5_000L, 20_900L), 400)
        check("craft receipt is shared between Sack and inventory", pickup.deliveries.takeInventory(product, 600, 20_400L), 0)

        pickup.noteMiningReward(ore, 12, 30_000L)
        pickup.onWorldChanged(31_000L)
        check("reward in old world cannot affect new inventory", pickup.matchInventoryReward(ore, 12, 31_050L), 0)
        check("Sack window without original reward preserves new loot", pickup.matchGain(ore, 12, 39_000L, 5_000L, 39_600L), 12)
        check("late Sack batch spanning reward time can still match the old delivery",
            pickup.matchGain(ore, 17, 39_500L, 10_000L, 40_100L), 5)
        pickup.noteMiningReward(ore, 12, 50_100L)
        check("queued inventory gain matches a later reward notice", pickup.matchInventoryReward(ore, 17, 50_000L), 12)
        check("the same reward cannot reduce a Sack gain", pickup.matchGain(ore, 12, 50_300L, 5_000L, 50_900L), 12)

        pickup.buffer.addRemoval(ore, 130, 60_000L)
        check("one compaction can hide 30 newly mined raw units",
            pickup.buffer.reconcileInventoryCompaction(ore, 1, 160, 130, 60_000L),
            CaptureBuffer.SackCompaction(0, 30, 130, 0))
        check("compaction uses this removal once", pickup.buffer.takeCredit(ore, 130, 60_001L), 130)
    }

    println("settlement order across inventory and Sack")
    run {
        val tungsten = "ENCHANTED_TUNGSTEN"
        for (forgedBeforeSettlement in listOf(true, false)) {
            val engine = PickupSettlementEngine<String, Int, String>()
            val matching = PickupReconciliation()
            val credited = mutableListOf<Int>()
            val applyInventory: (PickupSettlementEngine.InventoryGain<String>, Long) -> Unit = { gain, _ ->
                matching.deliveries.takeInventory(gain.key, gain.amount, gain.at)
            }
            val applySack: (Int, Long) -> Unit = { amount, now ->
                credited.add(matching.matchGain(tungsten, amount, 1_000, 5_000, now))
            }
            matching.deliveries.record(setOf(tungsten), 600, 100, canEnterSack = true)
            engine.queueInventory(tungsten, 600, 200, null)
            if (forgedBeforeSettlement) {
                engine.matchDeliveries(tungsten, 600) { gain, used ->
                    matching.deliveries.takeInventory(gain.key, used, gain.at)
                }
            } else {
                engine.settleInventory(800, applyInventory)
            }
            matching.deliveries.removeInventory(tungsten, 600)
            engine.queueSack(620, 1_000)
            engine.tick(1_599, applyInventory, applySack) { false }
            check("Sack preserves its delay with Forge-before-settlement=$forgedBeforeSettlement", credited, emptyList<Int>())
            engine.tick(1_600, applyInventory, applySack) { false }
            check("Forge-before-settlement=$forgedBeforeSettlement preserves 620 independent drops", credited, listOf(620))
        }

        val engine = PickupSettlementEngine<String, Int, String>()
        val matching = PickupReconciliation()
        val order = mutableListOf<String>()
        matching.deliveries.record(setOf(tungsten), 600, 100, canEnterSack = true)
        engine.queueSack(620, 200)
        engine.queueInventory(tungsten, 600, 300, null)
        engine.tick(900, { gain, _ ->
            order += "inventory:${matching.deliveries.takeInventory(gain.key, gain.amount, gain.at)}"
        }, { total, now ->
            order += "sack:${matching.matchGain(tungsten, total, 200, 5_000, now)}"
        }) {
            order += "scan"
            engine.queueInventory(tungsten, 10, 100, "Mining")
            true
        }
        check("ready Bazaar delivery wins before Sack and a matured hold follows the scan",
            order, listOf("inventory:600", "sack:620", "scan", "inventory:0"))
        engine.queueInventory(tungsten, 1, 1_100, null)
        engine.queueInventory(tungsten, 7, 100, "Mining")
        val ready = mutableListOf<Int>()
        engine.settleInventory(1_100) { gain, _ -> ready += gain.amount }
        check("a newer inventory observation does not hide a matured hold", ready, listOf(7))
        engine.rememberCredit(tungsten, 30, 2_000, "accepted credit")
        check("withdrawal reverses the exact credit once", engine.reverseRecent(tungsten, 20, 2_100, { true }) { id, qty ->
            check("reversal identifies the accepted credit", id, "accepted credit")
            qty
        }, 20L)
        check("reversal is capped by what remains", engine.reverseRecent(tungsten, 20, 2_200, { true }) { _, qty -> qty }, 10L)
        check("settled credit cannot be reversed again", engine.reverseRecent(tungsten, 1, 2_300, { true }) { _, qty -> qty }, 0L)
    }

    println("Stash recovery")
    run {
        val transfers = StashTransfers { 1L }
        val old = StashRecovery<String>()
        old.onRetrievedName("Mithril", 1_000)
        val five = checkNotNull(StashRecovery.pickup("You picked up 5 items from your item stash!"))
        check("old stock has no overflow credit", old.onPickup(five, 1_100) { name, amount ->
            transfers.pickup(name, amount, 1_100)
        }, null)
        check("stash summary after snapshot explains only five", transfers.remainder("Mithril", 8, 500, true), 3)
        check("spent stash transfer cannot cancel fresh pickup", transfers.remainder("Mithril", 2, 1_300), 2)
        transfers.pickup("Mithril", 5, 2_000)
        check("partial retrieval matches once", transfers.remainder("Mithril", 2, 2_000), 0)
        check("split pickup retains fresh units", transfers.remainder("Mithril", 6, 2_200), 3)
        transfers.unresolved(3_000)
        check("unknown quantities remain unresolved", transfers.remainder("Mithril", 2, 3_100), null)
        transfers.toSacks(10_000)
        check("delayed Last 5s includes transfer", transfers.overlapsSack(17_000, 5_000), true)
        check("known window excludes old operation", transfers.overlapsSack(30_001, 5_000), false)
        check("missing window includes 35 seconds", transfers.overlapsSack(45_000, 0), true)
        check("missing window expires", transfers.overlapsSack(45_001, 0), false)
        check("late summary included", transfers.overlapsSack(9_400, 0), true)
        transfers.clear()
        check("world change clears transfer", transfers.overlapsSack(10_100, 0), false)
        val timed = CaptureBuffer()
        timed.addRemoval("Mithril", 2, 10)
        timed.addRemoval("Mithril", 8, 50)
        check("later removal cannot consume pending gain", timed.takeCredit("Mithril", 3, 20), 1)
        check("later removal retained", timed.takeCredit("Mithril", 8, 60), 0)
        val stash = StashRecovery<String>()
        val stored = StashRecovery.overflowStorage("One or more items didn't fit in your inventory and were added to your material stash! Click here to pick them up!")
        val material = StashRecovery.Storage.MATERIAL
        val all = checkNotNull(StashRecovery.pickup("You picked up all items from your material stash!"))
        val measured = checkNotNull(StashRecovery.pickup("You picked up 1,088 items from your material stash!"))
        check("actual overflow text identifies storage but has no quantity", stored, material)
        check("collapse marker on an item line is not an item quantity",
            StashRecovery.retrievedName("From stash: Enchanted Raw Cod (x17)"), "Enchanted Raw Cod")
        stash.onOverflow(material, "Mining", 1_000)
        stash.onRetrievedName("Enchanted Raw Cod", 1_500)
        check("pre-existing stash is not treated as this run's loot", stash.onPickup(measured, 1_501), null)
        stash.onPickup(all, 2_000)
        stash.onOverflow(material, "Mining", 2_100)
        stash.onRetrievedName("Enchanted Raw Cod", 2_200)
        stash.onRetrievedName("Enchanted Raw Cod", 2_300)
        check("a single identified item from fresh overflow retains exact server quantity",
            stash.onPickup(measured, 2_301), StashRecovery.Recovered("Enchanted Raw Cod", 1_088, "Mining", 2_100L))
        stash.onPickup(all, 3_000)
        stash.onOverflow(material, "Mining", 3_100)
        stash.onRetrievedName("One item", 3_200)
        stash.onRetrievedName("Another item", 3_201)
        check("a mixed pickup cannot assign a combined quantity to one key", stash.onPickup(measured, 3_202), null)
        stash.onPickup(all, 4_000)
        stash.onOverflow(material, "Mining", 4_100)
        stash.validateTarget("Slayer")
        stash.onRetrievedName("Enchanted Tungsten", 4_200)
        check("changing activities invalidates inferred origin", stash.onPickup(measured, 4_201), null)
        stash.onPickup(all, 5_000)
        stash.onOverflow(material, "Mining", 5_100)
        stash.invalidate()
        stash.onRetrievedName("Enchanted Tungsten", 5_200)
        check("commerce or a world change cancels stash attribution", stash.onPickup(measured, 5_201), null)
    }

    println("pickup explanations")
    run {
        val key = "ENCHANTED_TUNGSTEN"
        val reconciliation = PickupReconciliation()
        val journal = reconciliation.journal
        val net = journal.newBatch("Added items: +20 Enchanted Tungsten")
        journal.add(PickupJournal.Kind.ADDED, key, 20, net)
        check("raw 20 stays 20", reconciliation.matchGain(key, 20, 10_000L, 5_000L, 10_600L, net), 20)
        reconciliation.deliveries.record(setOf(key), 600, 11_000L, canEnterSack = true, origin = "bazaar delivery")
        val mixed = journal.newBatch("Added items: +620 Enchanted Tungsten")
        journal.add(PickupJournal.Kind.ADDED, key, 620, mixed)
        check("raw 620 with a receipt also settles to 20", reconciliation.matchGain(key, 620, 12_000L, 5_000L, 12_600L, mixed), 20)
        val recorded = journal.recent(java.util.Set.of(key))
        val deduction = recorded.single { it.kind == PickupJournal.Kind.SACK_DELIVERY }
        check("deduction identifies the batch and receipt", listOf(deduction.batch, deduction.evidence, deduction.amount),
            listOf(mixed, 1L, 600L))
        check("deduction records the receipt remainder", deduction.remaining, 0)
        check("same result retains distinct raw inputs", recorded.filter { it.kind == PickupJournal.Kind.ADDED }.map { it.amount },
            listOf(20L, 620L))
        check("matching an item returns its raw batch context", recorded.count { it.kind == PickupJournal.Kind.SACK_INPUT }, 2)

        val multiple = PickupReconciliation()
        val batch = multiple.journal.newBatch("Added items: +620")
        multiple.noteManualDeposit(key, 200, 20_000L)
        multiple.deliveries.record(setOf(key), 400, 20_010L, canEnterSack = true)
        check("transfer and purchase each explain their own quantity", multiple.matchGain(key, 620, 21_000, 5_000, 21_600, batch), 20)
        val matched = multiple.journal.recent(setOf(key)).filter { it.evidence != 0L }
        check("one evidence namespace covers distinct receipt types", matched.map { it.evidence }.sorted(), listOf(1L, 2L))
        check("matched quantities balance the original evidence", matched.sumOf { it.amount }, 600L)
        check("no matched quantity remains", matched.map { it.remaining }, listOf(0, 0))

        val removed = multiple.journal.newBatch("Removed items: -20")
        multiple.noteSale(key, 10, 22_000L)
        multiple.noteCraft(emptySet(), 1, key to 10, 22_001L)
        check("sale explains 10 removed units", multiple.matchSale(key, 20, 23_000, 5_000, removed), 10)
        check("craft explains the other 10 removed units", multiple.matchCraftInput(key, 10, 23_000, 5_000, removed), 10)
        check("outbound evidence mentions source and remainder",
            multiple.journal.recent(setOf(key)).filter { it.batch == removed && it.evidence != 0L }
                .map { it.kind to it.remaining },
            listOf(PickupJournal.Kind.SALE to 0, PickupJournal.Kind.CRAFT_INPUT to 0))

        val credit = multiple.journal.credit(key, 20, inSession = true, detail = "Mining", batch = batch)
        multiple.journal.add(PickupJournal.Kind.REVERSE, key, 10, removed, credit = credit, sessionDelta = 0, totalDelta = -10)
        val lastReversal = multiple.journal.recent(setOf(key), 1)
        check("a reversal also links the original credit", lastReversal.any { it.kind == PickupJournal.Kind.CREDIT && it.credit == credit }, true)
        check("the reversal keeps separate session and total changes", lastReversal.last().let { it.sessionDelta to it.totalDelta },
            0L to -10L)

        val smallJournal = PickupJournal(3)
        repeat(10) { smallJournal.add(PickupJournal.Kind.CREDIT, key, 1) }
        check("ring storage is bounded", smallJournal.recent(emptySet()).size, 3)
        check("identical records respect query limit", smallJournal.recent(setOf(key), 1).size, 1)

        val review = PickupJournal(3)
        val raw = review.newBatch("Added items: unreadable")
        review.flag(PickupJournal.ReviewReason.SACK_DETAILS, raw, detail = "no item rows")
        review.flag(PickupJournal.ReviewReason.SACK_DETAILS, raw, detail = "same batch")
        repeat(10) { review.add(PickupJournal.Kind.ADDED, key, 1) }
        check("ordinary entries do not evict flagged source text", review.recentReview().single().source, "Added items: unreadable")
        check("one batch is counted once per review reason", review.reviewSummary(), listOf(PickupJournal.ReviewReason.SACK_DETAILS to 1L))
        val receipt = review.nextEvidence()
        review.add(PickupJournal.Kind.SACK_DELIVERY, key, 400, evidence = receipt, remaining = 200)
        review.add(PickupJournal.Kind.INVENTORY_DELIVERY, key, 200, evidence = receipt, remaining = 0)
        val booked = review.credit(key, 10, true, "Mining")
        review.add(PickupJournal.Kind.REVERSE, key, 2, credit = booked, sessionDelta = 0, totalDelta = -2)
        check("valid split deductions and a Total-only reversal do not flag consistency", review.reviewSummary().count { it.first.invariant }, 0)
        review.add(PickupJournal.Kind.SACK_DELIVERY, key, 1, evidence = receipt, remaining = 0)
        review.add(PickupJournal.Kind.REVERSE, key, 3, credit = booked + 100, sessionDelta = -3, totalDelta = -3)
        check("overused receipt and missing reversal target are consistency flags",
            review.reviewSummary().filter { it.first.invariant }.map { it.first },
            listOf(PickupJournal.ReviewReason.EVIDENCE_BALANCE, PickupJournal.ReviewReason.REVERSAL_LINK))
        repeat(40) { review.flag(PickupJournal.ReviewReason.FORGE_NO_REMOVALS) }
        check("review record retention is bounded", review.recentReview(100).size, 32)
        check("connection totals survive review ring eviction",
            review.reviewSummary().first { it.first == PickupJournal.ReviewReason.FORGE_NO_REMOVALS }.second, 40L)
    }

    println("bulk sales, crafted inputs and combat")
    run {
        val ore = "FINE_PERIDOT_GEM"
        val product = "FLAWLESS_PERIDOT_GEM"
        val mithril = "ENCHANTED_MITHRIL"
        val summary = ItemQuantity.bulkSale("[Bazaar] Sold 1,234 items for 5,678,900 coins!")
        check("summary carries a capped quantity without guessing its source", summary, BulkSale(1_234, null))
        check("explicit inventory summary stays on inventory", ItemQuantity.bulkSale("[Bazaar] Sold 64 items from your inventory for 10,000 coins!"),
            BulkSale(64, BulkSaleSource.INVENTORY))
        val sackSale = PickupReconciliation()
        sackSale.noteBulkSelection(BulkSaleSource.SACK, 1_000)
        sackSale.noteBulkSale(checkNotNull(summary), 1_100)
        check("a named Sack selection is not consumed by a concurrent inventory decrease",
            run {
                sackSale.noteMarketRemoval(mithril, 64, 1_150)
                sackSale.matchSale(mithril, 500, 1_300, 5_000)
            }, 500)
        check("multi-item Sack sale matches remaining quantity per negative row", sackSale.matchSale(ore, 800, 1_500, 5_000), 734)
        check("bulk sale cannot swallow a later true withdrawal", sackSale.matchSale(mithril, 10, 2_000, 5_000), 0)
        check("fresh Sack gains do not use a sale receipt", sackSale.matchGain(mithril, 500, 1_500, 5_000, 2_100), 500)
        val sourceUnknown = PickupReconciliation()
        sourceUnknown.noteBulkSale(BulkSale(100, null), 3_000)
        check("unlabeled bulk sale can match the nearby signed batch", sourceUnknown.matchSale(mithril, 60, 3_200, 5_000), 60)
        check("unlabeled sale can match another row of the same batch", sourceUnknown.matchSale(ore, 20, 3_200, 5_000), 20)
        check("remainder of an inferred bulk sale cannot cover a later batch", sourceUnknown.matchSale(mithril, 20, 3_500, 5_000), 0)


        for (source in listOf(BulkSaleSource.INVENTORY, null)) {
            val market = PickupReconciliation()
            market.noteMarketRemoval(mithril, 64, 9_000)
            market.noteBulkSale(BulkSale(64, source), 9_050)
            market.noteSale(mithril, 100, 9_200)
            check("inventory bulk $source cannot steal the next named sack sale", market.matchSale(mithril, 100, 9_300, 5_000), 100)
        }
        val crafts = PickupReconciliation()
        crafts.noteCraft(setOf(product), 1, ore to 80, 20_000)
        check("crafted item can arrive in inventory before the Sack input report", crafts.deliveries.takeInventory(product, 1, 20_200), 1)
        check("recipe explains the negative Sack-only ingredient line", crafts.matchCraftInput(ore, 100, 20_300, 5_000), 80)
        check("one craft cannot explain another removal", crafts.matchCraftInput(ore, 20, 20_350, 5_000), 0)
        check("a known recipe does not hide other withdrawals", crafts.mayHaveUnknownCraftInput(20_350, 5_000), false)
        check("future ore stays eligible after a craft", crafts.matchGain(ore, 80, 20_500, 5_000, 21_100), 80)
        crafts.noteCraft(setOf(product), 1, ore to 80, 30_000)
        crafts.noteInventoryCraftInput(ore, 64, 30_050)
        check("recipe separates ingredients taken from inventory from Sack ingredients",
            crafts.matchCraftInput(ore, 20, 30_200, 5_000), 16)
        crafts.noteCraft(emptySet(), 1, null, 40_000)
        check("unlisted recipe still identifies possible Sack consumption", crafts.mayHaveUnknownCraftInput(40_200, 5_000), true)
        check("craft context expires without becoming a long return credit", crafts.mayHaveUnknownCraftInput(76_000, 5_000), false)
        check("RCM right-click uses the server item ID", CombatActions.isWeaponUse("STARRED_BAT_WAND", false), true)
        check("shortbow right-click is a combat attempt", CombatActions.isWeaponUse("TERMINATOR", false), true)
        check("normal bow works without a known SkyBlock ID", CombatActions.isWeaponUse(null, true), true)
        check("teleport utility is not a combat attempt", CombatActions.isWeaponUse("ASPECT_OF_THE_END", false), false)
        val gate = CrystalHollowsGate(10, 10_000)
        gate.onBossFight(10_000)
        check("Boss sidebar starts a cold combat timer", gate.isCounting(10_001, 60_000, false, false), true)
        gate.clearSignals()
        gate.onBossFight(12_000)
        check("Boss timer restarts after a teleport cleared signals", gate.isCounting(12_001, 60_000, false, false), true)
        val gummy = SlayerConsumableCosts()
        val consumed = mutableListOf<Pair<Int, Long>>()
        gummy.record(1, 10_000L)
        gummy.settle(21_000L) { amount, at -> consumed += amount to at }
        gummy.settle(22_000L) { amount, at -> consumed += amount to at }
        gummy.record(2, 22_000L)
        gummy.settle(622_001L) { amount, at -> consumed += amount to at }
        check("Gummy used before the quest settles once at its original time", consumed, listOf(1 to 10_000L))
    }

    println("fossil excavation")
    run {
        val block = ExcavationRewardBlock()
        val deliveries = NonLootDeliveries()
        val firstResult = 100_000L
        val rewards = listOf(
            "  EXCAVATION COMPLETE",
            "",
            "  REWARDS",
            "    \uE054 Fine Citrine Gemstone",
            "    \uE054 Flawed Citrine Gemstone x40",
            "    \uE051 Flawed Peridot Gemstone x20",
            "    Fossil Essence x10",
            "    Glacite Powder x1,223",
            "▬".repeat(64),
        )
        val expected = listOf(
            "Fine Citrine Gemstone" to 1L,
            "Flawed Citrine Gemstone" to 40L,
            "Flawed Peridot Gemstone" to 20L,
            "Fossil Essence" to 10L,
            "Glacite Powder" to 1_223L,
        )
        val rows = rewards.mapNotNull { block.accept(it, firstResult) }
        check("archive replay: parses all Fossil Excavator reward rows", rows, expected)
        check("ordinary chat after the footer is not read as an excavation reward",
            block.accept("    Enchanted Tungsten x2", firstResult + 100L), null)
        check("the essence window includes the completion tick", block.recentResult(firstResult + 100L), true)
        check("the essence window still covers 3.5s trailing action bar", block.recentResult(firstResult + 3_500L), true)
        check("the essence window expires for later mining", block.recentResult(firstResult + 3_501L), false)
        check("only the Fossil Excavator title is excluded",
            listOf("Fossil Excavator", "Fossil Essence Shop", "Mineshaft", null).map(ExcavationRewardBlock::isExcavator),
            listOf(true, false, false, false))
        check("a mining reward without an excavation header is untouched",
            block.accept("    Flawed Peridot Gemstone x30", firstResult + 10_000L), null)

        for ((name, amount) in rows.take(3)) deliveries.record(setOf(name), amount.toInt(), firstResult, canEnterSack = true)
        val receiptAt = firstResult + 5_000L
        val excluded = deliveries.takeSack("Fine Citrine Gemstone", 1, receiptAt, 5_000L) +
            deliveries.takeSack("Flawed Citrine Gemstone", 40, receiptAt, 5_000L) +
            deliveries.takeSack("Flawed Peridot Gemstone", 23, receiptAt, 5_000L)
        check("archive replay: all 61 excavation items are excluded, preserving 3 mined items", 64 - excluded, 3)

        val nextResult = 110_000L
        block.accept("  EXCAVATION COMPLETE", nextResult)
        block.accept("  REWARDS", nextResult)
        val (name, qty) = checkNotNull(block.accept("    Enchanted Tungsten x2", nextResult))
        deliveries.record(setOf(name), qty.toInt(), nextResult, canEnterSack = true)
        check("a slot arriving before the excavation chat can consume its reward",
            deliveries.takeInventory(name, 1, nextResult - 300L), 1)
        check("the sack can only match the remaining excavation reward",
            deliveries.takeSack(name, 4, nextResult + 7_000L, 5_000L), 1)
        check("ordinary tungsten after the excavation still counts",
            deliveries.takeInventory(name, 4, nextResult + 8_000L), 0)
    }

    println("sack deposit netting")
    run {
        val deposits = SackDeposits(600L)
        deposits.record("OPAL", 1_407, 10_000L)
        check("a partial batch consumes only the observed transfer it needs", deposits.take("OPAL", 63, 11_000L, 2_000L), 63)
        check("the rest can be matched once on a later batch", deposits.take("OPAL", 1_408, 12_000L, 3_000L), 1_344)
        check("a same-name gain with no transfer evidence is independent", deposits.take("OPAL", 1_408, 13_000L, 1_000L), 0)
        deposits.record("OPAL", 4, 15_150L)
        deposits.record("OPAL", 5, 15_800L)
        check("a batch before the scan can match the observed deposit within its defer period", deposits.take("OPAL", 10, 15_000L, 500L), 4)
        check("a deposit observed after that period belongs to a later batch", deposits.take("OPAL", 10, 16_000L, 500L), 5)
        deposits.record("OPAL", 7, 17_000L)
        check("a deposit can match at the full window plus 15 seconds", deposits.take("OPAL", 2, 37_000L, 5_000L), 2)
        check("a 25-second-old deposit cannot offset new drops", deposits.take("OPAL", 10, 42_000L, 5_000L), 0)
    }

    println("late sacks messages after Bazaar claims")
    run {
        val key = "ENCHANTED_TUNGSTEN"
        val deliveries = NonLootDeliveries()
        val deposits = SackDeposits(600L)

        fun claim(amount: Int, inventoryGain: Int, now: Long) {
            val parsed = PurchaseDelivery.parse(
                "[Bazaar] Claimed ${amount.toString().reversed().chunked(3).joinToString(",").reversed()}x Enchanted Tungsten worth 15,000,000 coins bought for 13,097 each!"
            ) ?: error("Expected Bazaar delivery")
            deliveries.record(setOf(key), parsed.amount, now, parsed.canEnterSack)
            check("claim of $amount credits zero for the $inventoryGain units delivered to inventory",
                inventoryGain - deliveries.takeInventory(key, inventoryGain, now), 0)
        }

        fun scanDecrease(amount: Int, now: Long, verdict: RemovalVerdict) {
            val deposit = verdict == RemovalVerdict.DEPOSIT
            val bought = deliveries.removeInventory(key, amount, transferredToSack = deposit)
            if (deposit) deposits.record(key, amount, now)
            if (verdict == RemovalVerdict.COST_AND_CREDIT) deliveries.recordSackTransfer(key, bought, now)
        }

        fun sackGain(amount: Int, now: Long): Int {
            val remaining = amount - deposits.take(key, amount, now, 5_000L)
            return remaining - deliveries.takeSack(key, remaining, now, 5_000L)
        }

        claim(1_216, 1_212, 10_000L)
        val lateClear = ScanRules.removalVerdict(ScreenKind.NONE, msSinceSackClosed = 200)
        scanDecrease(1_212, 11_200L, lateClear)
        check("1,212 deposited plus four direct-to-sack units, 9s delay", sackGain(1_216, 20_200L), 0)

        claim(1_216, 1_216, 22_000L)
        claim(322, 322, 23_000L)
        val inSack = ScanRules.removalVerdict(ScreenKind.SACK)
        val afterEsc = ScanRules.removalVerdict(ScreenKind.NONE, leavingSackGui = true)
        val afterSwitchToForge = ScanRules.removalVerdict(ScreenKind.CONVERSION, leavingSackGui = true)
        check("Chat -> Sack of Sacks with a screen open throughout -> deposit", inSack, RemovalVerdict.DEPOSIT)
        check("Sack of Sacks -> ESC -> deposit before rebasing", afterEsc, RemovalVerdict.DEPOSIT)
        check("Sack of Sacks -> Forge -> deposit before rebasing", afterSwitchToForge, RemovalVerdict.DEPOSIT)
        scanDecrease(1_216, 24_000L, afterEsc)
        scanDecrease(322, 25_000L, afterSwitchToForge)
        check("second claim's transfer is excluded after 10s", sackGain(1_216, 34_000L), 0)
        check("third claim's transfer is excluded after 13s", sackGain(322, 38_000L), 0)
        check("the next five mined Tungsten are credited in full", sackGain(5, 38_100L), 5)

        claim(160, 160, 40_000L)
        scanDecrease(165, 41_000L, ScanRules.removalVerdict(ScreenKind.NONE))
        check("a fallback receipt cannot absorb fresh inventory loot",
            deliveries.takeInventory(key, 5, 41_100L), 0)
        check("unknown sack transfer offsets only purchased inventory units", sackGain(165, 55_000L), 5)
        check("a fallback receipt cannot be spent twice", sackGain(5, 55_100L), 5)

        claim(64, 64, 60_000L)
        scanDecrease(64, 61_000L, ScanRules.removalVerdict(ScreenKind.CONVERSION))
        check("purchased materials consumed inside Forge never create a sack receipt", sackGain(64, 62_000L), 64)
    }

    println("sack compaction and existing stock")
    run {
        val buffer = CaptureBuffer()
        val peridot = "MINING/normal/1/FLAWED_PERIDOT_GEM"
        val archivedBatches = listOf(16 to 1_280, 7 to 560, 4 to 320)
        val replay = archivedBatches.mapIndexed { index, (products, removed) ->
            buffer.reconcileSackCompaction(peridot, products, 80, removed, index * 30_000L)
        }
        check("archive replay: 27 fine from old stock add zero new product",
            replay.sumOf { it.remainingProducts }, 0)
        check("archive replay: all 2,160 consumed flawed are explained",
            replay.sumOf { it.directRemoval }, 2_160)
        check("archive replay: no new raw is inferred from a fully matched conversion",
            replay.sumOf { it.newlyAddedInputs }, 0)
        check("same-batch compaction adds only the fresh raw hidden by the net removal",
            buffer.reconcileSackCompaction(peridot, 27, 80, 2_100, 90_000L),
            CaptureBuffer.SackCompaction(0, 60, 2_100, 0))
        check("a directly acquired fine remains when signed inputs cover only two conversions",
            buffer.reconcileSackCompaction(peridot, 3, 80, 160, 120_000L),
            CaptureBuffer.SackCompaction(1, 0, 160, 0))
        check("a fine with no evidence of conversion is ordinary loot",
            buffer.reconcileSackCompaction(peridot, 1, 80, 0, 121_000L),
            CaptureBuffer.SackCompaction(1, 0, 0, 0))
        buffer.noteCompactionInput(peridot, 100, 130_000L)
        check("stock from the previous batch can finish the conversion",
            buffer.reconcileSackCompaction(peridot, 2, 80, 60, 160_000L),
            CaptureBuffer.SackCompaction(0, 0, 60, 100))
        check("old removal cannot explain a later fine twice",
            buffer.reconcileSackCompaction(peridot, 1, 80, 0, 161_000L),
            CaptureBuffer.SackCompaction(1, 0, 0, 0))
        buffer.noteCompactionInput(peridot, 80, 170_000L)
        check("reset revisions do not share a pool", buffer.reconcileSackCompaction(
            "MINING/normal/2/FLAWED_PERIDOT_GEM", 1, 80, 0, 171_000L),
            CaptureBuffer.SackCompaction(1, 0, 0, 0))
    }

    println("capture buffer")
    run {
        val buffer = CaptureBuffer()
        buffer.addRemoval("OIL_BARREL", 100, 0L)
        check("removal cancels the next pickup", buffer.takeCredit("OIL_BARREL", 40, 100L), 0)
        check("leftover removal still covers the rest", buffer.takeCredit("OIL_BARREL", 60, 200L), 0)
        check("removal is used up", buffer.takeCredit("OIL_BARREL", 1, 300L), 1)
    }
    run {
        val buffer = CaptureBuffer()
        buffer.addRemoval("OIL_BARREL", 5, 0L)
        check("expired removal does not cancel loot", buffer.takeCredit("OIL_BARREL", 10, 20_000L), 10)
    }
    run {
        val buffer = CaptureBuffer()
        buffer.addRemoval("MITHRIL", 160, 0L)
        val compaction = { key: String -> if (key == "ENCHANTED_MITHRIL") "MITHRIL" to 160 else null }
        check("compacted block is covered by the raw stack", buffer.takeCredit("ENCHANTED_MITHRIL", 1, 100L, compaction), 0)
        check("a second block has nothing left to lean on", buffer.takeCredit("ENCHANTED_MITHRIL", 1, 200L, compaction), 1)
    }
    run {
        val buffer = CaptureBuffer()
        buffer.noteSkipped("OIL_BARREL", 1_407, 1_000L)
        check("skipped withdrawal nets the next line", buffer.takeSkipped("OIL_BARREL", 1_408, 1_500L), 1_407)
        check("skipped withdrawal is used up", buffer.takeSkipped("OIL_BARREL", 1_408, 1_500L), 0)
        buffer.noteSkipped("OIL_BARREL", 2, 1_000L)
        check("skipped withdrawal expires", buffer.takeSkipped("OIL_BARREL", 10, 61_001L), 0)
        buffer.notePendingWithdrawal("OPAL", 4, 1_000L)
        check("a late inventory increase only offsets the signed withdrawal", buffer.takePendingWithdrawal("OPAL", 6, 1_500L), 4)
        check("a subsequent same-name drop is independent", buffer.takePendingWithdrawal("OPAL", 6, 1_600L), 0)
        buffer.notePendingWithdrawal("OPAL", 2, 2_000L)
        check("old withdrawals cannot explain new pickups", buffer.takePendingWithdrawal("OPAL", 2, 4_000L), 0)
    }

    run {
        val buffer = CaptureBuffer()
        buffer.noteCompactionInput("ROUGH_AMETHYST_GEM", 80, 0L)
        check("pool pays for one product", buffer.takeCompactionInput("ROUGH_AMETHYST_GEM", 80, 100L), 80)
        check("pool is used up", buffer.takeCompactionInput("ROUGH_AMETHYST_GEM", 80, 200L), 0)
    }
    run {
        val buffer = CaptureBuffer()
        buffer.noteCompactionInput("ROUGH_AMETHYST_GEM", 40, 0L)
        buffer.noteCompactionInput("ROUGH_AMETHYST_GEM", 40, 10L)
        check("pool accumulates across lines", buffer.takeCompactionInput("ROUGH_AMETHYST_GEM", 80, 100L), 80)
    }
    run {
        val buffer = CaptureBuffer()
        buffer.noteCompactionInput("FLAWED_PERIDOT_GEM", 1_520, 0L)
        check("pool gives what it has when short", buffer.takeCompactionInput("FLAWED_PERIDOT_GEM", 9_999, 100L), 1_520)
    }
    run {
        val buffer = CaptureBuffer()
        buffer.noteCompactionInput("ROUGH_PERIDOT_GEM", 100, 0L)
        check("only one complete product uses the pool", buffer.takeCompactionInput("ROUGH_PERIDOT_GEM", 160, 100L, 80), 80)
        check("an incomplete product leaves the pool intact", buffer.takeCompactionInput("ROUGH_PERIDOT_GEM", 80, 200L, 80), 0)
        check("current and earlier inputs complete a product", buffer.takeCompactionInput("ROUGH_PERIDOT_GEM", 20, 300L, 80, 60), 20)
    }
    run {
        val buffer = CaptureBuffer()
        buffer.noteCompactionInput("TUNGSTEN", 6_880, 0L)
        check("pool entry expires after ten minutes", buffer.takeCompactionInput("TUNGSTEN", 6_880, 700_000L), 0)
    }
    run {
        val buffer = CaptureBuffer()
        buffer.noteCompactionInput("UMBER", 160, 0L)
        buffer.clear()
        check("clear wipes the pool", buffer.takeCompactionInput("UMBER", 160, 100L), 0)
    }

    println("essence action-bar dedup")
    run {
        val deduper = EssenceDeduper()
        check("initial essence gain is credited", deduper.accept("Ice Essence", 100, 0L), true)
        check("transient ability bar transitions state once", deduper.onEmptyBar(400L), true)
        check("consecutive non-essence bar does not re-trigger transition", deduper.onEmptyBar(500L), false)
        check("restored essence text after ability bar is deduplicated", deduper.accept("Ice Essence", 100, 1_400L), false)
        check("same essence after window expires is credited again", deduper.accept("Ice Essence", 100, 4_000L), true)
        check("changed amount within window is credited as a new gain", deduper.accept("Ice Essence", 200, 4_500L), true)
        deduper.clear()
        check("world change clears dedup state", deduper.accept("Ice Essence", 200, 4_600L), true)
    }

    println("crystal hollows manual mining gate")
    run {
        val gate = CrystalHollowsGate()
        val grace = 60_000L

        // 1. Entering Crystal Hollows: plain mining off by default, 20 blocks never auto-start, Nucleus still allowed.
        gate.onWorldReset()
        check("hollows defaults to plain mining disabled", gate.hollowsMiningActive, false)
        check("hollows default blocks plain mining pickups", gate.isPickupAllowed(isMining = true, inCrystalHollows = true), false)
        check("hollows default shows paused/start state in UI", gate.isPausedInUi(isMining = true, inCrystalHollows = true), true)
        check("hollows default still allows Nucleus slice settlement", gate.canBookMiningSliceLoot(isMining = true), true)
        for (i in 1..20) {
            gate.onMiningContact(i.toLong(), 1_000L + i * 300L, grace, inCrystalHollows = true)
        }
        check("20 blocks in hollows do not auto-start mining", gate.hollowsMiningActive, false)
        check("20 blocks in hollows do not start the clock", gate.isCounting(7_000L, grace, isMining = true, inCrystalHollows = true), false)
        check("20 blocks in hollows keep pickups blocked", gate.isPickupAllowed(isMining = true, inCrystalHollows = true), false)
        check("Nucleus settlement remains open after 20 ignored blocks", gate.canBookMiningSliceLoot(isMining = true), true)

        // 2. Manual start -> 2 blocks start clock -> >60s auto-Idle -> 2 blocks resume.
        check("clicking Start mining activates hollows mining", gate.togglePause(inCrystalHollows = true), true)
        check("manual start enables pickups", gate.isPickupAllowed(isMining = true, inCrystalHollows = true), true)
        check("manual start clears paused UI state", gate.isPausedInUi(isMining = true, inCrystalHollows = true), false)
        check("clock stays idle before mining blocks", gate.isCounting(10_000L, grace, isMining = true, inCrystalHollows = true), false)
        check("first block arms the hollows mining clock",
            gate.onMiningContact(101L, 10_000L, grace, inCrystalHollows = true), CrystalHollowsGate.SignalOutcome.ARMED)
        check("clock is not counting after a single block", gate.isCounting(10_000L, grace, isMining = true, inCrystalHollows = true), false)
        check("second block within 3s starts the clock",
            gate.onMiningContact(102L, 10_400L, grace, inCrystalHollows = true), CrystalHollowsGate.SignalOutcome.STARTED)
        check("clock counts right after second block", gate.isCounting(10_400L, grace, isMining = true, inCrystalHollows = true), true)
        check("clock still counts at the 60s grace edge", gate.isCounting(70_400L, grace, isMining = true, inCrystalHollows = true), true)
        check("clock automatically enters Idle after 60s without signals",
            gate.isCounting(70_401L, grace, isMining = true, inCrystalHollows = true), false)
        check("auto-Idle does not flip back to paused UI state",
            gate.isPausedInUi(isMining = true, inCrystalHollows = true), false)
        gate.onMiningContact(103L, 80_000L, grace, inCrystalHollows = true)
        gate.onMiningContact(104L, 80_400L, grace, inCrystalHollows = true)
        check("mining again after auto-Idle resumes the clock",
            gate.isCounting(80_400L, grace, isMining = true, inCrystalHollows = true), true)

        // 3. Manual pause in hollows -> stops clock & pickups without setting global pause; 20 blocks stay off; Nucleus stays open.
        check("clicking Pause in hollows stops mining", gate.togglePause(inCrystalHollows = true), false)
        check("pausing in hollows does not set global isPaused", gate.isPaused, false)
        check("pausing in hollows disables pickups immediately", gate.isPickupAllowed(isMining = true, inCrystalHollows = true), false)
        check("pausing in hollows stops the clock immediately", gate.isCounting(80_500L, grace, isMining = true, inCrystalHollows = true), false)
        check("pausing in hollows keeps Nucleus settlement allowed", gate.canBookMiningSliceLoot(isMining = true), true)
        for (i in 1..20) {
            gate.onMiningContact(200L + i, 81_000L + i * 300L, grace, inCrystalHollows = true)
        }
        check("20 blocks after pausing in hollows never auto-resume", gate.hollowsMiningActive, false)
        check("clock remains stopped after 20 blocks while paused in hollows",
            gate.isCounting(87_000L, grace, isMining = true, inCrystalHollows = true), false)
        check("manual click re-enables hollows mining", gate.togglePause(inCrystalHollows = true), true)
        gate.onMiningContact(301L, 90_000L, grace, inCrystalHollows = true)
        gate.onMiningContact(302L, 90_300L, grace, inCrystalHollows = true)
        check("mining after second manual start counts again",
            gate.isCounting(90_300L, grace, isMining = true, inCrystalHollows = true), true)

        // 4. Switching from Crystal Hollows (even after clicking Pause there) to Dwarven Mines restores normal mining.
        gate.togglePause(inCrystalHollows = true)
        gate.onWorldReset()
        check("warping to Dwarven Mines is not polluted by hollows pause", gate.isPaused, false)
        check("Dwarven Mines allows pickups automatically", gate.isPickupAllowed(isMining = true, inCrystalHollows = false), true)
        check("Dwarven Mines is not shown as paused", gate.isPausedInUi(isMining = true, inCrystalHollows = false), false)
        gate.onMiningContact(401L, 100_000L, grace, inCrystalHollows = false)
        gate.onMiningContact(402L, 100_300L, grace, inCrystalHollows = false)
        check("Dwarven Mines starts counting automatically after 2 blocks",
            gate.isCounting(100_300L, grace, isMining = true, inCrystalHollows = false), true)

        // 5. Dwarven Mines manual pause still auto-resumes after 10 blocks in 10s, and global pause blocks Nucleus if carried in.
        check("pausing outside hollows sets global isPaused", gate.togglePause(inCrystalHollows = false), false)
        check("global pause blocks Dwarven Mines pickups", gate.isPickupAllowed(isMining = true, inCrystalHollows = false), false)
        for (i in 1..9) {
            gate.onMiningContact(500L + i, 110_000L + i * 300L, grace, inCrystalHollows = false)
        }
        check("9 blocks outside hollows keep global pause", gate.isPaused, true)
        gate.onMiningContact(510L, 113_000L, grace, inCrystalHollows = false)
        check("10th block in 10s outside hollows auto-resumes global pause", gate.isPaused, false)
        gate.onMiningContact(511L, 113_300L, grace, inCrystalHollows = false)
        check("next block after auto-resume starts counting in Dwarven Mines",
            gate.isCounting(113_300L, grace, isMining = true, inCrystalHollows = false), true)

        gate.setGlobalPaused(true)
        gate.onWorldReset()
        check("global pause blocks Nucleus settlement until resumed", gate.canBookMiningSliceLoot(isMining = true), false)
        gate.startOrResume(inCrystalHollows = true)
        check("Start mining clears global pause and activates hollows mining",
            !gate.isPaused && gate.hollowsMiningActive && gate.canBookMiningSliceLoot(isMining = true), true)
    }

    println()
    println(if (failures == 0) "ALL $checks CHECKS PASSED" else "$failures of $checks CHECKS FAILED")
    if (failures != 0) kotlin.system.exitProcess(1)
}

private fun qaRegressionChecks() {
    val key = "ENCHANTED_MITHRIL"
    val sales = PickupReconciliation()
    sales.noteMarketRemoval(key, 64, 1000)
    sales.noteSale(key, 64, 1000)
    sales.noteBulkSale(BulkSale(200, null), 1500)
    check("named inventory sale followed by withdrawal", sales.matchSale(key, 64, 3000, 5000), 0)
    check("anonymous bulk available for other item", sales.matchSale("COBBLESTONE", 200, 3000, 5000), 200)
    for (lag in listOf(0L, 50L, 80L, 150L, 200L)) {
        val scanned = PickupReconciliation()
        scanned.noteBulkSale(BulkSale(200, BulkSaleSource.INVENTORY), 1000)
        scanned.noteMarketRemoval(key, 64, 1000 + lag)
        scanned.noteSale(key, 64, 1500)
        check("bulk scan lag $lag leaves named Sack sale", scanned.matchSale(key, 64, 3000, 5000), 64)
        check("named Sack sale spent once at lag $lag", scanned.matchSale(key, 64, 3200, 5000), 0)
    }
    val consecutive = PickupReconciliation()
    consecutive.noteBulkSale(BulkSale(100, BulkSaleSource.INVENTORY), 1000)
    consecutive.noteMarketRemoval(key, 64, 1950)
    consecutive.noteBulkSale(BulkSale(100, BulkSaleSource.INVENTORY), 2000)
    consecutive.noteSale(key, 64, 2500)
    check("second bulk owns removal", consecutive.matchSale(key, 64, 3000, 5000), 64)
    val slowBatch = PickupReconciliation()
    slowBatch.noteBulkSale(BulkSale(200, null), 1000)
    check("five-second batch delivered a second late", slowBatch.matchSale(key, 200, 7000, 5000), 200)
    for (source in listOf(BulkSaleSource.INVENTORY, null)) {
        val reverse = PickupReconciliation()
        reverse.noteBulkSale(BulkSale(200, source), 1000)
        reverse.noteMarketRemoval(key, 64, 1500)
        reverse.noteSale(key, 64, 1500)
        check("bulk first $source preserves withdrawal", reverse.matchSale(key, 64, 3000, 5000), 0)
        check("bulk first $source retains its channel", reverse.matchSale("COBBLESTONE", 200, 3000, 5000),
            if (source == null) 200 else 0)
    }
    for (delay in listOf(4000L, 30000L, 30001L)) {
        val delayed = PickupReconciliation()
        delayed.noteBulkSale(BulkSale(200, null), 1000)
        check("unknown bulk at delay $delay", delayed.matchSale(key, 200, 1000 + delay, 30000),
            if (delay <= 30000) 200 else 0)
    }
    val container = ContainerTransferTracker(PickupJournal())
    container.scan("Chest", true, mapOf(key to 128), 0)
    for (slot in 1..2) container.click(1, slot, key, 64, slot * 50L)
    container.scan("Chest", false, mapOf(key to 64), 150)
    container.scan(null, true, emptyMap(), 200)
    check("two clicks, one sync, close", container.take(key, 128, 250, container.candidate(key, 250)!!), 128)
    container.scan("Chest", true, mapOf(key to 96), 300)
    container.click(2, 1, key, 32, 350)
    container.click(2, 2, key, 64, 400)
    container.scan("Chest", false, mapOf(key to 32), 450)
    container.scan(null, true, emptyMap(), 500)
    check("larger stack synchronizes first", container.take(key, 96, 550, container.candidate(key, 550)!!), 96)
    container.scan("Chest", true, mapOf(key to 160), 600)
    for ((slot, amount) in listOf(64, 64, 32).withIndex()) container.click(3, slot, key, amount, 650)
    container.scan("Chest", false, mapOf(key to 80), 700)
    container.scan(null, true, emptyMap(), 750)
    val page = container.candidate(key, 800)!!
    check("combined partial scan leaves unsynced clicks", container.take(key, 160, 800, page), 160)
    check("no double consumption after close", container.take(key, 1, 800, page), 0)
    val earlyFailure = NonLootDeliveries()
    repeat(2) { earlyFailure.record(setOf(key), 1, 1000L + it, true, "forge") }
    check("failure before scan releases latest attempt", earlyFailure.resolveClaim(null, false, 1100)?.at, 1001L)
    for (successes in 1..2) {
        val forge = NonLootDeliveries()
        repeat(2) { forge.record(setOf(key), 1, 1000L + it, true, "forge") }
        forge.confirmRemovedClaims(key, successes, 1200)
        if (successes == 1) forge.resolveClaim(null, false, 1250)
        check("same product forge confirmations $successes", forge.takeSack(key, 2, 12200, 15000), successes)
    }
    val stash = StashTransfers { 1L }
    stash.toSacks(1000)
    stash.observeDecrease(key, 50, 1100)
    stash.observeDecrease("COAL", 10, 1500)
    check("later GUI withdrawal stays separate", stash.consumeSackBatch(5000, 5000)?.moved, mapOf(key to 50))
    for (suffix in listOf("(-50k)", "(+1.5M)", "(-50,000", "(-")) {
        check("purse suffix $suffix", SlayerCoinFlow.readPurse("Purse: 1,234 $suffix")?.toLong(), 1234L)
    }
    val direct = listOf(3L, 4L).map { ReceiptPlanner.Claim(it, ReceiptPlanner.Source.DIRECT_SACK, 0, 1500, it) }
    val credit = ReceiptPlanner.Row(1, 1000, 10, true)
    for (n in 1..2) check("old Sack credit before $n purchases",
        ReceiptPlanner.plan(direct.take(n), listOf(credit), 1500, false).size, 0)
    val claims = direct.map { it.copy(source = ReceiptPlanner.Source.STASH, at = 2000) }
    check("no premature grouped stash correction",
        ReceiptPlanner.plan(claims, listOf(credit.copy(sack = false)), 2000, true).size, 0)
}

private fun settlementChecks() {
    val journal = PickupJournal()
    val parser = SlayerDropAnnouncements()
    val dice = SlayerDrop(SlayerType.INFERNO, "HIGH_CLASS_ARCHFIEND_DICE", 1)
    val deletion = checkNotNull(parser.result(1, "WOMP WOMP! You just DELETED a High Class Archfiend Dice!"))
    check("duplicate helmet packet", parser.result(1, "JACKPOT! You just DOUBLED a High Class Archfiend Dice!"), null)
    check("quoted notice ignored", parser.result(2, "Bob: WOMP WOMP! You just DELETED a High Class Archfiend Dice!"), null)
    check("helmet result suffix", parser.result(3, "JACKPOT! You just DOUBLED Pointy Eye x2!")?.amount, 2L)
    val credits = mutableMapOf<Long, Long>()
    fun session() = SlayerDropSettlement<Long>(journal, { drop, at, _ ->
        credits.merge(at, drop.amount, Long::plus)
        at
    }, { id, _ -> credits.remove(id) })
    run {
        val drops = session()
        val text = "VERY RARE DROP! (3x Foul Flesh) (+184\uE01A Magic Find)"
        val flesh = checkNotNull(parser.receive(4, text))
        check("Revenant quantity", flesh, SlayerDrop(SlayerType.REVENANT, "FOUL_FLESH", 3))
        drops.announce(flesh, 0, false, text)
        drops.tick(2200, false)
        drops.announce(flesh, 8000, false, text)
        drops.delivery(flesh.key, 6, 9000, "sack", 24000, flesh.slayer.questName, sackStart = 0)
        drops.tick(11000, false)
        check("combined sack spans two kills", credits.values.sum(), 6L)
    }
    for (delay in listOf(16_000L, 64_000L, 65_000L, 65_001L)) {
        val drops = session()
        credits.clear()
        drops.announce(dice, 0, false, "notice")
        drops.tick(1_999, false)
        check("no early booking $delay", credits.size, 0)
        drops.tick(2_000, false)
        check("announcement settles $delay", credits[0], 1L)
        drops.worldChanged()
        drops.outcome(deletion, delay)
        drops.tick(delay + 2_100, false)
        // The 65s receipt retention does not identify a new lobby's result.
        check("unbound cross-world result leaves old drop at $delay", credits.size, 1)
    }
    credits.clear()
    val helmet = session()
    helmet.announce(dice, 0, true, "notice")
    helmet.tick(2_000, false)
    check("helmet requires evidence", credits.size, 0)
    helmet.delivery(dice.key, 2, 4_000, "sack", 5_000)
    helmet.tick(4_601, false)
    check("sack confirms double", credits[0], 2L)
    helmet.announce(dice, 10_000, false, "notice")
    helmet.announce(dice, 10_050, false, "notice")
    helmet.outcome(deletion, 10_100)
    helmet.tick(12_100, false)
    check("ambiguous deletion retains both", credits.size, 3)
    helmet.announce(dice, 15_000, false, "notice")
    helmet.tick(15_100, true)
    helmet.tick(18_000, false)
    check("resume settles pre-pause announcement", credits.size, 4)
    val newConnection = session()
    newConnection.outcome(deletion, 20_000)
    newConnection.tick(23_000, false)
    check("connection cannot reverse prior receipts", credits.size, 4)
    val split = session()
    credits.clear()
    split.announce(dice, 0, true, "notice")
    split.outcome(SlayerDropAnnouncements.Outcome(dice.key, false, null), 40)
    split.delivery(dice.key, 1, 100, "inventory", slice = dice.slayer.questName)
    split.delivery(dice.key, 1, 500, "stash recovery", slice = dice.slayer.questName)
    split.tick(3000, false)
    check("split jackpot counts both units once", credits.values.sum(), 2L)
    credits.clear()
    val delayedResult = session()
    delayedResult.announce(dice, 0, true, "notice")
    delayedResult.delivery(dice.key, 1, 50, "inventory", slice = dice.slayer.questName)
    delayedResult.delivery(dice.key, 1, 80, "stash recovery", slice = dice.slayer.questName)
    delayedResult.outcome(SlayerDropAnnouncements.Outcome(dice.key, false, null), 100)
    delayedResult.tick(2200, false)
    check("late jackpot reclaims second delivery", credits.values.sum(), 2L)
    credits.clear()
    val earlySplit = session()
    earlySplit.delivery(dice.key, 1, 100, "inventory", slice = dice.slayer.questName)
    earlySplit.delivery(dice.key, 1, 130, "stash recovery", slice = dice.slayer.questName)
    earlySplit.announce(dice, 150, true, "notice")
    earlySplit.outcome(SlayerDropAnnouncements.Outcome(dice.key, false, null), 180)
    earlySplit.tick(2500, false)
    check("two early units before announcement and jackpot", credits.values.sum(), 2L)
    credits.clear()
    val late = session()
    late.delivery(dice.key, 1, 0, "inventory", slice = dice.slayer.questName)
    late.tick(2100, false)
    late.announce(dice, 30000, true, "new boss")
    late.outcome(deletion, 30100)
    late.tick(33000, false)
    check("second boss deletion leaves previous arrival", credits.values.sum(), 1L)
    credits.clear()
    val warp = session()
    warp.announce(dice, 0, false, "notice")
    warp.tick(2000, false)
    warp.worldChanged(2500)
    warp.delivery(dice.key, 1, 5000, "sack", slice = dice.slayer.questName)
    warp.tick(7200, false)
    check("undated Sack echo after warp", credits.values.sum(), 1L)
    for (quantity in 2..3) {
        credits.clear()
        val merged = session()
        merged.announce(dice, 0, false, "first")
        merged.announce(dice, 4000, false, "second")
        merged.tick(6100, false)
        merged.worldChanged(6500)
        merged.delivery(dice.key, quantity, 8000, "sack", slice = dice.slayer.questName)
        merged.tick(10200, false)
        check("two old drops with combined Sack x$quantity", credits.values.sum(), quantity.toLong())
    }
    credits.clear()
    val proof = session()
    proof.announce(dice, 10000, true, "helmet")
    proof.tick(12100, false)
    proof.worldChanged(12500)
    proof.delivery(dice.key, 1, 15000, "sack", sackStart = 5000)
    proof.tick(17500, false)
    check("dated Sack resolves pre-warp helmet even without activity at start", credits.values.sum(), 1L)
    proof.delivery(dice.key, 1, 18000, "sack", sackStart = 16000)
    proof.tick(20100, false)
    check("unattributed Sack cannot create new loot", credits.values.sum(), 1L)
    credits.clear()
    val transfers = ContainerTransferTracker(journal)
    transfers.scan("Personal Vault", true, mapOf("ore" to 64), 0)
    transfers.click(2, 5, "ore", 64, 100)
    transfers.scan(null, true, emptyMap(), 200)
    val page = checkNotNull(transfers.candidate("ore", 500))
    check("vault click then Esc mixed", transfers.take("ore", 67, 500, page), 64)
    check("vault cannot consume twice", transfers.take("ore", 64, 600, page), 0)
    check("vault evidence expires", transfers.candidate("ore", 2_201), null)
    val forge = NonLootDeliveries()
    forge.record(setOf("bar"), 4, 0, true, "forge")
    forge.resolveClaim("bar", false, 100)
    check("cancelled claim same amount", forge.takeInventory("bar", 4, 200), 0)
    forge.record(setOf("bar"), 4, 500, true, "forge")
    forge.resolveClaim("bar", true, 600)
    check("verified partial claim", forge.takeInventory("bar", 2, 2_000), 2)
    check("verified rest and fresh", forge.takeSack("bar", 5, 3_000, 5_000), 2)
    val stash = StashTransfers(journal::nextEvidence)
    stash.toSacks(100, mapOf("ore" to 7))
    check("stash details preserved", stash.consumeSackBatch(500, 5_000)?.moved, mapOf("ore" to 7))
    check("stash summary single use", stash.consumeSackBatch(700, 5_000), null)
    stash.toSacks(1_000, mapOf("ore" to 10, "bar" to 2))
    check("stash keeps unobserved keys", stash.consumeSackBatch(1_200, 5_000, mapOf("ore" to 6))?.moved?.get("ore"), 6)
    check("stash preserves split balance", stash.consumeSackBatch(1_800, 5_000, mapOf("ore" to 7, "bar" to 3))?.moved,
        mapOf("ore" to 4, "bar" to 2))
    check("spent stash details expire", stash.consumeSackBatch(2_000, 5_000), null)
    for (first in listOf(false, true)) {
        if (first) stash.toSacks(3000)
        stash.toSacks(3010, mapOf("ore" to 7))
        if (!first) stash.toSacks(3020)
        val part = stash.consumeSackBatch(3200, 5000, mapOf("ore" to 4))
        check("mixed detail and unknown $first", part, StashTransfers.SackMatch(mapOf("ore" to 4), true))
        check("mixed keeps only known outstanding $first", stash.consumeSackBatch(4000, 5000),
            StashTransfers.SackMatch(mapOf("ore" to 3), false))
    }

    credits.clear()
    val delayed = session()
    delayed.announce(dice, 0, true, "first")
    delayed.announce(dice, 400, true, "second")
    delayed.delivery(dice.key, 1, 200, "inventory")
    delayed.delivery(dice.key, 1, 400, "inventory")
    delayed.tick(2_400, false)
    check("two scans settle using observation times", credits, mapOf(0L to 1L, 400L to 1L))
    delayed.tick(2_450, true)
    delayed.outcome(deletion, 3_000)
    delayed.tick(3_100, false)
    check("pause preserves receipts and ambiguous deletion cannot choose", credits.size, 2)

    credits.clear()
    val edge = session()
    edge.announce(dice, 0, true, "notice")
    edge.tick(65_100, false)
    edge.delivery(dice.key, 1, 65_000, "inventory")
    edge.tick(65_700, false)
    check("last eligible inventory scan survives settlement delay", credits[0], 1L)
    val engine = PickupSettlementEngine<String, String, String>()
    engine.rememberCredit("ore", 6, 1_000, "first")
    engine.rememberCredit("ore", 4, 1_200, "second")
    fun correct(quantity: Long, accept: Boolean = true): Long {
        val ids = listOf("first", "second")
        val rows = engine.availableCredits("ore", 1_500L) { true }.map { (id, left) ->
            ReceiptPlanner.Row(ids.indexOf(id).toLong(), 1_200L, left, false)
        }
        val claim = ReceiptPlanner.Claim(42, ReceiptPlanner.Source.BAZAAR, 0L, 1_400L, quantity)
        val plan = ReceiptPlanner.plan(listOf(claim), rows, 1_500L, false)
        val parts = plan.associate { ids[it.credit.toInt()] to it.amount }
        return if (engine.commitCorrections("ore", parts) { accept }) parts.values.sum() else 0
    }
    check("ambiguous partial receipt preserves both", correct(5), 0L)
    check("rejected commit leaves both intact", correct(10, false), 0L)
    check("exact split clears both", correct(10), 10L)
    check("no second reversal", correct(10), 0L)
}
