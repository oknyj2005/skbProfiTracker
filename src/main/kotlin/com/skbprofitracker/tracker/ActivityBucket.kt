package com.skbprofitracker.tracker

import com.skbprofitracker.SkbMod
import com.skbprofitracker.capture.CombatActions
import com.skbprofitracker.environment.TrackingEnvironment
import com.skbprofitracker.environment.TrackingScope
import com.skbprofitracker.environment.TrackingScopeChanged
import com.skbprofitracker.events.EventBus
import com.skbprofitracker.events.models.ClientTickEvent
import com.skbprofitracker.events.models.InteractActionType
import com.skbprofitracker.events.models.PlayerInteractEvent
import com.skbprofitracker.events.models.WorldChangedEvent
import com.skbprofitracker.events.publishers.FossilExcavation
import com.skbprofitracker.items.ItemTable
import com.skbprofitracker.price.PriceCache
import com.skbprofitracker.utils.Debug
import com.skbprofitracker.utils.ItemUtils
import com.skbprofitracker.utils.TabListAndScoreboardUtils
import com.skbprofitracker.utils.WorldUtils
import com.skbprofitracker.utils.getScreenCompat
import net.minecraft.world.item.ProjectileWeaponItem

enum class Activity {
    MINING,
    SLAYER,
    RIFT,
    ;

    val bucketKey: String get() = name.lowercase()
}

/**
 * Decides which activity is currently running and for how long it has been running.
 *
 * Only one bucket can be open at a time, and the region gate is the primary switch: a
 * Slayer quest started in a mining area stays in the mining bucket, which keeps the two
 * buckets from ever double counting the same drop.
 *
 * Slayer regions use the scoreboard zone (`⏣ Graveyard`). Sven also uses the tab-list
 * area to cover the Moonglade Marsh subzones and the expanded caves in The Park.
 *
 * Active seconds are driven by signals rather than wall clock, so standing in a lobby does
 * not inflate the denominator:
 * - a strong signal (block break, entity attack) opens the activity window,
 * - any signal past that point extends it,
 * - the window closes [SLAYER_GRACE_MS] / [MINING_GRACE_MS] / [RIFT_GRACE_MS] after the
 *   last signal, whichever activity is running.
 *
 * When a bucket closes, attribution keeps running for [TAIL_MS] so a drop that lands right
 * after the last block still belongs to the activity that produced it.
 */
object ActivityBucket {
    /**
     * How long a bucket keeps counting after the last signal, per activity.
     *
     * Feesh uses a flat 180s because fishing is mostly waiting: between two catches there can
     * be a minute of nothing, and cutting that out would make the hourly number jump around.
     * Slayer and Rift have no such dead time (you are attacking or being attacked the whole
     * time), so they get a much shorter window; mining sits in between because walking to the
     * next vein is normal.
     */
    private const val SLAYER_GRACE_MS = 60_000L
    private const val MINING_GRACE_MS = 60_000L
    private const val RIFT_GRACE_MS = 60_000L
    private const val TAIL_MS = 15_000L
    private const val SECOND_MS = 1_000L

    /** Mining sub-types, mirroring the slayer split: plain mining, nucleus runs, corpse runs. */
    const val MINING_NORMAL = "Mining"
    const val MINING_NUCLEUS = "Nucleus"
    const val MINING_CORPSE = "Corpse"
    private val MINING_TYPES = listOf(MINING_NORMAL, MINING_NUCLEUS, MINING_CORPSE)

    /** Corpse loot arrives right after `XXX CORPSE LOOT!`, a short window is enough. */
    private const val CORPSE_LOOT_WINDOW_MS = 15_000L

    /**
     * A nucleus run spans several structures: keys and goblin eggs are consumed to obtain the
     * crystals, then the crystals are placed one by one. The reward only comes at the end, so
     * the window has to be generous.
     */
    private const val NUCLEUS_WINDOW_MS = 60_000L

    /**
     * The SkyBlock sidebar renders the quest as a title line and puts the boss on the line
     * below, so the separator is usually a line break rather than a colon. Matching the bare
     * prefix covers both layouts.
     */
    private const val SLAYER_QUEST_PREFIX = "Slayer Quest"

    /** SkyHanni uses this exact sidebar line to detect that the slayer boss has spawned. */
    private const val BOSS_FIGHT_LINE = "Slay the boss!"

