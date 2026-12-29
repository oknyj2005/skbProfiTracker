package com.skbprofitracker.events.publishers

import com.google.gson.JsonParser
import com.skbprofitracker.SkbMod
import com.skbprofitracker.environment.ConnectionState
import com.skbprofitracker.environment.TrackingEnvironment
import com.skbprofitracker.environment.TrackingScope
import com.skbprofitracker.environment.TrackingScopeChanged
import com.skbprofitracker.capture.PickupJournal.Kind
import com.skbprofitracker.capture.CaptureBuffer
import com.skbprofitracker.capture.BazaarInventoryContext
import com.skbprofitracker.capture.BulkSaleSource
import com.skbprofitracker.capture.CommerceScreens
import com.skbprofitracker.capture.ForgeClaimTracker
import com.skbprofitracker.capture.ItemQuantity
import com.skbprofitracker.capture.ConfirmedConsumableUses
import com.skbprofitracker.capture.ConsumableClick
import com.skbprofitracker.capture.RemovalVerdict
import com.skbprofitracker.capture.NonLootDeliveries
import com.skbprofitracker.capture.ScanRules
import com.skbprofitracker.capture.SnapshotBaseline
import com.skbprofitracker.capture.ScreenKind
import com.skbprofitracker.events.EventBus
import com.skbprofitracker.events.models.ChatEvent
import com.skbprofitracker.events.models.GuiClosedEvent
import com.skbprofitracker.events.models.PlayerInteractEvent
import com.skbprofitracker.events.models.WorldChangedEvent
import com.skbprofitracker.items.ItemColors
import com.skbprofitracker.items.ItemTable
import com.skbprofitracker.tracker.Activity
import com.skbprofitracker.tracker.ActivityBucket
import com.skbprofitracker.tracker.CostLedger
import com.skbprofitracker.capture.PurchaseDelivery
import com.skbprofitracker.utils.ChatUtils.getFormattedString
import com.skbprofitracker.utils.Debug
import com.skbprofitracker.utils.ChatUtils.getUnformattedString
import com.skbprofitracker.utils.CommonUtils
import com.skbprofitracker.utils.GuiUtils
import com.skbprofitracker.utils.ItemUtils
import com.skbprofitracker.utils.getScreenCompat
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen
import net.minecraft.client.gui.screens.inventory.AnvilScreen
import net.minecraft.client.gui.screens.inventory.BrewingStandScreen
import net.minecraft.client.gui.screens.inventory.CraftingScreen
import net.minecraft.client.gui.screens.inventory.EnchantmentScreen
import net.minecraft.client.gui.screens.inventory.FurnaceScreen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.item.ItemStack

/**
 * Turns inventory snapshots into bucket ledger entries.
 *
 * The scan only ever compares totals: every [TICKS_INVENTORY_SCAN] ticks the inventory and
 * the currently open container are counted per price key, and increases are attributed to
 * whichever bucket is open at that moment. Items that moved from the container into the
 * inventory are netted out, otherwise every chest click would look like a pickup.
 *
 * Decreases are not ignored: they feed a short lived removal credit so that dropping an
 * item and picking it back up (or feeding the same item into a compactor) does not count
 * twice.
 */
object InventoryItemPickupPublisher {
    private const val TICKS_INVENTORY_SCAN = 4
    private const val INVENTORY_STABLE_MS = 3_500L

    private class InFlight {
        val consumables = ConfirmedConsumableUses()
        val bazaar = BazaarInventoryContext(SCREEN_CLOSE_GRACE_MS)
    }

    private val inFlight = ConnectionState(::InFlight)
    private val buffer: CaptureBuffer
        get() = reconciliation(checkNotNull(TrackingEnvironment.captureScope)).buffer

    private fun reconciliation(scope: TrackingScope) = PickupSettlement.session(scope).reconciliation

    private const val AUCTION_FILTER_MS = 5_000L
    private const val NPC_FILTER_MS = 2_000L
    private const val TRADE_FILTER_MS = 2_000L

    private var tickCounter = 0
    private data class InventorySnapshot(val inventory: Map<String, Int>, val container: Map<String, Int>)

    private val baseline = SnapshotBaseline<InventorySnapshot>()

    /** Item names the table did not know about, so a miss is logged once, not 5x a second. */
    private val unseenNames = mutableSetOf<String>()

    /** Gear churn can produce hundreds of one-off names; a sample is enough to notice gaps. */
    private var unseenLogged = 0
    private const val UNSEEN_LOG_LIMIT = 40
    private var lastScreen: Screen? = null
    private var wasInSackGui = false
    private var lastSackScreenClosedMs = 0L
    private var lastHandSackUseMs = 0L

    /** When any menu was last closed; used to drop the slot rewrite that follows it. */
    private var lastClosedWasStash = false
    private var lastScreenClosedMs = 0L
    private var lastCraftClosedMs = 0L

    private val SACK_GRAB = Regex("grab x([\\d,]+) (.+?) from sacks!")
    private const val SCREEN_CLOSE_GRACE_MS = 1_500L

    private val CONVERSION_SCREEN_NAMES = listOf(
        "crafting", "anvil", "enchant", "brewing", "reforge",
        "工作台", "合成", "铁砧", "附魔", "酿造", "锻造"
    )

    /**
     * Hypixel's own menu screens. Their slots are server side, so anything that appears to move
     * while one is open is a UI artefact rather than loot: rebuild the baseline and skip the scan.
     */
    private val MENU_SCREEN_NAMES = listOf(
        "skyblock menu", "skyblock 菜单", "skyblock选单",
        "fast travel", "skyblock leveling", "collections"
    )
    private var isInventoryLoaded = false
    private var lastFingerprint: String? = null
    private var fingerprintStableSince: Long? = null


