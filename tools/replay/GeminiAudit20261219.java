import com.skbprofitracker.capture.PickupJournal;
import com.skbprofitracker.environment.ConnectionEnvironment;
import com.skbprofitracker.environment.Environment;
import com.skbprofitracker.environment.TrackingEnvironment;
import com.skbprofitracker.environment.TrackingScope;
import com.skbprofitracker.environment.TrackingScopeClosing;
import com.skbprofitracker.events.EventBus;
import com.skbprofitracker.events.models.ChatEvent;
import com.skbprofitracker.events.models.GameClosedEvent;
import com.skbprofitracker.events.publishers.ChatLootBlock;
import com.skbprofitracker.events.publishers.CorpseLootPublisher;
import com.skbprofitracker.events.publishers.PickupSettlement;
import com.skbprofitracker.events.publishers.SacksItemPickupPublisher.SackBatch;
import com.skbprofitracker.events.publishers.SacksItemPickupPublisher.SackPickup;
import com.skbprofitracker.items.ItemTable;
import com.skbprofitracker.tracker.Activity;
import com.skbprofitracker.tracker.ActivityBucket;
import com.skbprofitracker.tracker.BucketLedger;
import com.skbprofitracker.tracker.PickupHistory;
import com.skbprofitracker.tracker.TrackerViewMode;
import com.skbprofitracker.tracker.TrackerViewTarget;
import com.skbprofitracker.utils.WorldUtils;
import com.skbprofitracker.utils.data.BucketData;
import com.skbprofitracker.utils.data.PersistentDataManager;
import com.skbprofitracker.utils.data.SkbData;
import net.minecraft.network.chat.Component;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.skbprofitracker.utils.GuiUtils.*;

/**
 * Controlled-clock regression replay for Gemini Audit 2026-12-19 (#1, #2, #3).
 * Uses real production classes with isolated in-memory ledgers and controllable clock.
 */
public class GeminiAudit20261219 extends Recheck {
    private static final String T = "TUNGSTEN";
    private static final String E = "ENCHANTED_TUNGSTEN";
    private static final String ALL_MAT = "You picked up all items from your material stash!";
    private static final String OVERFLOW_MAT = "One or more items didn't fit in your inventory and were added to your material stash!";
    private static final String FROM_T = "From stash: Tungsten";

    private static int checks;
    private static int mismatches;

    private static void expectPair(String label, long gotSession, long gotTotal, long wantSession, long wantTotal) {
        checks++;
        boolean ok = gotSession == wantSession && gotTotal == wantTotal;
        if (!ok) mismatches++;
        System.out.printf("AUDIT261219 %s | %s | got=%d/%d want=%d/%d%n",
            ok ? "PASS" : "FAIL", label, gotSession, gotTotal, wantSession, wantTotal);
    }

    private static void expectItem(String label, BucketData target, String itemKey, long wantSession, long wantTotal) {
        long sQty = target.getSessionItems().getOrDefault(itemKey, 0L);
        long tQty = target.getTotalItems().getOrDefault(itemKey, 0L);
        expectPair(label, sQty, tQty, wantSession, wantTotal);
    }

    private static void expectCost(String label, BucketData target, String costKey, long wantSession, long wantTotal) {
        long sQty = target.getSessionCosts().getOrDefault(costKey, 0L);
        long tQty = target.getTotalCosts().getOrDefault(costKey, 0L);
        expectPair(label, sQty, tQty, wantSession, wantTotal);
    }

    private static void setReady(boolean value) throws Exception {
        GameplayAudit.set(TrackingEnvironment.class, "readyForCapture", value);
    }

    @SuppressWarnings("unchecked")
    private static ConnectionEnvironment<Object> envState() throws Exception {
        return (ConnectionEnvironment<Object>) SackForgeReview.field(TrackingEnvironment.class, "state").get(null);
    }

    @SuppressWarnings("unchecked")
    private static TrackingScope switchToAlpha(long now) throws Exception {
        var state = envState();
        Object conn = new Object();
        state.connect(conn, "alpha.hypixel.net", now - 30_000L);
        setReady(true);
        TrackingScope alphaScope = Objects.requireNonNull(TrackingEnvironment.INSTANCE.getCaptureScope());
        var h = (PickupHistory<ActivityBucket.PickupTarget>) SackForgeReview.field(ActivityBucket.class, "bucketHistory").get(null);
        h.record(alphaScope, new ActivityBucket.PickupTarget(Activity.MINING, ActivityBucket.MINING_NORMAL, alphaScope), now - 20_000L);
        return alphaScope;
    }

    private static void resetView(String slice, TrackerViewMode mode) {
        if (!BucketLedger.INSTANCE.reset(new TrackerViewTarget(Activity.MINING, slice, mode, scope))) {
            throw new AssertionError("reset failed for " + slice + " / " + mode);
        }
    }

    private static void sackBatch(List<SackPickup> added, List<SackPickup> removed, long windowMs) throws Exception {
        s.queueSack(new SackBatch(added, removed, windowMs, time, scope, 1L));
        stay(1000);
    }

    private static SackPickup pickupOf(String name, int amount) {
        return new SackPickup(name, amount, "Mining Sack");
    }