    /**
     * Hypixel keeps inventing new mineshaft names ("Glacite Mineshafts", "Lapis Mineshaft", ...),
     * so mining is matched on keywords instead of an exact area list. Both the tab-list `Area:`
     * line and the sidebar zone line are checked, because a mineshaft can replace either one.
     */
    private val MINING_AREA_HINTS = listOf(
        "dwarven mines",
        "crystal hollows",
        "glacite",
        "mineshaft",
    )

    private fun isMiningArea(name: String?): Boolean {
        if (name.isNullOrBlank()) return false
        val normalized = name.lowercase()
        return MINING_AREA_HINTS.any { normalized.contains(it) }
    }

    private val RIFT_WORLDS = setOf(
        "The Rift",
        "Rift Dimension",
    )

    private val RIFT_ZONES = setOf(
        "Stillgore Chateau",
        "Stillgore Château",
    )

    private class PendingTransfer(val scope: TrackingScope, val transfer: GlaciteTravel.Transfer)
    private var pendingGlaciteTransfer: PendingTransfer? = null
    private var wasInHollows = false

    private val gate = CrystalHollowsGate(
        autoResumeSignals = AUTO_RESUME_SIGNALS,
        autoResumeWindowMs = AUTO_RESUME_WINDOW_MS,
    )

    /** Manual pause stops the timer and the ledger, as opposed to the automatic grace. */
    var isPaused: Boolean
        get() = gate.isPaused
        set(value) {
            if (value) pendingGlaciteTransfer = null
            gate.setGlobalPaused(value)
            if (value) lastAttackMs = 0L
            recordBucket(System.currentTimeMillis())
        }

    val hollowsMiningActive: Boolean get() = gate.hollowsMiningActive

    fun applyNucleusTimingPreference() {
        if (TrackingEnvironment.captureScope == null || !isCrystalHollowsArea() || isPaused) return
        gate.setHollowsMiningActive(BucketLedger.nucleusTiming)
        recordBucket(System.currentTimeMillis())
    }

    private const val TELEPORT_SQR = 64.0 * 64.0
    private var lastPosX = 0.0
    private var lastPosY = 0.0
    private var lastPosZ = 0.0
    private var hasPos = false

    private const val AUTO_RESUME_SIGNALS = 10
    private const val AUTO_RESUME_WINDOW_MS = 10_000L

    var current: Activity? = null
        private set

    var world: String = ""
        private set

    var zone: String = ""
        private set

    /** Last time the player actually swung at or damaged a mob; purse gains are gated on it. */
    private var lastAttackMs = 0L
    private val lastSignalMs: Long get() = gate.lastSignalMs

    internal data class PickupTarget(val activity: Activity, val slice: String?, val scope: TrackingScope)


    /** Hypixel batches sack changes for up to a minute, so credits are attributed to the
     * bucket that was running when the covered window started. */
    private val bucketHistory = PickupHistory<PickupTarget>()
    private var closedAtMs = 0L
    private var lastCountMs = 0L
    private var lastStateSignature = ""
    /** Which action last started the clock; printed on every state change so a surprise
     *  start can be traced back without enabling verbose logging first. */
    private val lastSignalSource: String get() = gate.lastSignalSource
    private val hasStrongSignal: Boolean get() = gate.hasStrongSignal
    private var slayerQuest: SlayerType? = null

    /** The type fought most recently, kept after the quest line disappears so the completion
     * message that ends a boss can still be attributed to the right bucket. */
    private var lastSlayerTypeName: String? = null

    /** The slayer type being fought right now ("Inferno Demonlord", "Revenant Horror", ...), or null. */
    val slayerTypeName: String?
        get() = slayerQuest?.questName

    internal val slayerPickupSlice: String?
        get() = lastSlayerTypeName.takeIf { current == Activity.SLAYER }

    internal val slayerConsumableSlice: String?
        get() = slayerPickupSlice?.takeIf { slice ->
            SlayerType.entries.any { it.questName == slice && it.matchesLocation(world, zone) }
        }

    /** Every slayer type the mod knows about, so the chat menu can list them before any data exists. */
    val slayerTypeNames: List<String>
        get() = SlayerType.entries.map { it.questName }

    private var bossFight: Boolean = false

    /** Every mining slice the mod knows about, so the chat menu can list them before any data exists. */
    val miningTypeNames: List<String>
        get() = MINING_TYPES