    private var lastMarketClosedMs = 0L
    private var bazaarSignActive = false
    private var lastAuctionGuiClosedMs = 0L
    private var lastAuctionMessageMs = 0L
    private var lastNpcMessageMs = 0L
    private var lastTradeMs = 0L


    fun init() {
        SlayerDropPublisher.wearingHelmet = {
            val head = SkbMod.mc.player?.getItemBySlot(EquipmentSlot.HEAD)
            head == null || (!head.isEmpty && (ItemUtils.readSkyblockItemData(head)?.id == "HIGH_CLASS_ARCHFIEND_HELMET" ||
                head.hoverName.getUnformattedString().trim() == "High Class Archfiend Helmet"))
        }
        EventBus.subscribe(WorldChangedEvent::class) { resetInventoryBaseline() }
        EventBus.subscribeCapture(GuiClosedEvent::class, ::onGuiClosed)
        ScreenEvents.AFTER_INIT.register { _, screen, _, _ ->
            if (TrackingEnvironment.captureScope != null && screen is AbstractSignEditScreen && !bazaarSignActive) {
                bazaarSignActive = inFlight.get(TrackingEnvironment.captureScope)?.bazaar
                    ?.justClosed(System.currentTimeMillis()) == true
            }
        }
        EventBus.subscribeCapture(ChatEvent::class) { onChat(it.unformattedText) }
        EventBus.subscribeCapture(PlayerInteractEvent::class) { onPlayerInteract(it) }
        EventBus.subscribe(TrackingScopeChanged::class) {
            inFlight.clear()
            lastMarketClosedMs = 0L
            lastAuctionGuiClosedMs = 0L
            lastAuctionMessageMs = 0L
            lastNpcMessageMs = 0L
            lastTradeMs = 0L
            lastScreenClosedMs = 0L
            tickCounter = TICKS_INVENTORY_SCAN
            resetInventoryBaseline()
        }
    }

    private val click = ConsumableClick()

    fun beginItemUse() = click.begin()
    fun endItemUse() = click.end()

    private fun onPlayerInteract(event: PlayerInteractEvent) {
        if (ActivityBucket.isPaused || SkbMod.mc.getScreenCompat() != null || !TrackingEnvironment.checkCapture()) return
        val inventory = SkbMod.mc.player?.inventory ?: return
        val slot = if (event.isMainHand) inventory.selectedSlot else Inventory.SLOT_OFFHAND
        val stack = inventory.getItem(slot)
        val key = getEntryFromStack(stack)?.key ?: return
        if (!CostLedger.isTrackedConsumable(key)) return
        val scope = TrackingEnvironment.captureScope ?: return
        if (!click.claim(event.isMainHand)) return
        inFlight.forScope(scope).consumables.attempt(slot, key, stack.count, System.nanoTime() / 1_000_000L)
        if (Debug.verbose) Debug.trace("[consumable] attempted $key x${stack.count} in slot $slot")
    }

    fun onHandSackUse() {
        if (SkbMod.mc.getScreenCompat() != null || !TrackingEnvironment.checkCapture()) return
        val stack = SkbMod.mc.player?.mainHandItem ?: return
        if (!stack.isEmpty && stack.hoverName.getUnformattedString().contains("sack", ignoreCase = true)) {
            lastHandSackUseMs = System.currentTimeMillis()
        }
    }

    private fun playerMenu(containerId: Int): AbstractContainerMenu? {
        val player = SkbMod.mc.player ?: return null
        if (containerId == 0) return player.inventoryMenu
        return player.containerMenu.takeIf { it.containerId == containerId }
    }

    fun onBeforeContainerClick(containerId: Int, slotId: Int) {
        if (containerId == 0 || slotId < 0 || !SkbMod.mc.isSameThread || !GuiUtils.isInChest()) return
        val scope = TrackingEnvironment.captureScope ?: return
        val title = GuiUtils.getCurrentChestName() ?: return
        val bazaar = CommerceScreens.isBazaarTitle(title)
        if (!bazaar && !ForgeClaimTracker.isForgeScreenTitle(title)) {
            val slot = playerMenu(containerId)?.slots?.getOrNull(slotId) ?: return
            if (slot.container !== SkbMod.mc.player?.inventory && !slot.item.isEmpty && !GuiUtils.isInSacksGui() &&
                !CommerceScreens.isStashTitle(title) && !CommerceScreens.isAuctionTitle(title) && !isConversionScreen(GuiUtils.getBlockingScreen(), title) && !isMenuScreen(title)) {
                detectInventoryChanges()
                val key = getEntryFromStack(slot.item, false)?.key ?: return
                PickupSettlement.session(scope).containers.click(containerId, slotId, key, slot.item.count, System.currentTimeMillis())
            }
            return
        }
        CommonUtils.runWithCatching("Failed to observe a Bazaar or Forge click") {
            val player = SkbMod.mc.player ?: return@runWithCatching
            val slot = playerMenu(containerId)?.slots?.getOrNull(slotId) ?: return@runWithCatching
            if (slot.container === player.inventory || slot.item.isEmpty) return@runWithCatching
            val stack = slot.item
            val now = System.currentTimeMillis()
            val name = stack.hoverName.getUnformattedString().trim().removeSuffix("!")
            if (bazaar) {
                val source = when (name.lowercase()) {
                    "sell sacks now" -> BulkSaleSource.SACK
                    "sell inventory now" -> BulkSaleSource.INVENTORY
                    else -> null
                }
                if (source != null) reconciliation(scope).noteBulkSelection(source, now)
                return@runWithCatching
            }
            val forge = PickupSettlement.session(scope).forge
            if (ForgeClaimTracker.isConfirmTitle(title)) {
                if (name.equals("Confirm", ignoreCase = true) || name.equals("Confirm Process", ignoreCase = true)) {
                    forge.noteProcessConfirmed(now)
                }
                return@runWithCatching
            }
            if (!ForgeClaimTracker.isForgeMainTitle(title)) return@runWithCatching
            val entry = getEntryFromStack(stack, learnColors = false) ?: return@runWithCatching
            val (key, count) = forge.onSlotClick(
                containerId, slotId, title, true, entry.key, stack.count, ItemUtils.getUnformattedLoreLines(stack), now,
            ) ?: return@runWithCatching
            PickupSettlement.session(scope).invalidateStash()
            reconciliation(scope).deliveries.record(setOf(key), count, now, canEnterSack = true, origin = "forge")
            reconciliation(scope).journal.add(Kind.PENDING, key, count.toLong(), detail = "pending Forge slot $slotId")
            Debug.decision("[forge] claim ${count}x $key (slot $slotId)")
        }
    }