    // ---- #1: MAIN world change / disconnect with captureScope temporarily cleared ----
    private static void audit1CaptureScope() throws Exception {
        // 1a. Eligible (>600ms) inventory gain on MAIN, sidebar cleared (readyForCapture=false) before WorldChangedEvent.
        start(M);
        scan(200, 4, 0);
        time += 650; // 650ms >= INVENTORY_WAIT_MS (600ms), gain still in engine.inventory
        setReady(false);
        s.onWorldChanged(time);
        expectItem("#1a world change after readyForCapture=false settles eligible gain", bucket, M, 4, 4);

        // Adjacent real income after returning to confirmed SkyBlock world.
        setReady(true);
        SackForgeReview.method(pub, "resetInventoryBaseline").invoke(inv);
        GameplayAudit.set(pub, "isInventoryLoaded", true);
        UpgradeQA.scan(0, 4, 0);
        scan(200, 7, 0);
        stay(1000);
        expectItem("#1a-adjacent real income after world change", bucket, M, 7, 7);

        // 1b. Corpse loot block open when readyForCapture=false before WorldChangedEvent.
        start(M);
        Method corpseChat = SackForgeReview.method(CorpseLootPublisher.class, "init$lambda$1", ChatEvent.class);
        ChatLootBlock corpseBlock = (ChatLootBlock) SackForgeReview.field(CorpseLootPublisher.class, "block").get(null);
        corpseBlock.clear();
        GameplayAudit.set(CorpseLootPublisher.class, "pendingType", null);
        GameplayAudit.set(CorpseLootPublisher.class, "pendingStartMs", 0L);
        GameplayAudit.set(CorpseLootPublisher.class, "lastKeySavedMs", 0L);
        String header = "  UMBER CORPSE LOOT!";
        corpseChat.invoke(null, new ChatEvent(Component.literal(header), header));
        String line = "    Flawed Opal Gemstone x2";
        corpseChat.invoke(null, new ChatEvent(Component.literal(line), line));
        setReady(false);
        corpseBlock.onWorldChanged();
        GameplayAudit.set(CorpseLootPublisher.class, "pendingType", null);
        GameplayAudit.set(CorpseLootPublisher.class, "pendingStartMs", 0L);
        GameplayAudit.set(CorpseLootPublisher.class, "lastKeySavedMs", 0L);
        BucketData corpseBucket = GameplayAudit.mining(ActivityBucket.MINING_CORPSE);
        expectCost("#1b corpse key cost booked when world changes with readyForCapture=false", corpseBucket, "UMBER_KEY", 1, 1);

        // 1c. Disconnect (TrackingScopeClosing) and GameClosedEvent after readyForCapture=false.
        // Note: PickupSettlement.registerFinalSettlement() uses real System.currentTimeMillis(), so place
        // the captured gain 2300ms before wall-clock now (>= 600ms wait) to exercise the real EventBus hooks.
        for (boolean useClosingEvent : new boolean[]{true, false}) {
            start(M);
            time = System.currentTimeMillis() - 2500;
            scan(200, 4, 0);
            setReady(false);
            if (useClosingEvent) EventBus.INSTANCE.publish(new TrackingScopeClosing(scope));
            else EventBus.INSTANCE.publish(new GameClosedEvent());
            expectItem("#1c close eligible inventory closingEvent=" + useClosingEvent, bucket, M, 4, 4);
            // Idempotency: second close must not double-book.
            s.finish(System.currentTimeMillis() + 500);
            expectItem("#1c-idempotent closingEvent=" + useClosingEvent, bucket, M, 4, 4);
        }

        // 1c-sack: Ready delayed Sack batch settles on close even if readyForCapture became false.
        start(M);
        time = System.currentTimeMillis() - 2500;
        s.queueSack(new SackBatch(List.of(pickupOf("Enchanted Mithril", 6)), List.of(), 5000, time, scope, 1L));
        setReady(false);
        EventBus.INSTANCE.publish(new TrackingScopeClosing(scope));
        expectItem("#1c-sack ready delayed Sack settles on disconnect with readyForCapture=false", bucket, M, 6, 6);

        // 1c-mixed: Mixed delivery + legit gain (Bazaar 10 + Stash 5 + real 3 = 18) settles 3 on close with readyForCapture=false.
        start(M);
        chat(buy + "!");
        scan(200, 18, 0);
        chat(stash);
        chat(take);
        setReady(false);
        EventBus.INSTANCE.publish(new TrackingScopeClosing(scope));
        expectItem("#1c-mixed delivery + real 3 settles on close with readyForCapture=false", bucket, M, 3, 3);

        // 1d. Control: Unconfirmed (<600ms) gain MUST NOT be forced on world change or close.
        start(M);
        scan(200, 4, 0);
        time += 100; // < 600ms
        setReady(false);
        s.onWorldChanged(time);
        expectItem("#1d-control unconfirmed <600ms not forced on world change", bucket, M, 0, 0);
        boolean flagged = s.getReconciliation().getJournal().reviewSummary().stream()
            .anyMatch(p -> p.getFirst() == PickupJournal.ReviewReason.TRANSFER);
        expectPair("#1d-control unconfirmed flagged TRANSFER", flagged ? 1 : 0, 0, 1, 0);

        start(M);
        time = System.currentTimeMillis() - 200;
        scan(200, 4, 0); // gain.at ≈ wallClock (age ~0-10ms << 600ms)
        setReady(false);
        EventBus.INSTANCE.publish(new TrackingScopeClosing(scope));
        expectItem("#1d-control unconfirmed <600ms not forced on close", bucket, M, 0, 0);

        // 1e(i). Safety: CONFLICT environment MUST NOT settle anything.
        start(M);
        scan(200, 4, 0);
        time += 700;
        var state = envState();
        Object conn = state.getConnection();
        state.observeSidebar(conn, "SKYBLOCK", "alpha.hypixel.net", time);
        setReady(false);
        s.onWorldChanged(time);
        s.finish(time);
        expectItem("#1e-conflict never writes after CONFLICT", bucket, M, 0, 0);

        // 1e(ii). Cross-scope isolation: stale MAIN session closing after switching to ALPHA MUST NOT write.
        start(M);
        PickupSettlement.Session oldMainSession = s;
        BucketData mainBucket = bucket;
        scan(200, 4, 0);
        time += 700;
        SkbData alphaData = new SkbData();
        switchToAlpha(time);
        Field pdmData = SackForgeReview.field(PersistentDataManager.class, "data");
        pdmData.set(PersistentDataManager.INSTANCE, alphaData);
        setReady(false);
        oldMainSession.onWorldChanged(time);
        oldMainSession.finish(time);
        expectItem("#1e-cross-scope stale MAIN writes nothing to MAIN", mainBucket, M, 0, 0);
        expectItem("#1e-cross-scope stale MAIN writes nothing to ALPHA", alphaData.miningTypeBucket("Mining"), M, 0, 0);

        // 1e(iii). Safety: null activeData (damaged ledger) MUST NOT throw or write.
        start(M);
        scan(200, 4, 0);
        time += 700;
        pdmData.set(PersistentDataManager.INSTANCE, null);
        setReady(false);
        s.onWorldChanged(time);
        s.finish(time);
        expectItem("#1e-null-ledger no crash and no write", bucket, M, 0, 0);
        PersistentDataManager.INSTANCE.reset();

        // 1f. Session/Total independence when settling across world change with readyForCapture=false.
        start(M);
        scan(200, 4, 0);
        time += 200;
        resetView("Mining", TrackerViewMode.SESSION);
        time += 500; // 700ms since observation, observed before session reset, >= total reset
        setReady(false);
        s.onWorldChanged(time);
        expectItem("#1f session reset before world change keeps Total=4 Session=0", bucket, M, 0, 4);

        start(M);
        scan(200, 4, 0);
        time += 200;
        resetView("Mining", TrackerViewMode.TOTAL);
        time += 500;
        setReady(false);
        s.onWorldChanged(time);
        expectItem("#1f total reset before world change rejects both", bucket, M, 0, 0);

        // 1g. Forge split correctSplit during close with readyForCapture=false.
        // Keep Forge claim PENDING (close without slot removal) so provisional 2 settles first,
        // then the complementary +2 Sack batch triggers correctSplit during close.
        start(M);
        time = System.currentTimeMillis() - 7000;
        forge(4);
        close(0);
        scan(1000, 2, 0);
        stay(2400); // provisional 2 booked into ledger while claim remains PENDING
        expectItem("#1g-setup provisional Forge 2 booked", bucket, M, 2, 2);
        // Complementary +2 arrives via delayed Sack batch (received ~3600ms before wallClock -> due on close)
        s.queueSack(new SackBatch(List.of(pickupOf("Enchanted Mithril", 2)), List.of(), 5000, time, scope, 1L));
        setReady(false);
        EventBus.INSTANCE.publish(new TrackingScopeClosing(scope));
        expectItem("#1g forge split correctSplit reverses provisional 2 on close with readyForCapture=false", bucket, M, 0, 0);

        // 1g-control: Forge split MUST NOT reverse after CONFLICT.
        start(M);
        time = System.currentTimeMillis() - 7000;
        forge(4);
        close(0);
        scan(1000, 2, 0);
        stay(2400);
        s.queueSack(new SackBatch(List.of(pickupOf("Enchanted Mithril", 2)), List.of(), 5000, time, scope, 1L));
        var conflictState = envState();
        conflictState.observeSidebar(conflictState.getConnection(), "SKYBLOCK", "alpha.hypixel.net", time);
        setReady(false);
        s.finish(System.currentTimeMillis());
        expectItem("#1g-control forge split never reverses after CONFLICT", bucket, M, 2, 2);

        // 1g-session-reset: Forge split MUST NOT reverse a credit from an earlier Session revision
        // (behaves identically whether readyForCapture is true or false: old Total=2 is never reversed,
        // and the unconfirmed +2 Sack observed before Session reset only lands in Total -> 0/4).
        for (boolean ready : new boolean[]{true, false}) {
            start(M);
            time = System.currentTimeMillis() - 7000;
            forge(4);
            close(0);
            scan(1000, 2, 0);
            stay(2400);
            resetView("Mining", TrackerViewMode.SESSION);
            s.queueSack(new SackBatch(List.of(pickupOf("Enchanted Mithril", 2)), List.of(), 5000, time, scope, 1L));
            setReady(ready);
            EventBus.INSTANCE.publish(new TrackingScopeClosing(scope));
            expectItem("#1g-session-reset ready=" + ready + " never reverses prior Session credit", bucket, M, 0, 4);
        }

        // 1h. Direct disconnect / GameClosedEvent with open Corpse block (no WorldChangedEvent).
        for (boolean useClosingEvent : new boolean[]{true, false}) {
            start(M);
            corpseBlock.clear();
            GameplayAudit.set(CorpseLootPublisher.class, "pendingType", null);
            GameplayAudit.set(CorpseLootPublisher.class, "pendingStartMs", 0L);
            GameplayAudit.set(CorpseLootPublisher.class, "lastKeySavedMs", 0L);
            corpseChat.invoke(null, new ChatEvent(Component.literal(header), header));
            corpseChat.invoke(null, new ChatEvent(Component.literal(line), line));
            setReady(false);
            if (useClosingEvent) EventBus.INSTANCE.publish(new TrackingScopeClosing(scope));
            else EventBus.INSTANCE.publish(new GameClosedEvent());
            BucketData cb = GameplayAudit.mining(ActivityBucket.MINING_CORPSE);
            expectCost("#1h corpse key cost booked on direct close closingEvent=" + useClosingEvent, cb, "UMBER_KEY", 1, 1);
            // Idempotent on second close.
            if (useClosingEvent) EventBus.INSTANCE.publish(new TrackingScopeClosing(scope));
            else EventBus.INSTANCE.publish(new GameClosedEvent());
            expectCost("#1h-idempotent closingEvent=" + useClosingEvent, cb, "UMBER_KEY", 1, 1);
        }

        // 1h-controls: key saved by Resourceful perk, paused session, CONFLICT, and cross-scope must NOT charge.
        start(M);
        corpseBlock.clear();
        GameplayAudit.set(CorpseLootPublisher.class, "pendingType", null);
        GameplayAudit.set(CorpseLootPublisher.class, "pendingStartMs", 0L);
        GameplayAudit.set(CorpseLootPublisher.class, "lastKeySavedMs", 0L);
        String savedMsg = "LUCKY! Your Resourceful perk saved your key from being consumed!";
        corpseChat.invoke(null, new ChatEvent(Component.literal(savedMsg), savedMsg));
        corpseChat.invoke(null, new ChatEvent(Component.literal(header), header));
        corpseChat.invoke(null, new ChatEvent(Component.literal(line), line));
        setReady(false);
        EventBus.INSTANCE.publish(new TrackingScopeClosing(scope));
        expectCost("#1h-control saved key not charged on disconnect", GameplayAudit.mining(ActivityBucket.MINING_CORPSE), "UMBER_KEY", 0, 0);

        start(M);
        corpseBlock.clear();
        GameplayAudit.set(CorpseLootPublisher.class, "pendingType", null);
        GameplayAudit.set(CorpseLootPublisher.class, "pendingStartMs", 0L);
        GameplayAudit.set(CorpseLootPublisher.class, "lastKeySavedMs", 0L);
        corpseChat.invoke(null, new ChatEvent(Component.literal(header), header));
        ActivityBucket.INSTANCE.setPaused(true);
        setReady(false);
        EventBus.INSTANCE.publish(new TrackingScopeClosing(scope));
        ActivityBucket.INSTANCE.setPaused(false);
        expectCost("#1h-control paused session not charged on disconnect", GameplayAudit.mining(ActivityBucket.MINING_CORPSE), "UMBER_KEY", 0, 0);

        start(M);
        corpseBlock.clear();
        GameplayAudit.set(CorpseLootPublisher.class, "pendingType", null);
        GameplayAudit.set(CorpseLootPublisher.class, "pendingStartMs", 0L);
        GameplayAudit.set(CorpseLootPublisher.class, "lastKeySavedMs", 0L);
        corpseChat.invoke(null, new ChatEvent(Component.literal(header), header));
        var corpseConflict = envState();
        corpseConflict.observeSidebar(corpseConflict.getConnection(), "SKYBLOCK", "alpha.hypixel.net", time);
        setReady(false);
        EventBus.INSTANCE.publish(new TrackingScopeClosing(scope));
        expectCost("#1h-control CONFLICT not charged on disconnect", GameplayAudit.mining(ActivityBucket.MINING_CORPSE), "UMBER_KEY", 0, 0);

        // 1h-cross-scope: stale MAIN disconnect after switching to ALPHA must NOT charge MAIN or ALPHA.
        start(M);
        TrackingScope oldMainForCorpse = scope;
        BucketData mainCorpseBucket = GameplayAudit.mining(ActivityBucket.MINING_CORPSE);
        corpseBlock.clear();
        GameplayAudit.set(CorpseLootPublisher.class, "pendingType", null);
        GameplayAudit.set(CorpseLootPublisher.class, "pendingStartMs", 0L);
        GameplayAudit.set(CorpseLootPublisher.class, "lastKeySavedMs", 0L);
        corpseChat.invoke(null, new ChatEvent(Component.literal(header), header));
        SkbData alphaCorpseData = new SkbData();
        switchToAlpha(time);
        Field pdmCorpseData = SackForgeReview.field(PersistentDataManager.class, "data");
        pdmCorpseData.set(PersistentDataManager.INSTANCE, alphaCorpseData);
        setReady(false);
        EventBus.INSTANCE.publish(new TrackingScopeClosing(oldMainForCorpse));
        expectCost("#1h-cross-scope stale MAIN disconnect charges neither MAIN", mainCorpseBucket, "UMBER_KEY", 0, 0);
        expectCost("#1h-cross-scope stale MAIN disconnect charges neither ALPHA", alphaCorpseData.miningTypeBucket(ActivityBucket.MINING_CORPSE), "UMBER_KEY", 0, 0);

        // 1i. Bazaar dispute refresh during close with readyForCapture=false (both Sack prepareSack and inventory excludeDelivery).
        start(M);
        time = System.currentTimeMillis() - 4500;
        scan(200, 6, 0);
        scan(200, 10, 0);
        stay(800); // 6 + 4 = 10 booked as two live credits
        chat(buy.replace("10x", "5x") + "!"); // disputed against the 6+4 credits
        s.queueSack(new SackBatch(List.of(pickupOf("Enchanted Mithril", 5)), List.of(), 5000, time, scope, 1L));
        setReady(false);
        EventBus.INSTANCE.publish(new TrackingScopeClosing(scope));
        expectItem("#1i-sack disputed Bazaar preserved on close keeps independent Sack +5", bucket, M, 15, 15);
        boolean sackDeliveryReview = s.getReconciliation().getJournal().reviewSummary().stream()
            .anyMatch(p -> p.getFirst() == PickupJournal.ReviewReason.DELIVERY);
        expectPair("#1i-sack-review DELIVERY flag retained on close", sackDeliveryReview ? 1 : 0, 0, 1, 0);

        start(M);
        scan(200, 6, 0);
        scan(200, 10, 0);
        stay(800);
        chat(buy.replace("10x", "5x") + "!"); // disputed
        scan(200, 15, 0); // independent +5 in inventory
        time += 700; // >= 600ms wait, ready at world change
        setReady(false);
        s.onWorldChanged(time);
        expectItem("#1i-inv disputed Bazaar preserved on world change keeps independent inv +5", bucket, M, 15, 15);
        boolean invDeliveryReview = s.getReconciliation().getJournal().reviewSummary().stream()
            .anyMatch(p -> p.getFirst() == PickupJournal.ReviewReason.DELIVERY);
        expectPair("#1i-inv-review DELIVERY flag retained on world change", invDeliveryReview ? 1 : 0, 0, 1, 0);

        // 1i-control: After Session reset, prior credits truly are stale so the dispute IS cleared and Bazaar 5x consumes the +5 delivery.
        start(M);
        time = System.currentTimeMillis() - 4500;
        scan(200, 6, 0);
        scan(200, 10, 0);
        stay(800);
        chat(buy.replace("10x", "5x") + "!");
        resetView("Mining", TrackerViewMode.SESSION);
        s.queueSack(new SackBatch(List.of(pickupOf("Enchanted Mithril", 5)), List.of(), 5000, time, scope, 1L));
        setReady(false);
        EventBus.INSTANCE.publish(new TrackingScopeClosing(scope));
        expectItem("#1i-control session reset legitimately clears dispute on close", bucket, M, 0, 10);

        // 1j (Extra A): Ready Batch.Stash (numbered overflow recovery) settles on finish() with readyForCapture=false.
        start(M);
        key = T;
        time = System.currentTimeMillis() - 5000;
        chat(ALL_MAT);
        stay(3200);
        chat(OVERFLOW_MAT);
        chat(FROM_T);
        chat("You picked up 5 items from your material stash!"); // queues Batch.Stash at ~wallClock-1800
        setReady(false);
        EventBus.INSTANCE.publish(new TrackingScopeClosing(scope));
        expectItem("#1j ready Batch.Stash settles on close with readyForCapture=false", bucket, T, 5, 5);

        // X05 (Counterexample 3): Forge split 4 -> 2 inv booked, +2 Sack queued, WorldChanged before 600ms defer expires.
        // 3a: Warp then recover in new world on same connection.
        start(M);
        forge(4);
        close(0);
        scan(1000, 2, 0);
        stay(2400); // provisional 2 booked
        s.queueSack(new SackBatch(List.of(pickupOf("Enchanted Mithril", 2)), List.of(), 5000, time, scope, 1L));
        stay(200); // < 600ms SACK_DEFER_MS
        s.onWorldChanged(time);
        stay(2000); // delayed Sack settles in new world
        expectItem("#X05-warp-recover Forge split reverses provisional 2 after mid-defer warp", bucket, M, 0, 0);

        // 3b: Warp before 600ms defer expires, then direct finish with readyForCapture=false after defer expires.
        start(M);
        forge(4);
        close(0);
        scan(1000, 2, 0);
        stay(2400);
        s.queueSack(new SackBatch(List.of(pickupOf("Enchanted Mithril", 2)), List.of(), 5000, time, scope, 1L));
        stay(200);
        s.onWorldChanged(time);
        time += 600; // >= 600ms since Sack queued
        setReady(false);
        s.finish(time);
        expectItem("#X05-warp-finish Forge split reverses provisional 2 on finish after mid-defer warp", bucket, M, 0, 0);

        // 3c (Control): No-warp normal recovery settles 0/0.
        start(M);
        forge(4);
        close(0);
        scan(1000, 2, 0);
        stay(2400);
        s.queueSack(new SackBatch(List.of(pickupOf("Enchanted Mithril", 2)), List.of(), 5000, time, scope, 1L));
        stay(2000);
        expectItem("#X05-ctrl-no-warp Forge split reverses provisional 2 without warp", bucket, M, 0, 0);

        // 3d (Negative control): After mid-defer warp, an unrelated new-world Bazaar receipt MUST NOT reverse the old-world credit.
        start(M);
        forge(4);
        close(0);
        scan(1000, 2, 0);
        stay(2400);
        s.onWorldChanged(time);
        chat(buy.replace("10x", "2x") + "!");
        stay(3000);
        expectItem("#X05-ctrl-new-world-bazaar cannot reverse old-world provisional Forge credit", bucket, M, 2, 2);

        // 3e (Negative control): Session reset after warp prevents reversing old-Session provisional credit.
        start(M);
        forge(4);
        close(0);
        scan(1000, 2, 0);
        stay(2400);
        s.queueSack(new SackBatch(List.of(pickupOf("Enchanted Mithril", 2)), List.of(), 5000, time, scope, 1L));
        stay(200);
        s.onWorldChanged(time);
        resetView("Mining", TrackerViewMode.SESSION);
        stay(2000);
        expectItem("#X05-ctrl-session-reset does not reverse prior Session Forge credit after warp", bucket, M, 0, 4);

        // X06 (Counterexample 4): Corpse opened & key spent, reset Session or Total before footer/disconnect close.
        String footer = "\u25ac".repeat(64);
        // 4a: Reset Corpse Session after open, then direct disconnect with readyForCapture=false.
        start(M);
        corpseBlock.clear();
        GameplayAudit.set(CorpseLootPublisher.class, "pendingType", null);
        GameplayAudit.set(CorpseLootPublisher.class, "pendingStartMs", 0L);
        GameplayAudit.set(CorpseLootPublisher.class, "lastKeySavedMs", 0L);
        corpseChat.invoke(null, new ChatEvent(Component.literal(header), header));
        corpseChat.invoke(null, new ChatEvent(Component.literal(line), line));
        time = System.currentTimeMillis() + 500;
        resetView(ActivityBucket.MINING_CORPSE, TrackerViewMode.SESSION);
        setReady(false);
        EventBus.INSTANCE.publish(new TrackingScopeClosing(scope));
        expectCost("#X06-session-close corpse key stays in Total only after Session reset", GameplayAudit.mining(ActivityBucket.MINING_CORPSE), "UMBER_KEY", 0, 1);
        EventBus.INSTANCE.publish(new TrackingScopeClosing(scope));
        expectCost("#X06-session-close-idempotent", GameplayAudit.mining(ActivityBucket.MINING_CORPSE), "UMBER_KEY", 0, 1);

        // 4b: Reset Corpse Total after open, then GameClosedEvent with readyForCapture=false.
        start(M);
        corpseBlock.clear();
        GameplayAudit.set(CorpseLootPublisher.class, "pendingType", null);
        GameplayAudit.set(CorpseLootPublisher.class, "pendingStartMs", 0L);
        GameplayAudit.set(CorpseLootPublisher.class, "lastKeySavedMs", 0L);
        corpseChat.invoke(null, new ChatEvent(Component.literal(header), header));
        corpseChat.invoke(null, new ChatEvent(Component.literal(line), line));
        time = System.currentTimeMillis() + 500;
        resetView(ActivityBucket.MINING_CORPSE, TrackerViewMode.TOTAL);
        setReady(false);
        EventBus.INSTANCE.publish(new GameClosedEvent());
        expectCost("#X06-total-close corpse key rejected after Total reset", GameplayAudit.mining(ActivityBucket.MINING_CORPSE), "UMBER_KEY", 0, 0);

        // 4c: Normal footer close after Session reset and Total reset.
        start(M);
        corpseBlock.clear();
        GameplayAudit.set(CorpseLootPublisher.class, "pendingType", null);
        GameplayAudit.set(CorpseLootPublisher.class, "pendingStartMs", 0L);
        GameplayAudit.set(CorpseLootPublisher.class, "lastKeySavedMs", 0L);
        corpseChat.invoke(null, new ChatEvent(Component.literal(header), header));
        time = System.currentTimeMillis() + 500;
        resetView(ActivityBucket.MINING_CORPSE, TrackerViewMode.SESSION);
        corpseChat.invoke(null, new ChatEvent(Component.literal(footer), footer));
        expectCost("#X06-footer-session corpse key stays in Total only on footer close", GameplayAudit.mining(ActivityBucket.MINING_CORPSE), "UMBER_KEY", 0, 1);

        start(M);
        corpseBlock.clear();
        GameplayAudit.set(CorpseLootPublisher.class, "pendingType", null);
        GameplayAudit.set(CorpseLootPublisher.class, "pendingStartMs", 0L);
        GameplayAudit.set(CorpseLootPublisher.class, "lastKeySavedMs", 0L);
        corpseChat.invoke(null, new ChatEvent(Component.literal(header), header));
        time = System.currentTimeMillis() + 500;
        resetView(ActivityBucket.MINING_CORPSE, TrackerViewMode.TOTAL);
        corpseChat.invoke(null, new ChatEvent(Component.literal(footer), footer));
        expectCost("#X06-footer-total corpse key rejected on footer close after Total reset", GameplayAudit.mining(ActivityBucket.MINING_CORPSE), "UMBER_KEY", 0, 0);

        // 4d (Control): Reset Total BEFORE opening corpse -> both normal close and disconnect book 1/1.
        start(M);
        corpseBlock.clear();
        GameplayAudit.set(CorpseLootPublisher.class, "pendingType", null);
        GameplayAudit.set(CorpseLootPublisher.class, "pendingStartMs", 0L);
        GameplayAudit.set(CorpseLootPublisher.class, "lastKeySavedMs", 0L);
        time = System.currentTimeMillis() - 500;
        resetView(ActivityBucket.MINING_CORPSE, TrackerViewMode.TOTAL);
        corpseChat.invoke(null, new ChatEvent(Component.literal(header), header));
        setReady(false);
        EventBus.INSTANCE.publish(new TrackingScopeClosing(scope));
        expectCost("#X06-ctrl-post-reset-open corpse key booked 1/1", GameplayAudit.mining(ActivityBucket.MINING_CORPSE), "UMBER_KEY", 1, 1);
        EventBus.INSTANCE.publish(new TrackingScopeClosing(scope));
        expectCost("#X06-ctrl-post-reset-open-idempotent", GameplayAudit.mining(ActivityBucket.MINING_CORPSE), "UMBER_KEY", 1, 1);
    }