    fun init() {
        EventBus.subscribeCapture(ClientTickEvent::class, ::onTick)
        EventBus.subscribeCapture(PlayerInteractEvent::class, ::onWeaponUse)
        EventBus.subscribe(WorldChangedEvent::class) { onWorldChanged() }
        EventBus.subscribe(TrackingScopeChanged::class) {
            pendingGlaciteTransfer = null
            bucketHistory.clear()
            resetWorldState()
            gate.setGlobalPaused(false)
            lastCountMs = 0L
            lastStateSignature = ""
            LootLog.clear()
        }
    }

    /** One boss died. Printed as `SLAYER QUEST COMPLETE!` by the server. */
    fun onBossSlain() {
        if (isPaused || current != Activity.SLAYER) return
        BucketLedger.addBossKill(lastSlayerTypeName)
    }

    fun onMiningContact(position: Long) {
        if (current != Activity.MINING || SkbMod.mc.getScreenCompat() != null || !TrackingEnvironment.checkCapture()) return
        val inHollows = isCrystalHollowsArea()
        if (inHollows && !hollowsMiningActive) return
        val now = System.currentTimeMillis()
        val wasPaused = isPaused
        val previousSignalMs = lastSignalMs
        val outcome = gate.onMiningContact(position, now, graceMs(Activity.MINING), inHollows)
        logStrongSignalOutcome(outcome, wasPaused, previousSignalMs, "mining", now)
    }

    fun onAttack() = onCombatAction("attack")

    private fun onWeaponUse(event: PlayerInteractEvent) {
        val block = event.actionType == InteractActionType.USE_BLOCK
        if (current == null || (!block && event.actionType != InteractActionType.USE_ITEM)) return
        val player = SkbMod.mc.player ?: return
        val stack = if (event.isMainHand) player.mainHandItem else player.offhandItem
        if (CombatActions.isWeaponUse(ItemUtils.readSkyblockItemData(stack)?.id, !block && stack.item is ProjectileWeaponItem)) {
            onCombatAction("weapon use")
        }
    }

    private fun onCombatAction(source: String) {
        if (SkbMod.mc.getScreenCompat() != null) return
        val activity = current ?: return
        if (!TrackingEnvironment.checkCapture()) return
        val inHollows = isCrystalHollowsArea()
        if (activity == Activity.MINING && inHollows && !hollowsMiningActive) return
        val now = System.currentTimeMillis()
        // A single use can try both hands in the same client tick.
        if (source == "weapon use" && now - lastAttackMs in 0 until 50L) return
        lastAttackMs = now
        if (activity != Activity.MINING) {
            val wasPaused = isPaused
            val previousSignalMs = lastSignalMs
            val outcome = gate.onStrongSignal(
                now = now,
                graceMs = graceMs(activity),
                source = source,
                isMining = false,
                inCrystalHollows = inHollows,
                slayerStarted = activity == Activity.SLAYER && slayerQuest != null,
            )
            logStrongSignalOutcome(outcome, wasPaused, previousSignalMs, source, now)
        }
    }

    private fun logStrongSignalOutcome(
        outcome: CrystalHollowsGate.SignalOutcome,
        wasPaused: Boolean,
        previousSignalMs: Long,
        source: String,
        now: Long,
    ) {
        if (outcome == CrystalHollowsGate.SignalOutcome.IGNORED || outcome == CrystalHollowsGate.SignalOutcome.PAUSED) return
        if (wasPaused && !isPaused) {
            if (Debug.enabled) Debug.log("[pause] auto-resumed after ${gate.recentStrongSignalCount} signals")
            recordBucket(now)
        }
        if (Debug.enabled && (previousSignalMs == 0L || now - previousSignalMs > 10_000L)) {
            Debug.log("[signal] strong after ${if (previousSignalMs == 0L) "never" else "${(now - previousSignalMs) / 1000}s"} from $source")
        }
        if (outcome == CrystalHollowsGate.SignalOutcome.ARMED) {
            Debug.log("[signal] armed by $source (one more to start)")
        }
    }