    internal fun isBazaarSignOpen(): Boolean = bazaarSignActive && SkbMod.mc.getScreenCompat() is AbstractSignEditScreen

    fun hasPendingConsumableUses(): Boolean =
        inFlight.get(TrackingEnvironment.captureScope)?.consumables?.hasPendingUses() == true

    fun onPlayerMenuSlot(containerId: Int, slot: Int, stack: ItemStack) {
        if (!hasPendingConsumableUses()) return
        val inventory = SkbMod.mc.player?.inventory ?: return
        val menuSlot = playerMenu(containerId)?.slots?.getOrNull(slot) ?: return
        if (menuSlot.container === inventory) onPlayerInventorySlot(menuSlot.containerSlot, stack)
    }

    fun onPlayerMenuContents(containerId: Int, stacks: List<ItemStack>) {
        val miningConsumableUses = inFlight.get(TrackingEnvironment.captureScope)?.consumables ?: return
        val inventory = SkbMod.mc.player?.inventory ?: return
        val menu = playerMenu(containerId) ?: return
        for (slot in miningConsumableUses.slots()) {
            val menuSlot = menu.findSlot(inventory, slot).orElse(-1)
            stacks.getOrNull(menuSlot)?.let { onPlayerInventorySlot(slot, it) }
        }
    }

    fun onHandStackMoved(offhandSwap: Boolean) {
        if (!SkbMod.mc.isSameThread || !hasPendingConsumableUses() || !TrackingEnvironment.checkCapture()) return
        val inventory = SkbMod.mc.player?.inventory ?: return
        cancelPendingUse(inventory.selectedSlot)
        if (offhandSwap) cancelPendingUse(Inventory.SLOT_OFFHAND)
    }

    fun onContainerClick(containerId: Int, clickedSlot: Int, changedSlots: IntArray, swapSlot: Int) {
        if (!SkbMod.mc.isSameThread || !hasPendingConsumableUses() || !TrackingEnvironment.checkCapture()) return
        val inventory = SkbMod.mc.player?.inventory ?: return
        val menu = playerMenu(containerId) ?: return
        fun cancelMenuSlot(index: Int) {
            val slot = menu.slots.getOrNull(index) ?: return
            if (slot.container === inventory) cancelPendingUse(slot.containerSlot)
        }
        cancelMenuSlot(clickedSlot)
        changedSlots.forEach(::cancelMenuSlot)
        if (swapSlot >= 0) cancelPendingUse(swapSlot)
    }

    private fun cancelPendingUse(slot: Int) {
        val consumables = inFlight.get(TrackingEnvironment.captureScope)?.consumables ?: return
        if (consumables.cancel(slot) && Debug.verbose) {
            Debug.trace("[consumable] cancelled by a manual move in slot $slot")
        }
    }

    fun onPlayerInventorySlot(slot: Int, stack: ItemStack) {
        val consumables = inFlight.get(TrackingEnvironment.captureScope)?.consumables ?: return
        if (!consumables.hasPendingUse(slot)) return
        CommonUtils.runWithCatching("Failed to confirm consumable use") {
            val key = getEntryFromStack(stack)?.key
            val count = if (stack.isEmpty) 0 else stack.count
            val used = consumables.serverUpdate(slot, key, count, System.nanoTime() / 1_000_000L)
            if (Debug.verbose) Debug.trace("[consumable] server slot $slot: ${key ?: "empty"} x$count, confirmed=$used")
            if (used != null) CostLedger.onConsumableUsed(used.first, used.second)
        }
    }

    internal fun onCaptureUnavailable() {
        if (baseline.initialized || lastFingerprint != null) resetInventoryBaseline()
    }

    internal fun scanTick(): Boolean {
        tickCounter++
        if (tickCounter < TICKS_INVENTORY_SCAN) return false
        tickCounter = 0

        var scanned = false
        CommonUtils.runWithCatching("Failed to detect inventory changes") {
            detectInventoryChanges()
            scanned = true
        }
        return scanned
    }