    // ---- #2: /pickupstash chat leading the 4-tick periodic inventory scan ----
    private static void audit2StashChatRace() throws Exception {
        // 2a. Old stash "all items" arrives in inventory between 4-tick scans after legit +5 settled 650ms ago.
        start(M);
        key = T;
        scan(200, 5, 0);
        stay(650); // legit 5 settled at observed=t0+200
        // Server delivers 640 old Tungsten into inventory AND chat arrives before next 4-tick scan.
        time += 50;
        inventory = Map.of(T, 645);
        chat(FROM_T);
        chat(ALL_MAT);
        stay(3000);
        expectItem("#2a old stash all-items arriving before 4-tick scan preserves legit 5", bucket, T, 5, 5);

        // Adjacent real income right after #2a.
        scan(600, 657, 0);
        stay(3000);
        expectItem("#2a-adjacent real +12 after stash pickup", bucket, T, 17, 17);

        // 2b. Legit overflow recovery "all items" arriving before 4-tick scan after earlier legit +5,
        // with Session reset between overflow and pickup (proves Session/Total independence & overflow attribution).
        start(M);
        key = T;
        chat(ALL_MAT);
        stay(3200);
        chat(OVERFLOW_MAT); // overflow recorded BEFORE session reset
        stay(200);
        resetView("Mining", TrackerViewMode.SESSION); // Session reset after overflow, before new drop
        stay(200);
        scan(200, 5, 0); // legit 5 AFTER session reset
        stay(650); // legit 5 settles into Session=5, Total=5
        time += 50;
        inventory = Map.of(T, 645); // 640 recovered items arrive before next 4-tick scan
        chat(FROM_T);
        chat(ALL_MAT);
        stay(3000);
        // Overflow predated Session reset -> Total gets +640 (total=645), Session stays 5!
        expectItem("#2b overflow recovery before scan respects Session/Total independence", bucket, T, 5, 645);

        // 2c. Numbered pickup + auto-compaction arriving before 4-tick scan after legit 1 Enchanted Tungsten settled.
        start(M);
        key = E;
        scan(200, 1, 0);
        stay(650); // legit 1 E settled
        time += 50;
        inventory = Map.of(E, 2); // 160 old Tungsten auto-compacted into +1 E before 4-tick scan
        chat(FROM_T);
        chat("You picked up 160 items from your material stash!");
        stay(3000);
        expectItem("#2c compacted numbered stash before scan preserves legit 1 E", bucket, E, 1, 1);

        // 2c-raw: Legit 1 E settled 650ms ago, then 160 uncompacted old Tungsten arrives before 4-tick scan.
        // Without pre-scan, lateStash sees 1 E == 160 raw T, wrongly reverses legit 1 E, then next scan books 160 T!
        start(M);
        key = E;
        scan(200, 1, 0);
        stay(650); // legit 1 E settled
        time += 50;
        inventory = Map.of(E, 1, T, 160);
        chat(FROM_T);
        chat("You picked up 160 items from your material stash!");
        stay(3000);
        expectItem("#2c-raw numbered stash before scan preserves legit 1 E", bucket, E, 1, 1);
        expectItem("#2c-raw numbered stash before scan excludes old 160 T", bucket, T, 0, 0);

        // 2d. Normal control: S1 late (inventory arrived 650ms BEFORE chat, no new items at chat, +64 mined 350ms after).
        start(M);
        key = T;
        scan(200, 200, 0);
        stay(650);
        chat(FROM_T);
        chat(ALL_MAT);
        scan(350, 264, 0);
        stay(3000);
        expectItem("#2d-control S1 late still reverses 200 and keeps fresh 64", bucket, T, 64, 64);

        // 2e. Session/Total independence: legit +5 -> Session reset -> old stash +640 arrives before scan.
        start(M);
        key = T;
        scan(200, 5, 0);
        stay(650);
        resetView("Mining", TrackerViewMode.SESSION);
        time += 50;
        inventory = Map.of(T, 645);
        chat(FROM_T);
        chat(ALL_MAT);
        stay(3000);
        expectItem("#2e session reset then old stash before scan keeps Session=0 Total=5", bucket, T, 0, 5);

        // 2f. Cross-scope isolation: MAIN legit +5 untouched when ALPHA receives old stash before scan.
        start(M);
        key = T;
        BucketData mainBucket = bucket;
        scan(200, 5, 0);
        stay(650);
        SkbData alphaData = new SkbData();
        TrackingScope alphaScope = switchToAlpha(time);
        Field pdmData = SackForgeReview.field(PersistentDataManager.class, "data");
        pdmData.set(PersistentDataManager.INSTANCE, alphaData);
        scope = alphaScope;
        s = PickupSettlement.INSTANCE.session(alphaScope);
        SackForgeReview.method(pub, "resetInventoryBaseline").invoke(inv);
        GameplayAudit.set(pub, "isInventoryLoaded", true);
        UpgradeQA.scan(0, 0, 0);
        time += 50;
        inventory = Map.of(T, 640);
        chat(FROM_T);
        chat(ALL_MAT);
        stay(3000);
        expectItem("#2f-cross-scope MAIN preserved", mainBucket, T, 5, 5);
        expectItem("#2f-cross-scope ALPHA excludes old stash", alphaData.miningTypeBucket("Mining"), T, 0, 0);

        // 2g. Clock-skew boundary: +1ms and +5ms wall-clock advance between onChat's clock read and pre-scan's clock read.
        for (long delta : new long[]{0L, 1L, 5L}) {
            start(M);
            key = T;
            scan(200, 5, 0);
            stay(650);
            time += 50;
            inventory = Map.of(T, 645);
            chat(FROM_T);
            step = delta;
            try {
                chat(ALL_MAT);
            } finally {
                step = 0L;
            }
            stay(3000);
            expectItem("#2g-all clock-skew step=" + delta + "ms preserves legit 5", bucket, T, 5, 5);
        }

        for (long delta : new long[]{0L, 1L}) {
            start(M);
            key = E;
            scan(200, 1, 0);
            stay(650);
            time += 50;
            inventory = Map.of(E, 1, T, 160);
            chat(FROM_T);
            step = delta;
            try {
                chat("You picked up 160 items from your material stash!");
            } finally {
                step = 0L;
            }
            stay(3000);
            expectItem("#2g-raw clock-skew step=" + delta + "ms preserves legit 1 E", bucket, E, 1, 1);
            expectItem("#2g-raw clock-skew step=" + delta + "ms excludes old 160 T", bucket, T, 0, 0);
        }
    }