    /** A coordinate jump usually ends the active window. Base Camp travel keeps its remainder. */
    private fun checkTeleport(now: Long) {
        val player = SkbMod.mc.player ?: return
        val pos = player.position()
        if (!hasPos) {
            hasPos = true
            lastPosX = pos.x
            lastPosY = pos.y
            lastPosZ = pos.z
            return
        }
        val dx = pos.x - lastPosX
        val dy = pos.y - lastPosY
        val dz = pos.z - lastPosZ
        if (dx * dx + dy * dy + dz * dz > TELEPORT_SQR) {
            val keepMiningClock = isGlaciteMiningActive(now) &&
                GlaciteTravel.includes(world, zone) &&
                GlaciteTravel.includes(WorldUtils.getWorldName().orEmpty(), WorldUtils.getZoneName().orEmpty())
            if (hasStrongSignal && !keepMiningClock) Debug.log("[signal] reset (teleport)")
            clearSignals(keepMiningClock)
        }
        lastPosX = pos.x
        lastPosY = pos.y
        lastPosZ = pos.z
    }

    /** Pickups and taking damage: can extend a window but never open one. */
    fun onWeakSignal(activity: Activity, observedAt: Long = System.currentTimeMillis()) {
        val now = System.currentTimeMillis()
        if (current != activity) return
        gate.onWeakSignal(
            now = now,
            observedAt = observedAt,
            graceMs = graceMs(activity),
            isMining = activity == Activity.MINING,
            inCrystalHollows = isCrystalHollowsArea(),
        )
    }

    /** The bucket that was active at [whenMs], used to place delayed sack credits. */
    internal fun pickupTargetAt(scope: TrackingScope, whenMs: Long): PickupTarget? =
        pickupTargetForSettlement(scope, whenMs, allowClosing = false)

    internal fun pickupTargetForSettlement(scope: TrackingScope, whenMs: Long, allowClosing: Boolean): PickupTarget? {
        val allowed = if (allowClosing) TrackingEnvironment.canSettle(scope) else TrackingEnvironment.captureScope == scope
        if (!allowed || whenMs < TrackingEnvironment.confirmedAt) return null
        return bucketHistory.targetAt(scope, whenMs) {
            if (allowClosing) null else currentPickupTarget(scope)
        }
    }

    private fun currentPickupTarget(scope: TrackingScope): PickupTarget? {
        if (!isPickupAllowed()) return null
        val activity = current ?: return null
        val slice = if (activity == Activity.SLAYER) slayerPickupSlice else BucketLedger.liveType(activity)
        return PickupTarget(activity, slice, scope)
    }

    private fun recordBucket(now: Long) {
        val scope = TrackingEnvironment.captureScope ?: return
        bucketHistory.record(scope, currentPickupTarget(scope), now)
    }

    /** Whether ordinary loot/pickup/timing is allowed right now. */
    fun isPickupAllowed(): Boolean =
        TrackingEnvironment.captureScope != null && gate.isPickupAllowed(current == Activity.MINING, isCrystalHollowsArea())

    /** Whether mining chat loot blocks (Nucleus / Corpse) and their key costs may be booked. */
    fun canBookMiningSliceLoot(): Boolean =
        TrackingEnvironment.captureScope != null && gate.canBookMiningSliceLoot(current == Activity.MINING)

    /** Whether the HUD and status line should treat the active tracker as paused. */
    fun isMiningPausedInUi(): Boolean =
        gate.isPausedInUi(current == Activity.MINING, isCrystalHollowsArea())

    /** Toggles Crystal Hollows mining when in CH, or global pause everywhere else. */
    fun togglePause(): Boolean {
        if (TrackingEnvironment.refresh() == null) return false
        val inHollows = isCrystalHollowsArea()
        val started = gate.togglePause(inHollows)
        if (!started) {
            if (!inHollows) pendingGlaciteTransfer = null
            lastAttackMs = 0L
        }
        recordBucket(System.currentTimeMillis())
        return started
    }

    /** Idempotently starts/resumes tracking for `/skbprofit start` and `/skbprofit resume`. */
    fun startOrResume() {
        if (TrackingEnvironment.refresh() == null) return
        gate.startOrResume(isCrystalHollowsArea())
        recordBucket(System.currentTimeMillis())
    }

    /** The bucket a drop belongs to at this very moment, or null when tracking is paused or gated off. */
    fun bucketForPickup(): Activity? =
        if (!isPickupAllowed()) null else current

    fun isCounting(now: Long = System.currentTimeMillis()): Boolean {
        if (TrackingEnvironment.captureScope == null) return false
        val activity = current ?: return false
        return gate.isCounting(
            now = now,
            graceMs = graceMs(activity),
            isMining = activity == Activity.MINING,
            inCrystalHollows = isCrystalHollowsArea(),
            excavatorOpen = activity == Activity.MINING && FossilExcavation.isOpen(),
        )
    }