    private fun onGuiClosed(event: GuiClosedEvent) {
        if (event.guiName == "Chat") return
        val now = System.currentTimeMillis()
        val guiName = event.guiName
        if (isCraftingTitle(guiName)) lastCraftClosedMs = now
        val bazaarClosing = CommerceScreens.isBazaarTitle(guiName) || (event.signEditor && bazaarSignActive)
        val auctionClosing = CommerceScreens.isAuctionTitle(guiName)
        val marketClosing = bazaarClosing || auctionClosing
        val forgeClosing = ForgeClaimTracker.isForgeScreenTitle(guiName)
        val sackClosing = !marketClosing && !forgeClosing && !CommerceScreens.isStashTitle(guiName) &&
            guiName.contains("sack", ignoreCase = true)
        if (bazaarClosing) TrackingEnvironment.captureScope?.let { inFlight.forScope(it).bazaar.onClose(now) }
        if (forgeClosing) PickupSettlement.current()?.forge?.onClosed(now)
        if (marketClosing) lastMarketClosedMs = now
        if (auctionClosing) lastAuctionGuiClosedMs = now
        if (sackClosing) lastSackScreenClosedMs = now
        lastClosedWasStash = CommerceScreens.isStashTitle(guiName)
        lastScreenClosedMs = now

        // Actualize the baseline right after closing a container, so items taken out of a
        // chest are not counted on the next tick.
        CommonUtils.runWithCatching("Failed to detect inventory changes") {
            detectInventoryChangesAt(now, marketClosing = marketClosing, sackClosing = sackClosing)
            PickupSettlement.current()?.settleInventory(now)
        }
        if (event.signEditor) bazaarSignActive = false
    }

    private fun onChat(message: String) {
        val scope = TrackingEnvironment.captureScope ?: return
        val now = System.currentTimeMillis()
        inFlight.forScope(scope).bazaar.onChat(message, now)
        val settlement = PickupSettlement.session(scope)
        val reconciliation = settlement.reconciliation
        val trimmed = message.trim()
        if (isInventoryLoaded && trimmed.startsWith("You picked up ") && " stash!" in trimmed) {
            // Flush any inventory slots delivered since the last 4-tick scan using the same timestamp,
            // so lateStash/matchStash cannot drift across a millisecond boundary.
            CommonUtils.runWithCatching("Failed to detect inventory changes") {
                detectInventoryChangesAt(now)
            }
        }
        settlement.onStashChat(trimmed, now)
        if (message.startsWith("You don't have enough inventory space") || message.startsWith("Your inventory is full")) {
            reconciliation.deliveries.resolveClaim(null, false, now)?.let(settlement.forge::releaseFailed)
        }
        ItemQuantity.craft(message)?.let { craft ->
            settlement.invalidateStash()
            val keys = ItemTable.getChatKeys(craft.name)
            reconciliation.noteCraft(keys, craft.amount, keys.singleOrNull()?.let(::compactionRecipe), now)
        }
        ItemQuantity.sale(message)?.let { sale ->
            ItemTable.getChatKeys(sale.name).singleOrNull()?.let { reconciliation.noteSale(it, sale.amount, now) }
        }
        ItemQuantity.bulkSale(message)?.let { reconciliation.noteBulkSale(it, now) }
        when {
            message.startsWith("You bought") || message.startsWith("You sold") -> lastNpcMessageMs = now
            message.startsWith("You traded with") || message.contains("Trade completed") -> lastTradeMs = now
            message.contains("Auction") -> lastAuctionMessageMs = now
        }

        PurchaseDelivery.parse(message)?.let { delivery ->
            val bazaar = message.startsWith("[Bazaar]")
            settlement.invalidateStash(keepPickupName = bazaar)
            val keys = ItemTable.getChatKeys(delivery.name)
            val id = reconciliation.deliveries.record(keys, delivery.amount, now, delivery.canEnterSack,
                sackOnly = delivery.sackOnly, origin = if (bazaar) "bazaar delivery" else "purchase")
            if (bazaar) keys.singleOrNull()?.let { settlement.latePurchase(it, id, now, delivery.sackOnly) }
            Debug.decision("[purchase] delivery ${delivery.amount}x ${delivery.name} -> $keys")
        }

        // SkyHanni (and the Sacks GUI) hand sack contents straight into the inventory, so the
        // scan and the signed Sack report describe the same withdrawal.
        SACK_GRAB.find(message)?.let { match ->
            val amount = match.groupValues[1].replace(",", "").toIntOrNull() ?: 0
            val entry = ItemTable.get(match.groupValues[2].trim())
            if (entry != null && amount > 0) {
                buffer.notePendingWithdrawal(entry.key, amount, now)
                buffer.noteSkipped(entry.key, amount, now)
                if (Debug.enabled) Debug.log("[sacks] grab ${entry.key} -$amount")
            }
        }
    }

    private fun detectInventoryChanges(marketClosing: Boolean = false, sackClosing: Boolean = false) =
        detectInventoryChangesAt(System.currentTimeMillis(), marketClosing, sackClosing)

    private fun detectInventoryChangesAt(now: Long, marketClosing: Boolean = false, sackClosing: Boolean = false) {
        val scope = TrackingEnvironment.captureScope ?: return
        if (!isInventoryLoaded) {
            updateInventoryLoadedState()
            return
        }

        ScreenContext(scope, now, marketClosing, sackClosing).scan(scope, now)
    }

