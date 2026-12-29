import com.skbprofitracker.items.ItemTable;
import com.skbprofitracker.items.LootSources;
import com.skbprofitracker.utils.ItemUtils;
import com.skbprofitracker.tracker.Activity;
import com.skbprofitracker.tracker.ActivityBucket;
import com.skbprofitracker.tracker.PickupHistory;
import com.skbprofitracker.tracker.BucketLedger;
import com.skbprofitracker.tracker.ItemLine;
import com.skbprofitracker.tracker.ProfitOverlay;
import com.skbprofitracker.price.PriceCache;
import com.skbprofitracker.utils.data.PersistentDataManager;
import com.skbprofitracker.events.publishers.SacksItemPickupPublisher.SackBatch;
import com.skbprofitracker.events.publishers.SacksItemPickupPublisher.SackPickup;
import java.util.List;
import java.util.Set;
import java.util.Map;
import static com.skbprofitracker.utils.GuiUtils.*;

/** Regression cases for the 0.1.12 QA report. Runs inside the isolated replay fixture. */
public class DeliveryRegression extends Recheck {
    static void require(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    public static void main(String[] args) throws Exception {
        var table = ItemTable.INSTANCE;
        table.init();
        var sulphur = table.get("Sulphur");
        require(sulphur.getKey().equals("SULPHUR_ORE") && sulphur.getNpcPrice() == 10.0, "Sulphur identity");
        var sources = (LootSources) SackForgeReview.field(ItemTable.class, "lootSources").get(null);
        Map.of("Revenant Horror","UNDEAD", "Sven Packmaster","FOREST", "Tarantula Broodfather","SPIDER",
               "Voidgloom Seraph","DRAGON", "Inferno Demonlord","CRIMSON").forEach((type, essence) -> {
            require(sources.allows("ESSENCE_" + essence, type), type);
            require(!sources.allows("ESSENCE_FOSSIL", type), "unrelated essence");
        });
        for (String name : new String[]{"Zombie Slayer","Snake","Bite","Darkness Within","Spirit","Couture",
                "Endersnake","Dragon","Enchant","Lavatears","Fiery Burst","Soultwist"}) {
            String rune = name + " Rune I";
            require(table.get(rune) != null && table.get(ItemUtils.INSTANCE.getCleanItemName("◆ " + rune)) == table.get(rune), rune);
        }

        start(M);
        open("Bazaar", 0, 0);
        sack(10);
        stay(800);
        for (int quantity : new int[]{3, 4}) {
            chat(buy.replace("10x", quantity + "x") + " into your sacks!");
            stay(100);
            require(bucket.getSessionItems().getOrDefault(M, 0L) == 10, "prior loot changed");
        }
        sack(7);
        stay(1000);
        sack(3);
        check("two directed purchases, then real Sack gain", 13);

        start(M);
        scan(200, 10, 0);
        stay(1000);
        open("Bazaar", 10, 0);
        close(10);
        scan(200, 0, 0);
        scan(200, 10, 0);
        check("drop and recover during close grace", 10);

        start(M);
        open("Bazaar", 0, 0);
        scan(200, 10, 0);
        stay(2200);
        open("Bazaar ➜ Mining", 10, 0);
        chat(buy + "!");
        check("late chat across Bazaar pages", 0);

        start(M);
        open("Chest", 0, 128);
        s.getContainers().click(1, 1, M, 64, time);
        s.getContainers().click(1, 2, M, 64, time);
        scan(200, 64, 64);
        close(128);
        check("second container stack at close", 0);
        start(M);
        open("Bazaar", 0, 0);
        close(0);
        inventory = Map.of("MITHRIL_ORE", 160);
        stay(200);
        inventory = Map.of(M, 1);
        stay(200);
        check("personal compactor in close grace", 0);
        require(bucket.getSessionItems().getOrDefault("MITHRIL_ORE", 0L) == 160, "raw input lost");
        String fragment = "INFERNO_FRAGMENT";
        String notice = "RARE DROP! Inferno Fragment (2% Chance)";
        start(D);
        helmet(false);
        key = fragment;
        var target = new ActivityBucket.PickupTarget(Activity.SLAYER, "Inferno Demonlord", scope);
        s.beginBazaar(time);
        s.queueInventory(fragment, 1, time, target, false, true, 0);
        stay(2600);
        require(bucket.getSessionItems().getOrDefault(fragment, 0L) == 1, "missing initial arrival");
        long id = s.getReconciliation().getDeliveries().record(Set.of(fragment), 1, time, true, "bazaar delivery", false);
        s.latePurchase(fragment, id, time, false);
        require(bucket.getSessionItems().getOrDefault(fragment, 0L) == 0, "missing reversal");
        stay(300);
        chat(notice);
        check("new announcement after late purchase reversal", 1);

        start(D);
        helmet(true);
        key = fragment;
        @SuppressWarnings("unchecked")
        var history = (PickupHistory<ActivityBucket.PickupTarget>)
            SackForgeReview.field(ActivityBucket.class, "bucketHistory").get(null);
        history.clear();
        history.record(scope, null, time - 10000);
        history.record(scope, new ActivityBucket.PickupTarget(Activity.SLAYER, "Inferno Demonlord", scope), time - 5000);
        chat(notice);
        stay(2300);
        require(bucket.getSessionItems().getOrDefault(fragment, 0L) == 0, "missing helmet wait");
        s.onWorldChanged(time);
        s.queueSack(new SackBatch(List.of(new SackPickup("Inferno Fragment", 1, "Slayer Sack")),
            List.of(), 12000, time, scope, 1));
        check("pre-activity window across warp resolves helmet drop", 1);
        for (int delay : new int[]{0, 700, 1300, 2300}) {
            start(M);
            s.beginBazaar(time);
            scan(200, 10, 0);
            scan(200, 20, 0);
            stay(700);
            chat(buy.replace("10x", "3x") + "!");
            stay(100);
            chat(stash);
            chat("You picked up 4 items from your material stash!");
            stay(delay);
            require(bucket.getSessionItems().getOrDefault(M, 0L) == 20, "premature reversal");
            scan(200, 27, 0);
            stay(4500);
            require(bucket.getSessionItems().getOrDefault(M, 0L) == 20, "mixed delivery");
            sack(3);
            check("old 20, merged delivery 3+4, then real 3 delay=" + delay, 23);
        }
        start(M);
        var mining = new ActivityBucket.PickupTarget(Activity.MINING, "Mining", scope);
        s.beginBazaar(time);
        scan(200, 10, 0);
        scan(200, 20, 0);
        stay(800);
        chat(buy.replace("10x", "3x") + "!");
        stay(100);
        chat(stash);
        chat("You picked up 4 items from your material stash!");
        stay(100);
        s.queueInventory(M, 7, time, mining, false, true, 0);
        stay(100);
        var receipts = s.getReconciliation().getDeliveries();
        long second = receipts.record(Set.of(M), 3, time, true, "bazaar delivery", false);
        s.latePurchase(M, second, time, false);
        stay(3900);
        require(receipts.balance(second) == 0, "second receipt stole the reserved arrival");
        s.queueInventory(M, 3, time, mining, false, true, 0);
        check("real gain after overlapping receipt", 23);
        // A screen transition can interrupt normal scans while receipts continue to expire.
        start(M);
        mining = new ActivityBucket.PickupTarget(Activity.MINING, "Mining", scope);
        s.beginBazaar(time);
        s.queueInventory(M, 10, time + 100, mining, false, false, 0);
        s.queueInventory(M, 10, time + 200, mining, false, false, 0);
        s.settleInventory(time + 850);
        receipts = s.getReconciliation().getDeliveries();
        long first = receipts.record(Set.of(M), 3, time + 900, true, "bazaar delivery", false);
        s.latePurchase(M, first, time + 900, false);
        s.onStashChat(stash, time + 1000);
        s.onStashChat("You picked up 4 items from your material stash!", time + 1000);
        s.queueInventory(M, 7, time + 1100, mining, false, true, 0);
        second = receipts.record(Set.of(M), 3, time + 1200, true, "bazaar delivery", false);
        s.latePurchase(M, second, time + 1200, false);
        s.tick(time + 1699, () -> false);
        require(receipts.balance(first) == 3, "reserved delivery settled too soon");
        s.tick(time + 1700, () -> false);
        require(receipts.balance(first) == 0, "missing scan kept first receipt open");
        s.tick(time + 5100, () -> false);
        require(receipts.balance(second) == 0, "missing scan kept second receipt open");
        s.queueInventory(M, 3, time + 5300, mining, false, true, 0);
        s.settleInventory(time + 6100);
        require(bucket.getSessionItems().getOrDefault(M, 0L) == 23, "new loot waited for stale receipt");
        time += 6100;
        check("overlapping receipts during scan interruption", 23);
        if (failed != 0 || n != 13) throw new AssertionError("delivery regression");
        miningOutputs();
        gemValues();
    }

    static void miningOutputs() throws Exception {
        start(M);
        key = "REFINED_MITHRIL";
        forge(1);
        close(0);
        scan(13000, 1, 0);
        check("Forge after claim expiry", 0);
        start(M);
        key = "REFINED_MITHRIL";
        s.queueSack(new SackBatch(List.of(new SackPickup("Refined Mithril", 2, "Mining Sack"),
            new SackPickup("Titanium", 3, "Mining Sack")), List.of(), 5000, time, scope, 1));
        check("unmatched refined output in Sack", 0);
        require(bucket.getSessionItems().getOrDefault("TITANIUM_ORE", 0L) == 3, "mixed Sack ore");
        GameplayAudit.set(ActivityBucket.class,"world","Glacite Mineshafts");
        for (String text : List.of("  VANGUARD CORPSE LOOT!", "    Refined Mithril x2", "▬".repeat(64)))
            SackForgeReview.method(GameplayAudit.class,"corpseChat",String.class).invoke(null,text);
        require(GameplayAudit.mining("Corpse").getSessionItems().getOrDefault(key, 0L) == 2, "corpse refined reward");
        require(failed == 0, "Forge output");
        var oreProducts = Map.of(
            "TUNGSTEN", "ENCHANTED_TUNGSTEN",
            "UMBER", "ENCHANTED_UMBER",
            "TITANIUM_ORE", "ENCHANTED_TITANIUM"
        );
        for (String ore : List.of("TUNGSTEN", "UMBER", "TITANIUM_ORE")) {
            start(M);
            var ledger = BucketLedger.INSTANCE;
            var data = PersistentDataManager.INSTANCE.getActiveData();
            var product = oreProducts.get(ore);
            data.setViewMode("SESSION");
            var raw = bucket.getSessionItems();
            raw.put(ore, 159L);
            require(ledger.view(Activity.MINING,"Mining").getItems().getFirst().getAmount() == 159, ore);
            raw.put(ore, 160L);
            var exact = ledger.view(Activity.MINING,"Mining").getItems();
            require(exact.size() == 1 && exact.getFirst().getKey().equals(product) && exact.getFirst().getAmount() == 1, product);
            var stock = Map.of(ore, 321L, product, 2L);
            bucket.getTotalItems().putAll(stock);
            data.miningTypeBucket("Corpse").getTotalItems().put(ore, 319L);
            data.miningTypeBucket("Nucleus").getTotalItems().put(ore, 160L);
            double summary = ledger.typeSummary(Activity.MINING, BucketLedger.ALL).getFirst();
            data.setViewMode("TOTAL");
            var normal = ledger.view(Activity.MINING,"Mining");
            require(normal.getItems().stream().anyMatch(i -> i.getKey().equals(product) && i.getAmount() == 4 &&
                i.getFine().getStacks().equals(Map.of(ore, 320L, product, 2L)) && i.getValue() == i.getUnitPrice() * 4), "merged " + ore);
            var all = ledger.view(Activity.MINING,BucketLedger.ALL);
            require(all.getTotalValue() == summary && all.getItems().stream().anyMatch(i ->
                i.getKey().equals(ore) && i.getAmount() == 480), "All " + ore);
            for (String slice : List.of("Corpse", "Nucleus"))
                require(ledger.view(Activity.MINING,slice).getItems().getFirst().getKey().equals(ore), slice);
            require(bucket.getTotalItems().equals(stock) && raw.equals(Map.of(ore,160L)), "ledger changed");
            System.out.println("ORE PASS " + ore);
        }
        // Verify Umber profit uses Enchanted Umber price rather than raw Umber price.
        start(M);
        var priceField = SackForgeReview.field(PriceCache.class, "prices");
        var originalPrices = priceField.get(null);
        var pricesCtor = originalPrices.getClass().getDeclaredConstructor(Map.class, Map.class, Map.class, long.class);
        pricesCtor.setAccessible(true);
        try {
            var umberInstant = Map.of("UMBER", 73.0, "ENCHANTED_UMBER", 13690.0);
            var umberOffer = Map.of("UMBER", 92.0, "ENCHANTED_UMBER", 14650.0);
            priceField.set(null, pricesCtor.newInstance(umberInstant, umberOffer, Map.of(), 1L));
            var data = PersistentDataManager.INSTANCE.getActiveData();
            data.setViewMode("SESSION");
            data.setPriceMode("INSTA_SELL");
            bucket.getSessionItems().put("UMBER", 321L);
            var view = BucketLedger.INSTANCE.view(Activity.MINING, "Mining");
            require(view.getTotalValue() == 2 * 13690.0 + 73.0, "umber enchanted insta value " + view.getTotalValue());
            data.setPriceMode("SELL_OFFER");
            var offerView = BucketLedger.INSTANCE.view(Activity.MINING, "Mining");
            require(offerView.getTotalValue() == 2 * 14650.0 + 92.0, "umber enchanted offer value " + offerView.getTotalValue());
            System.out.println("UMBER PRICE PASS");
        } finally {
            priceField.set(null, originalPrices);
        }
    }

    static void gemValues() throws Exception {
        start(M);
        var data = PersistentDataManager.INSTANCE.getActiveData();
        var ledger = BucketLedger.INSTANCE;
        var field = SackForgeReview.field(PriceCache.class, "prices");
        var original = field.get(null);
        var ctor = original.getClass().getDeclaredConstructor(Map.class, Map.class, Map.class, long.class);
        ctor.setAccessible(true);
        String ruby = "FINE_RUBY_GEM", rough = "ROUGH_RUBY_GEM", flawed = "FLAWED_RUBY_GEM";
        String flawless = "FLAWLESS_RUBY_GEM", jade = "FINE_JADE_GEM";
        var raw = Map.of(rough, 3200L, flawed, 80L, ruby, 2L, flawless, 1L, "ROUGH_JADE_GEM", 1L);
        try {
            var offers = Map.of(ruby, 40000d, jade, 64000d, flawless, 3000000d, rough, 10d, "ROUGH_JADE_GEM", 10d, flawed, 8888d);
            var instant = Map.of(ruby, 30000d, jade, 64000d, flawless, 2500000d, "ROUGH_JADE_GEM", 10d);
            field.set(null, ctor.newInstance(instant, offers, Map.of(), 1L));
            bucket.getSessionItems().putAll(raw);
            bucket.getTotalItems().putAll(raw);
            bucket.setSessionElapsedSeconds(1800);
            bucket.setTotalElapsedSeconds(3600);
            data.setViewMode("SESSION");
            data.setPriceMode("SELL_OFFER");
            var view = ledger.view(Activity.MINING, "Mining");
            require(view.getItems().size() == 4, "gem tiers or families incorrectly combined");
            var fine = view.getItems().stream().filter(it -> it.getKey().equals(ruby)).findFirst().orElseThrow();
            require(fine.getValue() == 120000 && fine.getAmount() == 3 && !fine.getFine().getStacks().containsKey(rough) && fine.getFine().getStacks().get(flawed) == 80L, "whole Fine Ruby");
            require(view.getTotalValue() == 3152010 && view.getPerHour() == 6304020, "offer or hourly value");
            var row = SackForgeReview.method(ProfitOverlay.class, "row", ItemLine.class);
            String text = row.invoke(ProfitOverlay.INSTANCE, fine).toString();
            require(text.contains("3") && !text.contains("3.5") && text.contains("Fine Ruby"), "Fine row " + text);
            require(view.getItems().stream().anyMatch(it -> it.getKey().equals(rough) && it.getAmount() == 3200 && it.getValue() == 32000), "rough remainder");
            require(view.getItems().stream().anyMatch(it -> it.getKey().equals("ROUGH_JADE_GEM") && it.getAmount() == 1), "one rough lost");
            var detail = SackForgeReview.method(ProfitOverlay.class, "showDetail", ItemLine.class);
            for (String key : List.of(ruby, flawless, "MITHRIL_ORE")) {
                for (double value : new double[]{75000, 1000000, 1000001}) {
                    var line = new ItemLine(key, key, 1, value, value, null);
                    require(detail.invoke(ProfitOverlay.INSTANCE, line).equals(value > 1000000), "threshold " + key + value);
                }
            }
            var session = bucket.getSessionItems();
            session.clear();
            session.put(flawed, 79L);
            session.put(rough, 79L);
            var below = ledger.view(Activity.MINING, "Mining").getItems();
            require(below.size() == 2 && below.stream().allMatch(it -> it.getAmount() == 79 && it.getFine() == null), "premature conversion");
            session.put(rough, 80L);
            var exact = ledger.view(Activity.MINING, "Mining").getItems();
            require(exact.size() == 1 && exact.getFirst().getKey().equals(ruby) && exact.getFirst().getAmount() == 1, "mixed conversion");
            for (String tier : List.of(rough, flawed)) {
                long needed = tier.equals(rough) ? 6400L : 80L;
                session.clear();
                session.put(tier, needed - 1);
                var shortByOne = ledger.view(Activity.MINING, "Mining").getItems();
                require(shortByOne.size() == 1 && shortByOne.getFirst().getKey().equals(tier)
                    && shortByOne.getFirst().getAmount() == needed - 1, "retain " + tier);
                session.put(tier, needed);
                var converted = ledger.view(Activity.MINING, "Mining").getItems();
                require(converted.size() == 1 && converted.getFirst().getKey().equals(ruby)
                    && converted.getFirst().getAmount() == 1, "convert " + tier);
                session.put(tier, needed + 1);
                var remainder = ledger.view(Activity.MINING, "Mining").getItems();
                require(remainder.size() == 2 && remainder.stream().anyMatch(it -> it.getKey().equals(tier)
                    && it.getAmount() == 1), "remainder " + tier);
            }
            session.clear();
            session.putAll(raw);
            data.setViewMode("TOTAL");
            data.setPriceMode("INSTA_SELL");
            data.miningTypeBucket("Nucleus").getTotalItems().put(flawed, 40L);
            var all = ledger.view(Activity.MINING, BucketLedger.ALL);
            // Nucleus 40 Flawed must not spend Mining's remaining 3200 Rough.
            double separate = ledger.view(Activity.MINING,"Mining").getTotalValue()
                + ledger.view(Activity.MINING,"Nucleus").getTotalValue();
            require(all.getTotalValue() == separate && all.getItems().size() == 5, "all mining slices");
            require(all.getItems().stream().anyMatch(i -> i.getKey().equals(flawed) && i.getAmount() == 40), "nucleus remainder");
            require(ledger.typeSummary(Activity.MINING, BucketLedger.ALL).getFirst() == separate, "type summary");
            require(bucket.getSessionItems().equals(raw) && bucket.getTotalItems().equals(raw), "valuation changed ledger");
            data.slayerTypeBucket("Inferno Demonlord").getTotalItems().put("FLAWED_OPAL_GEM", 80L);
            var slayer = ledger.view(Activity.SLAYER, "Inferno Demonlord");
            require(slayer.getItems().getFirst().getKey().equals("FLAWED_OPAL_GEM"), "non-mining conversion");
            System.out.println("GEMS PASS | " + text + " | session=3152010 hourly=6304020 totalAll=" + separate);
        } finally {
            field.set(null, original);
        }
    }
}