    private fun hasActiveSignal(activity: Activity, now: Long): Boolean =
        gate.hasActiveSignal(now, graceMs(activity))

    fun isCountingFor(activity: Activity, filter: String): Boolean {
        if (current != activity || !isCounting()) return false
        return filter == BucketLedger.ALL || filter == timingSlice(activity)
    }

    private fun onTick(event: ClientTickEvent) {
        val now = System.currentTimeMillis()

        checkTeleport(now)
        refreshRegion(event.scoreboardLines)
        val inHollows = isCrystalHollowsArea()
        if (inHollows && !wasInHollows && BucketLedger.nucleusTiming && !isPaused) {
            gate.setHollowsMiningActive(true)
        }
        wasInHollows = inHollows
        updateCurrent(now)
        resumeGlaciteTransfer(now)
        recordBucket(now)
        if (!isPaused && current == Activity.SLAYER) {
            val scope = TrackingEnvironment.captureScope
            val slice = slayerConsumableSlice?.takeIf { it == slayerTypeName }
            if (scope != null && slice != null) CostLedger.settleSlayerConsumables(scope, slice, now)
        }

        // A boss fight is one continuous stretch of work even when no sword swing lands for a
        // while: dodging a phase, waiting out a damage window, or chasing the boss across the
        // arena can leave gaps well past a minute. The sidebar only shows "Slay the boss!"
        // while a boss is actually alive, so holding the window open here cannot keep a dead
        // session alive - and a boss that is ignored despawns or kills the player, which ends
        // the line on its own.
        if (!isPaused && isTrackedBossFight(current)) {
            gate.onBossFight(now)
        }

        val signature = "${current?.name}|${isCounting(now)}|$isPaused|$hollowsMiningActive"
        if (signature != lastStateSignature) {
            lastStateSignature = signature
            Debug.decision(
                "[state] $signature world=$world zone=$zone signal=$lastSignalSource " +
                    "elapsed=${current?.let { BucketLedger.timingSeconds(it, timingSlice(it)) } ?: 0}",
            )
        }

        if (now - lastCountMs >= SECOND_MS) {
            lastCountMs = now
            countSecond(now)
        }
    }

    private fun onWorldChanged() {
        val now = System.currentTimeMillis()
        val scope = TrackingEnvironment.scope
        val origin = GlaciteTravel.region(world)
        if (scope != null && origin != null && isGlaciteMiningActive(now)) {
            pendingGlaciteTransfer = PendingTransfer(scope, GlaciteTravel.Transfer(
                origin,
                now,
                maxOf(lastCountMs, now - SECOND_MS),
                lastSignalMs,
                lastSignalSource,
                MINING_GRACE_MS,
            ))
        }
        resetWorldState()
    }

    private fun isGlaciteMiningActive(now: Long): Boolean =
        current == Activity.MINING && gate.isPickupAllowed(true, isCrystalHollowsArea()) &&
            hasActiveSignal(Activity.MINING, now) && !FossilExcavation.isOpen()

    internal fun onMiningReset(scope: TrackingScope) {
        if (pendingGlaciteTransfer?.scope == scope) pendingGlaciteTransfer = null
    }

    private fun resumeGlaciteTransfer(now: Long) {
        val pending = pendingGlaciteTransfer ?: return
        if (TrackingEnvironment.captureScope != pending.scope) {
            pendingGlaciteTransfer = null
            return
        }
        val transfer = pending.transfer
        if (isGlaciteMiningActive(now)) {
            pendingGlaciteTransfer = null
            return
        }
        when (transfer.arrival(world, zone, now)) {
            GlaciteTravel.Arrival.WAITING -> return
            GlaciteTravel.Arrival.CANCELLED -> {
                pendingGlaciteTransfer = null
                return
            }
            GlaciteTravel.Arrival.CONFIRMED -> if (current != Activity.MINING) return
        }

        pendingGlaciteTransfer = null
        val seconds = transfer.secondsToCredit(now)
        BucketLedger.addElapsed(pending.scope, Activity.MINING, MINING_NORMAL, seconds, transfer.countedThroughMs)
        if (now - transfer.signalAtMs <= MINING_GRACE_MS) {
            gate.restoreMiningSignal(transfer.signalAtMs, transfer.signalSource)
            lastCountMs = transfer.countedThroughMs + seconds * SECOND_MS
        }
        Debug.log("[signal] Glacite transfer to $world (credited ${seconds}s)")
    }