    // Snapshot once. Close windows only protect the gap before another screen opens.
    private class ScreenContext(scope: TrackingScope, now: Long, marketClosing: Boolean, sackClosing: Boolean) {
        val screen = GuiUtils.getBlockingScreen()
        val screenTitle = GuiUtils.getCurrentChestName(screen)
        val screenOpen = screen != null
        val forgeMainOpen = ForgeClaimTracker.isForgeMainTitle(screenTitle)
        val forgeOpen = ForgeClaimTracker.isForgeScreenTitle(screenTitle)
        private val flight = inFlight.forScope(scope)
        val settlement = PickupSettlement.session(scope)
        val forgeJustClosed = !screenOpen && settlement.forge.justClosed(now)
        val forgeConsumptionClosing = forgeJustClosed && settlement.forge.processJustConfirmed(now) &&
            now - lastScreenClosedMs < SCREEN_CLOSE_GRACE_MS
        val bazaarOpen = CommerceScreens.isBazaarTitle(screenTitle) || (bazaarSignActive && screen is AbstractSignEditScreen)
        val marketOpen = bazaarOpen || screenTitle?.let(CommerceScreens::isAuctionTitle) == true
        val stashOpen = !marketOpen && CommerceScreens.isStashTitle(screenTitle)
        val inSackGui = screenOpen && !marketOpen && !stashOpen && !forgeOpen && GuiUtils.isInSacksGui(screenTitle)
        val bazaarInventory = (bazaarOpen || !screenOpen) && flight.bazaar.protectsInventory(bazaarOpen, now)
        val leavingSackGui = (wasInSackGui || sackClosing) && !inSackGui
        val screenChanged = screen !== lastScreen
        val screenToggled = screenOpen != (lastScreen != null)
        val excavatorOpen = FossilExcavation.isOpen(screenTitle)
        val excavatorJustClosed = !screenOpen && FossilExcavation.justClosed(now)
        val marketJustClosed = marketClosing || now - lastMarketClosedMs < NonLootDeliveries.TRANSACTION_MS
        val marketInventory = marketOpen || (!screenOpen && (marketJustClosed || bazaarInventory))
        val conversionOpen = isConversionScreen(screen, screenTitle)
        val menuOpen = isMenuScreen(screenTitle)
        val screenKind = when {
            inSackGui -> ScreenKind.SACK
            bazaarOpen -> ScreenKind.BAZAAR
            conversionOpen || excavatorOpen || forgeOpen || forgeConsumptionClosing -> ScreenKind.CONVERSION
            GuiUtils.isInChest(screen) -> ScreenKind.CONTAINER
            screenOpen -> ScreenKind.CUSTOM_MENU
            else -> ScreenKind.NONE
        }
        val storage = (screenKind == ScreenKind.CONTAINER || screen is InventoryScreen) && !stashOpen && !marketOpen && !menuOpen
        val skipPickup = shouldSkipPickup(now, screenTitle, inSackGui)
        val includeCursor = !forgeOpen && !forgeJustClosed && !marketOpen && !bazaarInventory
        val stashScreen = stashOpen || (!screenOpen && lastClosedWasStash &&
            (screenChanged || now - lastScreenClosedMs < SCREEN_CLOSE_GRACE_MS))
        val craftingInventory = !marketInventory && (screen is CraftingScreen || isCraftingTitle(screenTitle) ||
            (!screenOpen && now - lastCraftClosedMs < SCREEN_CLOSE_GRACE_MS))
    }