    // ---- #3: Total reset spanning [Sacks] withdrawal batch ----
    private static void audit3TotalResetSackWithdrawal() throws Exception {
        // 3a. Reset Total at t0, withdraw 640 from Mining Sack at t0+200, [Sacks] -640 (Last 5s.) at t0+500.
        start(M);
        scan(200, 100, 0);
        stay(800);
        expectItem("#3a-setup prior mining", bucket, M, 100, 100);
        resetView("Mining", TrackerViewMode.TOTAL);
        expectItem("#3a-after-reset", bucket, M, 0, 0);
        open("Mining Sack", 100, 640);
        scan(200, 740, 0);
        close(740);
        // Batch received at t0+~420 with window=5000 => observedAt = receivedAt - 5000 < totalResetAt!
        sackBatch(List.of(), List.of(pickupOf("Enchanted Mithril", 640)), 5000L);
        stay(3000);
        expectItem("#3a post-total-reset withdrawal cancelled despite spanning window", bucket, M, 0, 0);

        // Adjacent real income right after #3a (both inventory and fresh post-reset Sack).
        scan(200, 747, 0);
        stay(1000);
        sackBatch(List.of(pickupOf("Enchanted Mithril", 9)), List.of(), 1000L);
        stay(1000);
        expectItem("#3a-adjacent real inventory +7 and fresh sack +9", bucket, M, 16, 16);

        // 3b. Mixed real drop (+15) + withdrawal (+640) after Total reset, spanning [Sacks] -640.
        start(M);
        resetView("Mining", TrackerViewMode.TOTAL);
        open("Mining Sack", 0, 640);
        scan(200, 655, 0);
        close(655);
        sackBatch(List.of(), List.of(pickupOf("Enchanted Mithril", 640)), 5000L);
        stay(3000);
        expectItem("#3b mixed withdrawal 640 + real 15 after Total reset keeps 15", bucket, M, 15, 15);

        // 3c. Regression guard (L3): Pre-reset unmatched removal MUST NOT leak into post-reset compaction pool!
        start(M);
        key = T;
        resetView("Mining", TrackerViewMode.TOTAL);
        time += 500;
        // Removal whose window starts before totalResetAt and has NO inventory withdrawal to cancel.
        sackBatch(List.of(), List.of(pickupOf("Tungsten", 160)), 5000L);
        stay(2500);
        // Fresh post-reset compacted gain with window entirely after reset.
        sackBatch(List.of(pickupOf("Enchanted Tungsten", 1)), List.of(), 1000L);
        stay(1000);
        expectItem("#3c-L3-guard pre-reset removal does not poison post-reset compaction pool", bucket, E, 1, 1);

        // 3c-pre-queued: Removal batch received BEFORE Total reset must NOT consume a post-reset fresh inventory pickup!
        start(M);
        key = T;
        s.queueSack(new SackBatch(List.of(), List.of(pickupOf("Tungsten", 160)), 5000L, time, scope, 1L));
        stay(200);
        resetView("Mining", TrackerViewMode.TOTAL);
        stay(500); // delayed pre-reset batch fires here while receivedAtMs < totalResetAt
        scan(200, 160, 0); // fresh post-reset inventory pickup
        stay(2000);
        expectItem("#3c-pre-queued pre-reset Sack removal does not eat post-reset inventory gain", bucket, T, 160, 160);

        // 3d. Exact boundary: observedAt == totalResetAt - 1 vs observedAt == totalResetAt.
        start(M);
        resetView("Mining", TrackerViewMode.TOTAL);
        long resetAt = time;
        open("Mining Sack", 0, 640);
        scan(200, 640, 0);
        close(640);
        // Set windowMs so receivedAt - windowMs == resetAt - 1 (1ms before reset!)
        long windowBefore = (time - resetAt) + 1L;
        sackBatch(List.of(pickupOf("Enchanted Mithril", 12)), List.of(pickupOf("Enchanted Mithril", 640)), windowBefore);
        stay(3000);
        expectItem("#3d-boundary observedAt=resetAt-1 rejects pre-reset +12 and cancels post-reset -640", bucket, M, 0, 0);

        start(M);
        resetView("Mining", TrackerViewMode.TOTAL);
        long resetAt2 = time;
        open("Mining Sack", 0, 640);
        scan(200, 640, 0);
        close(640);
        // Exact boundary: receivedAt - windowMs == resetAt2
        long windowExact = time - resetAt2;
        sackBatch(List.of(pickupOf("Enchanted Mithril", 12)), List.of(pickupOf("Enchanted Mithril", 640)), windowExact);
        stay(3000);
        expectItem("#3d-boundary observedAt=resetAt accepts +12 and cancels -640", bucket, M, 12, 12);

        // 3e. Session/Total independence: Reset SESSION only (not Total), spanning batch has +20 gain & -640 withdrawal.
        start(M);
        scan(200, 100, 0);
        stay(800);
        resetView("Mining", TrackerViewMode.SESSION);
        open("Mining Sack", 100, 640);
        scan(200, 740, 0);
        close(740);
        sackBatch(List.of(pickupOf("Enchanted Mithril", 20)), List.of(pickupOf("Enchanted Mithril", 640)), 5000L);
        stay(3000);
        // +20 observed before Session reset (>= Total reset) => Session=0, Total=120; -640 cancels post-reset withdrawal!
        expectItem("#3e session-only reset spanning batch keeps Session=0 Total=120", bucket, M, 0, 120);

        // 3f. Cross-scope isolation: stale MAIN Sack batch cannot cancel or pollute ALPHA after reconnect.
        start(M);
        resetView("Mining", TrackerViewMode.TOTAL);
        TrackingScope mainScope = scope;
        BucketData mainBucket = bucket;
        SkbData alphaData = new SkbData();
        TrackingScope alphaScope = switchToAlpha(time);
        Field pdmData = SackForgeReview.field(PersistentDataManager.class, "data");
        pdmData.set(PersistentDataManager.INSTANCE, alphaData);
        scope = alphaScope;
        s = PickupSettlement.INSTANCE.session(alphaScope);
        SackForgeReview.method(pub, "resetInventoryBaseline").invoke(inv);
        GameplayAudit.set(pub, "isInventoryLoaded", true);
        UpgradeQA.scan(0, 0, 0);
        scan(200, 15, 0); // real +15 on ALPHA
        // Inject a stale MAIN SackBatch into ALPHA session (wrong batch.scope == mainScope)
        s.queueSack(new SackBatch(List.of(pickupOf("Enchanted Mithril", 99)), List.of(pickupOf("Enchanted Mithril", 15)), 5000L, time, mainScope, 1L));
        stay(3000);
        expectItem("#3f-cross-scope MAIN untouched", mainBucket, M, 0, 0);
        expectItem("#3f-cross-scope stale MAIN batch ignored on ALPHA", alphaData.miningTypeBucket("Mining"), M, 15, 15);

        // 3g. Spanning Total-reset batch containing same-batch compaction (+1 E, -160 T) MUST NOT leak -160 T into noteWithdrawal
        // to eat fresh post-reset Tungsten, while still cancelling an unrelated post-reset Mithril withdrawal (-640 M).
        start(M);
        key = T;
        resetView("Mining", TrackerViewMode.TOTAL);
        time += 400;
        // Same-batch compaction (+1 E, -160 T) spans Total reset (receivedAt >= resetAt, observedAt < resetAt).
        s.queueSack(new SackBatch(
            List.of(pickupOf("Enchanted Tungsten", 1)),
            List.of(pickupOf("Tungsten", 160)),
            5000L, time, scope, 1L));
        stay(300);
        scan(200, 160, 0); // fresh post-reset inventory Tungsten mined right after the spanning batch
        stay(2500);
        expectItem("#3g spanning same-batch compaction does not eat post-reset raw +160", bucket, T, 160, 160);
        expectItem("#3g spanning pre-reset compacted product +1 E still rejected", bucket, E, 0, 0);

        // 3g-mixed: Same-batch compaction (+1 E, -160 T) + unrelated post-reset withdrawal (-640 M) in one spanning batch.
        start(M);
        resetView("Mining", TrackerViewMode.TOTAL);
        open("Mining Sack", 0, 640);
        scan(200, 640, 0);
        close(640);
        s.queueSack(new SackBatch(
            List.of(pickupOf("Enchanted Tungsten", 1)),
            List.of(pickupOf("Tungsten", 160), pickupOf("Enchanted Mithril", 640)),
            5000L, time, scope, 1L));
        stay(300);
        key = T;
        inventory = Map.of(M, 640, T, 160);
        stay(200);
        stay(2500);
        expectItem("#3g-mixed post-reset withdrawal -640 M still cancelled", bucket, M, 0, 0);
        expectItem("#3g-mixed post-reset fresh +160 T preserved", bucket, T, 160, 160);
        expectItem("#3g-mixed pre-reset +1 E still rejected", bucket, E, 0, 0);

        // 3h. ALL-filter Total reset spanning withdrawal behaves identically to slice reset.
        start(M);
        scan(200, 50, 0);
        stay(800);
        resetView(BucketLedger.ALL, TrackerViewMode.TOTAL);
        open("Mining Sack", 50, 640);
        scan(200, 690, 0);
        close(690);
        sackBatch(List.of(), List.of(pickupOf("Enchanted Mithril", 640)), 5000L);
        stay(3000);
        expectItem("#3h ALL-filter Total reset spanning withdrawal cancelled", bucket, M, 0, 0);

        // X03 (Counterexample 1): t=0 Reset Mining Total; t=500 spanning [Sacks] -160 Tungsten (Last 5s)
        // with no positive items & no matching withdrawal; t=1100 release; t=1300 real mined +160 into inventory.
        start(M);
        key = T;
        resetView("Mining", TrackerViewMode.TOTAL);
        stay(500); // t=500
        s.queueSack(new SackBatch(List.of(), List.of(pickupOf("Tungsten", 160)), 5000L, time, scope, 1L));
        stay(600); // t=1100 delayed batch releases
        stay(200); // t=1300
        scan(200, 160, 0); // real mined +160 into inventory
        stay(2000);
        expectItem("#X03 spanning unmatched -160 must not eat fresh +160 mined at t=1300", bucket, T, 160, 160);

        // X03-ctrl-sack-gui: Post-Total-reset Mining Sack withdrawal where [Sacks] -640 arrives 50ms BEFORE inventory scan (sackCandidate).
        start(M);
        resetView("Mining", TrackerViewMode.TOTAL);
        stay(450);
        open("Mining Sack", 0, 640);
        s.queueSack(new SackBatch(List.of(), List.of(pickupOf("Enchanted Mithril", 640)), 5000L, time, scope, 1L));
        scan(50, 640, 0); // inventory sees +640 as sackCandidate 50ms after Sack chat
        close(640);
        stay(3000);
        expectItem("#X03-ctrl-sack-gui post-reset withdrawal scanned 50ms after spanning -640 still cancelled", bucket, M, 0, 0);

        // X03-ctrl-no-reset: Without Total reset, unmatched -160 still reserves pendingWithdrawal for late arrival.
        start(M);
        key = T;
        s.queueSack(new SackBatch(List.of(), List.of(pickupOf("Tungsten", 160)), 5000L, time, scope, 1L));
        stay(800); // released at +600
        scan(200, 160, 0); // arrives 800-1000ms after -160
        stay(2000);
        expectItem("#X03-ctrl-no-reset normal pendingWithdrawal behavior preserved", bucket, T, 0, 0);

        // X04 (Counterexample 2): Multi-tier spanning Total reset: Fine Jade +1, Flawed Jade -40, Rough Jade -4000
        // (ratios 80 & 80). Exact consumption is 40 Flawed + 3200 Rough, leaving 800 Rough to cancel a real 800 Rough withdrawal!
        String ROUGH_JADE = "ROUGH_JADE_GEM", FLAWED_JADE = "FLAWED_JADE_GEM", FINE_JADE = "FINE_JADE_GEM";
        start(M);
        key = ROUGH_JADE;
        resetView("Mining", TrackerViewMode.TOTAL);
        open("Gemstone Sack", 0, 800);
        scan(200, 800, 0);
        close(800);
        sackBatch(
            List.of(new SackPickup("Fine Jade Gemstone", 1, "Gemstone Sack")),
            List.of(new SackPickup("Flawed Jade Gemstone", 40, "Gemstone Sack"), new SackPickup("Rough Jade Gemstone", 4000, "Gemstone Sack")),
            5000L);
        stay(3000);
        expectItem("#X04-spanning leftover 800 Rough cancels post-reset 800 Rough withdrawal", bucket, ROUGH_JADE, 0, 0);
        expectItem("#X04-spanning Flawed stays 0", bucket, FLAWED_JADE, 0, 0);
        expectItem("#X04-spanning Fine stays 0", bucket, FINE_JADE, 0, 0);

        // X04-spanning-mixed: Same multi-tier spanning batch + 800 Rough withdrawal + 250 real Rough mined.
        start(M);
        key = ROUGH_JADE;
        resetView("Mining", TrackerViewMode.TOTAL);
        open("Gemstone Sack", 0, 800);
        scan(200, 1050, 0); // 800 withdrawn + 250 real
        close(1050);
        sackBatch(
            List.of(new SackPickup("Fine Jade Gemstone", 1, "Gemstone Sack")),
            List.of(new SackPickup("Flawed Jade Gemstone", 40, "Gemstone Sack"), new SackPickup("Rough Jade Gemstone", 4000, "Gemstone Sack")),
            5000L);
        stay(3000);
        expectItem("#X04-spanning-mixed keeps real 250 Rough and cancels 800 withdrawal", bucket, ROUGH_JADE, 250, 250);

        // X04-no-reset-ctrl: Without Total reset, same multi-tier batch + 800 Rough withdrawal cancels exact 800 Rough.
        start(M);
        key = ROUGH_JADE;
        open("Gemstone Sack", 0, 800);
        scan(200, 800, 0);
        close(800);
        sackBatch(
            List.of(new SackPickup("Fine Jade Gemstone", 1, "Gemstone Sack")),
            List.of(new SackPickup("Flawed Jade Gemstone", 40, "Gemstone Sack"), new SackPickup("Rough Jade Gemstone", 4000, "Gemstone Sack")),
            5000L);
        stay(3000);
        expectItem("#X04-no-reset-ctrl leftover 800 Rough cancels 800 withdrawal", bucket, ROUGH_JADE, 0, 0);
        expectItem("#X04-no-reset-ctrl Flawed stays 0", bucket, FLAWED_JADE, 0, 0);
        expectItem("#X04-no-reset-ctrl Fine stays 0", bucket, FINE_JADE, 0, 0);
    }

    public static void main(String[] args) throws Exception {
        ItemTable.INSTANCE.init();
        PickupSettlement.INSTANCE.registerFinalSettlement();
        audit1CaptureScope();
        audit2StashChatRace();
        audit3TotalResetSackWithdrawal();
        System.out.printf("AUDIT261219 TOTAL %d FAIL %d%n", checks, mismatches);
        if (mismatches != 0) throw new AssertionError("GeminiAudit20261219 failures: " + mismatches);
    }
}