    private fun resetWorldState() {
        current = null
        world = ""
        zone = ""
        closedAtMs = 0L
        slayerQuest = null
        lastSlayerTypeName = null
        bossFight = false
        hasPos = false
        lastAttackMs = 0L
        lastTreasureChestMs = 0L
        lastFishingMs = 0L
        bobberSinceMs = 0L
        wasInHollows = false
        gate.onWorldReset()
    }

    private fun clearSignals(keepMiningClock: Boolean = false) {
        lastAttackMs = 0L
        gate.clearSignals(keepMiningClock)
    }

    private fun refreshRegion(lines: List<String>) {
        world = WorldUtils.getWorldName().orEmpty()
        zone = WorldUtils.getZoneName().orEmpty()
        slayerQuest = readSlayerQuest(lines)
        bossFight = lines.any { it.trim() == BOSS_FIGHT_LINE }
    }

    private fun readSlayerQuest(lines: List<String>): SlayerType? {
        if (lines.none { isQuestLine(it) }) return null

        return SlayerType.entries.firstOrNull { type ->
            lines.any { it.contains(type.questName, ignoreCase = true) }
        }
    }

    /** `SLAYER QUEST COMPLETE!` also starts with the prefix once the case is normalised. */
    private fun isQuestLine(line: String): Boolean {
        val trimmed = line.trim()
        if (!trimmed.startsWith(SLAYER_QUEST_PREFIX, ignoreCase = true)) return false
        return !trimmed.contains("COMPLETE", ignoreCase = true)
    }

    fun isForgeArea(): Boolean = GlaciteTravel.isForgeArea(zone)

    internal fun isInRift(): Boolean =
        WorldUtils.getWorldName().orEmpty() in RIFT_WORLDS || WorldUtils.getZoneName().orEmpty() in RIFT_ZONES

    private fun resolveActivity(): Activity? {
        if (!WorldUtils.isInSkyblock()) return null
        if (world in RIFT_WORLDS || zone in RIFT_ZONES) return Activity.RIFT
        // A cast bobber means the player is fishing, and fishing has its own tracker (Feesh).
        // Its zones overlap ours (the Stronghold is both an Inferno area and a fishing spot), so
        // standing there with a rod out would otherwise run two overlays over the same loot and
        // book every fish as slayer profit.
        if (isFishing()) return null
        if (isForgeArea() || (pendingGlaciteTransfer != null && GlaciteTravel.isDwarvenZonePending(world, zone))) return null
        if (isMiningArea(world) || isMiningArea(zone)) return Activity.MINING
        if (slayerQuest?.matchesLocation(world, zone) == true) return Activity.SLAYER
        return null
    }

    /** Last time the player uncovered a treasure chest; chest loot lands right after. */
    private var lastTreasureChestMs = 0L
    private const val TREASURE_CHEST_WINDOW_MS = 8_000L

    /** Called from the chat hook when the hollows announce a treasure chest. */
    fun onTreasureChestOpened() {
        lastTreasureChestMs = System.currentTimeMillis()
    }

    /** True if a treasure chest was uncovered moments ago (its loot is still arriving). */
    fun treasureChestRecently(): Boolean =
        System.currentTimeMillis() - lastTreasureChestMs <= TREASURE_CHEST_WINDOW_MS

    /** True inside the crystal hollows, including the nucleus and its mineshafts. */
    fun isCrystalHollowsArea(): Boolean {
        val world = WorldUtils.getWorldName()?.lowercase() ?: ""
        val zone = WorldUtils.getZoneName()?.lowercase() ?: ""
        return listOf(world, zone).any { it.contains("crystal hollows") || it.contains("crystal nucleus") }
    }

    /** True while the local player has a bobber in the water. */
    /**
     * Fishing suppresses every bucket because Feesh already tracks it. Holding a rod is not enough:
     * mining and slayer players keep one in hand to swap pets with a quick cast, so only a bobber
     * that actually sits in the water for a while counts. Once real fishing is detected the
     * suppression sticks for a few seconds so the panel does not blink between casts.
     */
    private var bobberSinceMs = 0L
    private var lastFishingMs = 0L
    private const val FISHING_SETTLE_MS = 2_000L
    private const val FISHING_STICKY_MS = 8_000L