    private fun ScreenContext.scan(scope: TrackingScope, now: Long) {
        val stacks = ScanStacks(baseline.initialized)
        val currentInventory = collectInventory(stacks, includeCursor)
        stacks.materialPage = stashOpen && screenTitle?.contains("Material Stash", ignoreCase = true) == true
        val currentContainer = collectContainer(stacks, screen)

        if (leavingSackGui) lastSackScreenClosedMs = now
        if (screenOpen && !stashOpen) lastClosedWasStash = false
        if (screenChanged && !screenOpen) lastScreenClosedMs = now
        wasInSackGui = inSackGui
        lastScreen = screen

        // Advance first so a failing scan cannot book the same difference twice.
        val (previousInv, previousContainer) =
            baseline.advance(InventorySnapshot(currentInventory, currentContainer)) ?: return

        if (forgeMainOpen && !screenChanged) {
            for ((key, count) in previousContainer) {
                val removed = count - (currentContainer[key] ?: 0)
                if (removed > 0) settlement.reconciliation.deliveries.confirmRemovedClaims(key, removed, now)
            }
        }
        if (screenChanged && bazaarOpen) settlement.beginBazaar(now)
        if (!bazaarOpen && !marketJustClosed && !bazaarInventory) settlement.endBazaar()
        if (screenChanged && (marketOpen || forgeOpen || excavatorOpen || conversionOpen)) settlement.invalidateStash()
        if (storage && !screenChanged) settlement.containers.unchangedScan(previousInv, currentInventory, currentContainer, now)
        settlement.containers.scan(if (storage) screenTitle ?: "container" else null, screenChanged, currentContainer, now)
        val removalVerdict = ScanRules.removalVerdict(
            screenKind,
            msSinceSackClosed = now - lastSackScreenClosedMs,
            handSackUsedRecently = now - lastHandSackUseMs < ScanRules.POST_SACK_DEPOSIT_MS,
            leavingSackGui = leavingSackGui,
        )

        // A compactor may update its inputs one inventory scan before the output.
        // Exclude deposits into this page and never treat an unexplained menu loss
        // as a general removal credit against a future same-key pickup.
        if (storage && removalVerdict == RemovalVerdict.IGNORE) {
            for ((key, count) in previousInv) {
                val lost = count - (currentInventory[key] ?: 0)
                if (lost <= 0 || !ItemTable.isCompactionParent(key)) continue
                val stored = if (screenChanged) 0 else
                    ((currentContainer[key] ?: 0) - (previousContainer[key] ?: 0)).coerceAtLeast(0)
                if (lost > stored) buffer.addRemoval(key, lost - stored, now, compactionOnly = true)
            }
        }
        // Observe transfers before rebuilding the baseline, including direct menu switches.
        if (removalVerdict == RemovalVerdict.DEPOSIT || (!menuOpen && (!screenToggled || forgeConsumptionClosing || forgeOpen || marketInventory))) {
            recordInventoryRemovals(
                previousInv, currentInventory, removalVerdict, screenTitle, leavingSackGui, now,
                cancelMenuGains = forgeOpen || forgeJustClosed || marketInventory,
                bazaarInventory = bazaarInventory,
                craftingInventory = craftingInventory,
            )
        }
        if (stashOpen) settlement.observeStash(currentContainer, now, screenChanged, stacks.measured,
            stacks.pageControl || stashPages.containsMatchIn(screenTitle.orEmpty()))
        if (stashScreen && !marketInventory && !forgeOpen && !excavatorOpen && !conversionOpen) {
            val target = if (skipPickup) null else pickupTarget(scope, now)
            // The stash menu and chat report the same move. Match its quantity exactly once.
            for ((key, total) in currentInventory) {
                val increase = total - (previousInv[key] ?: 0)
                if (increase > 0) {
                    settlement.reconciliation.journal.add(Kind.INVENTORY, key, increase.toLong(), detail = "stash")
                    settlement.queueInventory(key, increase, now, target, stashScreen = true, matchRemovals = true)
                }
            }
            return
        }
        if (screenToggled && !storage && !inSackGui && !leavingSackGui && screenOpen && !bazaarOpen && !forgeOpen) {
            val deliveryScreen = marketInventory || excavatorOpen || excavatorJustClosed || forgeOpen || stashOpen || forgeJustClosed
            if (!inSackGui && deliveryScreen) {
                for ((key, currentTotal) in currentInventory) {
                    val increase = currentTotal - (previousInv[key] ?: 0)
                    if (increase > 0) settlement.queueInventory(key, increase, now, null)
                }
            }
            return
        }
        if (conversionOpen || menuOpen) return

        for ((key, currentTotal) in currentInventory) {
            val previousTotal = previousInv[key] ?: 0
            if (currentTotal <= previousTotal) continue

            val pickupAmount = currentTotal - previousTotal
            settlement.reconciliation.journal.add(Kind.INVENTORY, key, pickupAmount.toLong(), detail = screenTitle)
            if (!storage && (inSackGui || leavingSackGui || (!screenOpen && now - lastSackScreenClosedMs in 0..600L))) {
                settlement.queueSackCandidate(key, pickupAmount, now, pickupTarget(scope, now))
                continue
            }

            val delayedForgeClaim = !screenOpen && forgeJustClosed && settlement.reconciliation.deliveries.hasInventoryReceipt(key, now)
            if (forgeOpen || excavatorOpen || stashOpen || delayedForgeClaim || marketInventory) {
                // The excavator delivers rewards straight to inventory or sacks. A slot
                // update can precede the reward chat; let it consume the eventual receipt.
                val unexplained = if (excavatorOpen || forgeOpen || delayedForgeClaim || bazaarInventory) pickupAmount
                    else buffer.takeCredit(key, pickupAmount, now, ::compactionRecipe)
                if (unexplained > 0) {
                    val canCredit = !excavatorOpen && !stashOpen && !skipPickup
                    val target = if (canCredit) pickupTarget(scope, now) else null
                    if (bazaarInventory && !delayedForgeClaim) {
                        val parent = compactionRecipe(key)?.first
                        val decrease = if (parent == null) 0 else (previousInv[parent] ?: 0) - (currentInventory[parent] ?: 0)
                        settlement.queueTransaction(key, unexplained, now, target, true, decrease)
                    } else settlement.queueTransaction(key, unexplained, now, target, false)
                }
                continue
            }

            if (screenOpen && !storage && ActivityBucket.current == Activity.MINING) continue
            val parent = compactionRecipe(key)?.first
            val decrease = if (parent == null) 0 else (previousInv[parent] ?: 0) - (currentInventory[parent] ?: 0)
            onItemPickedUp(key, pickupAmount, now, decrease)
        }

    }

    private fun recordInventoryRemovals(
        previousInventory: Map<String, Int>,
        currentInventory: Map<String, Int>,
        verdict: RemovalVerdict,
        screenTitle: String?,
        leavingSackGui: Boolean,
        now: Long,
        cancelMenuGains: Boolean,
        bazaarInventory: Boolean = false,
        craftingInventory: Boolean = false,
    ) {
        val scope = TrackingEnvironment.captureScope ?: return
        val settlement = PickupSettlement.session(scope)
        val nonLootDeliveries = settlement.reconciliation.deliveries
        for ((key, previousTotal) in previousInventory) {
            val removed = previousTotal - (currentInventory[key] ?: 0)
            if (removed <= 0) continue
            if (bazaarInventory) reconciliation(scope).noteMarketRemoval(key, removed, now)
            if (craftingInventory) reconciliation(scope).noteInventoryCraftInput(key, removed, now)
            val deposited = verdict == RemovalVerdict.DEPOSIT
            if (deposited || (verdict == RemovalVerdict.IGNORE && cancelMenuGains)) {
                // Settle a delivery before its inventory gain is removed by a transfer or use.
                settlement.consumePendingDelivery(key, removed)
            }
            val removedBought = nonLootDeliveries.removeInventory(key, removed, transferredToSack = deposited)
            when (verdict) {
                RemovalVerdict.COST_AND_CREDIT -> {
                    if (removedBought > 0) {
                        val compacted = compactedInventoryInputs(key, previousInventory, currentInventory)
                        val possibleTransfer = removedBought - compacted
                        if (possibleTransfer > 0) {
                            nonLootDeliveries.recordSackTransfer(key, possibleTransfer.toInt(), now)
                            Debug.decision("[non-loot] possible sack transfer $key x$possibleTransfer")
                        }
                    }
                    buffer.addRemoval(key, removed, now)
                    if (CostLedger.isNucleusMaterial(key)) {
                        Debug.decision("[cost] saw $key -$removed -> checking cost")
                        CostLedger.onItemRemoved(key, removed)
                    }
                }
                RemovalVerdict.DEPOSIT -> {
                    reconciliation(scope).noteManualDeposit(key, removed, now)
                    val source = if (leavingSackGui) "leaving sack GUI" else screenTitle ?: "recent sack use or close"
                    Debug.decision("[dep] +$removed $key ($source)")
                }
                RemovalVerdict.IGNORE -> if (Debug.enabled) {
                    Debug.log("[menu] $key -$removed title=${screenTitle ?: "(none)"} consumed")
                }
            }
        }
    }

    private fun compactedInventoryInputs(
        key: String,
        previousInventory: Map<String, Int>,
        currentInventory: Map<String, Int>,
    ): Long {
        if (!ItemTable.isCompactionParent(key)) return 0L
        return currentInventory.entries.sumOf { (product, total) ->
            val gained = total - (previousInventory[product] ?: 0)
            val recipe = if (gained > 0) compactionRecipe(product) else null
            if (recipe?.first == key) gained.toLong() * recipe.second else 0L
        }
    }

    /**
     * Screens where the player turns items into other items. Matched by screen class first so the
     * client language does not matter, then by title for Hypixel's own menus.
     */
    private fun isCraftingTitle(title: String?): Boolean =
        title != null && (title.contains("craft", ignoreCase = true) || title.contains("合成") || title.contains("工作台"))

    private fun isConversionScreen(screen: Screen?, title: String?): Boolean {
        if (screen == null) return false
        if (screen is CraftingScreen || screen is AnvilScreen || screen is EnchantmentScreen ||
            screen is BrewingStandScreen || screen is FurnaceScreen
        ) {
            return true
        }

        if (title == null) return false
        return isCraftingTitle(title) || CONVERSION_SCREEN_NAMES.any { title.contains(it, ignoreCase = true) }
    }

    /** True for Hypixel's chat-style menus, whose contents never become inventory items. */
    private fun isMenuScreen(title: String?): Boolean {
        if (title == null) return false
        return MENU_SCREEN_NAMES.any { title.contains(it, ignoreCase = true) }
    }

    internal fun compactionRecipe(product: String) = ItemTable.compactionRecipe(product)

    private fun pickupTarget(scope: TrackingScope, at: Long): ActivityBucket.PickupTarget? =
        if (ActivityBucket.isForgeArea() || ActivityBucket.bucketForPickup() == null) null else ActivityBucket.pickupTargetAt(scope, at)

    private fun ScreenContext.onItemPickedUp(key: String, amount: Int, observedAt: Long, parentDecrease: Int = 0) {
        val scope = TrackingEnvironment.captureScope ?: return
        Debug.trace("[pick] +$amount $key (scan)")
        val target = if (skipPickup) null else pickupTarget(scope, observedAt)
        PickupSettlement.session(scope).queueInventory(key, amount, observedAt, target, matchRemovals = true, parentDecrease = parentDecrease)
    }

    private fun shouldSkipPickup(now: Long, chestName: String?, sack: Boolean): Boolean {

        if (chestName != null) {
            if (CommerceScreens.isAuctionTitle(chestName)) return true
            if (sack) return true
            if (chestName == "Pets" || chestName.contains("Hunting Box")) return true
        }

        if (now - lastAuctionGuiClosedMs < AUCTION_FILTER_MS) return true
        if (now - lastAuctionMessageMs < AUCTION_FILTER_MS) return true
        if (now - lastNpcMessageMs < NPC_FILTER_MS) return true
        if (now - lastTradeMs < TRADE_FILTER_MS) return true

        return false
    }

    private fun collectInventory(stacks: ScanStacks, includeCursor: Boolean): MutableMap<String, Int> {
        val result = mutableMapOf<String, Int>()
        val player = SkbMod.mc.player ?: return result

        for (i in 0..35) {
            stacks.add(result, player.inventory.getItem(i))
        }

        if (includeCursor) stacks.add(result, player.containerMenu.carried)

        return result
    }

    private fun collectContainer(stacks: ScanStacks, screen: Screen?): MutableMap<String, Int> {
        val result = mutableMapOf<String, Int>()
        val player = SkbMod.mc.player ?: return result
        val playerInventory = player.inventory

        for (slot in player.containerMenu.slots) {
            if (slot.container === playerInventory) continue
            stacks.add(result, slot.item)
        }

        // Equipping or unequipping armor from the inventory screen must not look like loot.
        if (screen is InventoryScreen) {
            stacks.add(result, player.getItemBySlot(EquipmentSlot.HEAD))
            stacks.add(result, player.getItemBySlot(EquipmentSlot.CHEST))
            stacks.add(result, player.getItemBySlot(EquipmentSlot.LEGS))
            stacks.add(result, player.getItemBySlot(EquipmentSlot.FEET))
            stacks.add(result, player.getItemBySlot(EquipmentSlot.OFFHAND))
        }

        return result
    }