    private fun isFishing(now: Long = System.currentTimeMillis()): Boolean {
        val bobber = SkbMod.mc.player?.fishing
        if (bobber == null) {
            bobberSinceMs = 0L
        } else {
            if (bobberSinceMs == 0L) bobberSinceMs = now
            if (now - bobberSinceMs >= FISHING_SETTLE_MS) lastFishingMs = now
        }
        return now - lastFishingMs <= FISHING_STICKY_MS
    }

    private fun updateCurrent(now: Long) {
        val resolved = resolveActivity()

        // SkyHanni treats the "Slay the boss!" sidebar line as the start of a boss fight.
        // A boss only spawns after the player actually ground out the quest, so that line is
        // a strong enough signal to undo a manual pause.
        if (isPaused && isTrackedBossFight(resolved)) {
            isPaused = false
        }

        if (resolved != null) {
            if (current != resolved) clearSignals()
            current = resolved
            if (resolved == Activity.SLAYER) lastSlayerTypeName = slayerTypeName
            closedAtMs = now
            return
        }

        if (current == null) return
        if (isForgeArea() || now - closedAtMs > TAIL_MS) {
            current = null
            clearSignals()
        }
        // Else: inside the tail window, keep attributing to the closed bucket.
    }

    private fun isTrackedBossFight(activity: Activity?): Boolean =
        bossFight && (activity == Activity.SLAYER || (activity == Activity.RIFT && slayerQuest == SlayerType.RIFTSTALKER))

    private fun graceMs(activity: Activity): Long = when (activity) {
        Activity.MINING -> MINING_GRACE_MS
        Activity.SLAYER -> SLAYER_GRACE_MS
        Activity.RIFT -> RIFT_GRACE_MS
    }

    /** Mob-kill coins only arrive right after a swing, so a purse jump without one is a sale. */
    fun attackedRecently(windowMs: Long = 10_000L): Boolean =
        lastAttackMs != 0L && System.currentTimeMillis() - lastAttackMs <= windowMs

    private fun countSecond(now: Long) {
        val activity = current ?: return
        if (!isCounting(now)) return

        val scope = TrackingEnvironment.captureScope ?: return
        BucketLedger.addElapsed(scope, activity, timingSlice(activity), 1L)
    }

    private fun timingSlice(activity: Activity): String? =
        BucketLedger.liveType(activity)

    /**
     * Human readable state, used by `/skbprofit debug` to explain why a bucket did or did
     * not open without needing to read the client log.
     */
    fun debugLines(): List<String> {
        val signalAge = if (lastSignalMs == 0L) {
            "never"
        } else {
            "${(System.currentTimeMillis() - lastSignalMs) / 1000}s ago"
        }
        val state = when {
            isMiningPausedInUi() -> "paused"
            isCounting() -> "counting"
            else -> "idle"
        }

        return buildList {
            add("§8world§7=${world.ifEmpty { "-" }} §8zone§7=${zone.ifEmpty { "-" }} §8quest§7=${slayerQuest?.name ?: "-"}")
            add("§8bucket§7=${current?.bucketKey ?: "-"} §8state§7=$state §8signal§7=$signalAge")
            add(
                "§8mining§7=inventory " +
                    "§8corpse§7=chat " +
                    "§8nucleus§7=chat"
            )
            add(
                "§8resolve§7=${resolveActivity()?.bucketKey ?: "-"} " +
                    "§8zoneHit§7=${slayerQuest?.matchesLocation(world, zone) ?: false} " +
                    "§8worldHit§7=${isMiningArea(world)} "
            )
            add("§8bazaar§7=${ageSeconds(PriceCache.lastBazaarUpdateMs)}s §8lbin§7=${ageSeconds(PriceCache.lastAuctionUpdateMs)}s §8items§7=${ItemTable.size}")
            TabListAndScoreboardUtils.getUnformattedScoreboardLines()
                .filter { it.contains("Slayer") || it.contains("⏣") }
                .forEach { add("§8side§7=§f${it.trim()}") }
        }
    }

    private fun ageSeconds(timestampMs: Long): Long =
        if (timestampMs == 0L) -1L else (System.currentTimeMillis() - timestampMs) / 1000

}