    private val stashPages = Regex("""\d+\s*/\s*(?:[2-9]|\d{2,})\b""")
    private val stashQuantity = Regex("""(?:Amount|Quantity|Stored|In Stash):\s*([\d,]+)""", RegexOption.IGNORE_CASE)

    private class ScanStacks(private val learnColors: Boolean) {
        var materialPage = false
        var pageControl = false
        var measured: MutableSet<String>? = null
        private val resolved = java.util.IdentityHashMap<ItemStack, ItemTable.Entry?>()

        fun add(result: MutableMap<String, Int>, stack: ItemStack) {
            if (stack.isEmpty) return
            if (!resolved.containsKey(stack)) resolved[stack] = getEntryFromStack(stack, learnColors)
            val entry = resolved[stack] ?: run {
                if (materialPage && stack.hoverName.getUnformattedString() in listOf("Next Page", "Previous Page")) pageControl = true
                return
            }
            val count = if (materialPage) ItemUtils.getUnformattedLoreLines(stack).firstNotNullOfOrNull {
                stashQuantity.matchEntire(it.trim())?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull()?.takeIf { n -> n > 0 }
            }?.also {
                if (measured == null) measured = mutableSetOf()
                measured?.add(entry.key)
            } ?: stack.count else stack.count
            result[entry.key] = (result[entry.key] ?: 0) + count
        }
    }

    private fun getEntryFromStack(stack: ItemStack, learnColors: Boolean = true): ItemTable.Entry? {
        if (stack.isEmpty) return null

        val hoverName = stack.hoverName
        val plainName = hoverName.getUnformattedString()
        val cleanName = ItemUtils.getCleanItemName(plainName)
        if (cleanName.isBlank()) return null
        ItemTable.get(cleanName)?.let { entry ->
            // Quantum and The One share a visible name; their IDs identify the bundles.
            val resolved = if (entry.key == "ENCHANTED_BOOK_BUNDLE_QUANTUM") {
                ItemUtils.readSkyblockItemData(stack)?.id?.let(ItemTable::getByKey) ?: entry
            } else entry
            if (learnColors) ItemColors.learn(resolved, stack)
            return resolved
        }

        var name = cleanName
        val amount = plainName.lastIndexOf(" x")
        if (amount >= 0 && amount + 2 < plainName.length &&
            (amount + 2 until plainName.length).all { plainName[it].isDigit() }
        ) {
            name = ItemUtils.getCleanItemName(hoverName.getFormattedString())
        }

        val isPet = name.startsWith("[Lvl ")
        val petData = if (isPet) ItemUtils.readSkyblockItemData(stack) else null
        if (name == "Enchanted Book") {
            val bookName = ItemUtils.getEnchantedBookName(stack)
            if (!bookName.isNullOrBlank()) name += " ($bookName)"
        } else if (isPet) {
            val tier = getPetTier(petData?.petInfo)
            if (tier != null) name += " (${tier.uppercase()})"
        }

        val byName = if (name != cleanName) ItemTable.get(name) else null
        if (byName != null) {
            if (learnColors) ItemColors.learn(byName, stack)
            return byName
        }

        // Some items display under a name the table does not know (essences are the reason this
        // exists) while carrying a custom data id that IS the price key. Try that before giving up,
        // and remember what we saw so a miss is diagnosable instead of silent.
        val customId = if (isPet) petData?.id else ItemUtils.readSkyblockItemData(stack)?.id
        val byId = customId?.let { ItemTable.getByKey(it) }
        if (byId != null) {
            if (learnColors) ItemColors.learn(byId, stack)
            return byId
        }

        if (unseenNames.add(name) && unseenLogged < UNSEEN_LOG_LIMIT &&
            GuiUtils.getCurrentChestName() == null
        ) {
            unseenLogged++
            Debug.decision("[scan] unknown item '$name' id=${customId ?: "-"}")
        }
        return null
    }

    private fun getPetTier(petInfo: String?): String? {
        if (petInfo == null) return null
        return try {
            JsonParser.parseString(petInfo).asJsonObject.get("tier")?.takeIf { it.isJsonPrimitive }?.asString
        } catch (e: Exception) {
            null
        }
    }

    private fun resetInventoryBaseline() {
        lastCraftClosedMs = 0L
        baseline.clear()
        lastClosedWasStash = false
        lastScreen = null
        bazaarSignActive = false
        inFlight.get(TrackingEnvironment.scope)?.apply {
            bazaar.clear()
            consumables.clear()
        }
        wasInSackGui = false
        lastSackScreenClosedMs = 0L
        lastHandSackUseMs = 0L
        isInventoryLoaded = false
        lastFingerprint = null
        fingerprintStableSince = null
    }

    /**
     * After a world change the inventory is rewritten slot by slot, which looks exactly
     * like a hundred pickups. Wait until the fingerprint has been identical for
     * [INVENTORY_STABLE_MS] before trusting any diff.
     */
    private fun updateInventoryLoadedState() {
        val fingerprint = inventoryFingerprint()
        val now = System.currentTimeMillis()

        if (fingerprint != lastFingerprint) {
            lastFingerprint = fingerprint
            fingerprintStableSince = now
            return
        }

        val stableSince = fingerprintStableSince ?: now.also { fingerprintStableSince = it }
        if (now - stableSince < INVENTORY_STABLE_MS) return

        isInventoryLoaded = true
    }

    private fun inventoryFingerprint(): String {
        val player = SkbMod.mc.player ?: return ""
        return (0..35).joinToString(";") { i ->
            val stack = player.inventory.getItem(i)
            if (stack.isEmpty) "" else "${stack.hoverName.getUnformattedString()}|${stack.count}"
        }
    }
}
