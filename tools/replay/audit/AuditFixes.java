import com.skbprofitracker.capture.*;
import com.skbprofitracker.environment.*;
import com.skbprofitracker.events.models.*;
import com.skbprofitracker.events.publishers.*;
import com.skbprofitracker.items.ItemTable;
import com.skbprofitracker.tracker.*;
import com.skbprofitracker.utils.WorldUtils;
import com.skbprofitracker.utils.data.PersistentDataManager;
import static com.skbprofitracker.events.publishers.SacksItemPickupPublisher.*;
import static com.skbprofitracker.utils.GuiUtils.time;
import java.util.*;

public class AuditFixes extends Recheck {
    static final String INFERNO = "Inferno Demonlord";
    static final String FRAGMENT = "INFERNO_FRAGMENT";
    static final String GUMMY = "REHEATED_GUMMY_POLAR_BEAR";
    static final String UMBER = "ENCHANTED_UMBER";
    static void expect(String test, Object actual, Object wanted) {
        n++;
        boolean ok = Objects.equals(actual, wanted);
        if (!ok) failed++;
        System.out.println((ok?"OK ":"FAIL ")+test+" actual="+actual+" expected="+wanted);
    }
    static long qty(String item) { return bucket.getTotalItems().getOrDefault(item,0L); }
    static boolean review(PickupJournal.ReviewReason reason) {
        return s.getReconciliation().getJournal().reviewSummary().stream().anyMatch(r->r.getFirst()==reason);
    }
    static void phaseOne() throws Exception {
        for (String outcome : List.of(del,dbl)) {
            start(D); helmet(false); chat(normal); stay(2300);
            ActivityBucket.INSTANCE.setPaused(true); chat(outcome); stay(200);
            expect("no mutation during pause",qty(D),1L);
            ActivityBucket.INSTANCE.setPaused(false); stay(200);
            expect("resume "+outcome,qty(D),outcome.equals(del)?0L:2L);
            start(D); ActivityBucket.INSTANCE.setPaused(true); chat(normal); chat(outcome); stay(200);
            ActivityBucket.INSTANCE.setPaused(false); chat(normal); stay(2400);
            expect("paused message cannot affect the next announcement",qty(D),1L);
        }
        start(D); chat(normal); chat(normal); stay(2300);
        ActivityBucket.INSTANCE.setPaused(true); chat(del); stay(200); ActivityBucket.INSTANCE.setPaused(false); stay(200);
        expect("ambiguous pause",qty(D),2L);
        start(D); chat(normal); stay(2300);
        ActivityBucket.INSTANCE.setPaused(true); chat(normal); chat(del); stay(200); ActivityBucket.INSTANCE.setPaused(false); stay(200);
        expect("paused independent drop cannot delete an older drop",qty(D),1L);
        for (String item:List.of(D,"POINTY_EYE","EVER_REGENERATING_HEART","SHARD_PACKMASTER",
                FRAGMENT,"SVEN_FRAGMENT","REVENANT_FRAGMENT","TARANTULA_FRAGMENT","VOIDGLOOM_FRAGMENT")) {
            start(D);
            String type = item.equals(D)||item.equals(FRAGMENT) ? INFERNO :
                    item.startsWith("REVENANT") ? "Revenant Horror" : item.startsWith("TARANTULA") ?
                    "Tarantula Broodfather" : item.startsWith("VOIDGLOOM") ? "Voidgloom Seraph" : "Sven Packmaster";
            s.queueInventory(item,1,time,new ActivityBucket.PickupTarget(Activity.SLAYER,type,scope),false,true,0);
            stay(4000);
            var b=PersistentDataManager.INSTANCE.getActiveData().slayerTypeBucket(type);
            expect("confirmed without notice "+item,b.getSessionItems().getOrDefault(item,0L),1L);
            expect("total without notice "+item,b.getTotalItems().getOrDefault(item,0L),1L);
        }
        start(D); scan(200,1,0); stay(3300); chat(normal); stay(3000);
        expect("late announcement does not double",qty(D),1L);
        start(D); open("Chest",0,1); scan(200,1,0); close(1); stay(4000);
        expect("chest is not a dice drop",qty(D),0L);
        start(D); s.queueInventory(D,1,time,null,false,true,0); stay(4000);
        expect("no active slice",qty(D),0L);
        expect("unattributed pickup has review",review(PickupJournal.ReviewReason.DROP),true);
        for (boolean warp:new boolean[]{false,true}) {
            start(D); helmet(true); chat("RARE DROP! Inferno Fragment (2% Chance)"); stay(2300);
            if(warp) s.onWorldChanged(time);
            s.queueSack(new SackBatch(List.of(new SackPickup("Inferno Fragment",1,"Slayer Sack")),List.of(),5000,time,scope,1));
            stay(3400); expect("fragment in sack warp="+warp,qty(FRAGMENT),1L);
            start(D); helmet(true); chat("You picked up all items from your item stash!"); chat(normal);
            chat("One or more items didn't fit in your inventory and were added to your item stash!");
            stay(1000); chat("From stash: High Class Archfiend Dice"); chat("You picked up 1 item from your item stash!");
            if(warp) s.onWorldChanged(time);
            stay(4000); expect("proven recovery warp="+warp,qty(D),1L);
        }
        start(D); helmet(true); chat(normal); stay(2300); s.onWorldChanged(time);
        scan(200,1,0); stay(3000); chat(del); stay(400);
        expect("old deletion leaves independent new world drop",qty(D),1L);
        helmet(false);
    }
    static void deliveryEdges() throws Exception {
        start(D); helmet(false); chat(normal); chat(del); scan(200,1,0); stay(4000);
        expect("deleted drop cannot be restored by its late inventory echo",qty(D),0L);
        start(D); scan(200,1,0); stay(1000);
        chat("[Bazaar] Bought 1x High Class Archfiend Dice for 10,000 coins!"); stay(3200);
        expect("late purchase before arrival fallback",qty(D),0L);
        start(D); scan(200,1,0); stay(1000);
        chat("From stash: High Class Archfiend Dice"); chat("You picked up 1 item from your item stash!"); stay(3200);
        expect("late old stash before arrival fallback",qty(D),0L);
        start(D); key=FRAGMENT; scan(200,1,0); stay(750);
        s.queueSack(new SackBatch(List.of(),List.of(new SackPickup("Inferno Fragment",1,"Slayer Sack")),5000,time,scope,1));
        stay(3200); expect("withdrawal before arrival fallback",qty(FRAGMENT),0L);
        start(D); chat(normal); stay(2400); ActivityBucket.INSTANCE.setPaused(true); chat(del); stay(70000);
        ActivityBucket.INSTANCE.setPaused(false); stay(200);
        expect("long pause retains accepted correction",qty(D),0L);
        start(D); helmet(true); chat(normal); stay(2400); s.onWorldChanged(time);
        stay(5400); scan(200,1,0); stay(3500);
        expect("independent new-world delivery",qty(D),1L);
        start(D); helmet(false); s.queueInventory(D,1,time,new ActivityBucket.PickupTarget(Activity.SLAYER,"Sven Packmaster",scope),false,true,0);
        stay(4000); expect("wrong slice does not backfill",qty(D),0L);
        expect("wrong slice review",review(PickupJournal.ReviewReason.DROP),true);
        start(D); open("Mining Sack",0,0); scan(200,1,0); close(1); stay(4000);
        expect("sack GUI move excluded",qty(D),0L);
    }
    static void phaseTwo() throws Exception {
        for (int mode=0;mode<3;mode++) for (int delay : new int[]{0,1000,3300}) {
            start(M); scan(200,6,0); scan(200,10,0); stay(800);
            chat(buy.replace("10x","5x")+"!");
            if (mode==1 && !BucketLedger.INSTANCE.reset(new TrackerViewTarget(Activity.MINING,"Mining",TrackerViewMode.SESSION,scope)))
                throw new AssertionError("reset failed");
            if (mode==2) { sack(-4); sack(-6); stay(800); }
            stay(delay);
            long before=qty(M);
            sack(5);stay(800);
            expect("dispute mode="+mode+" delay="+delay,qty(M)-before,mode==0?5L:0L);
            if (mode!=0) expect("resolved purchase",review(PickupJournal.ReviewReason.DELIVERY),false);
        }
        var cls=ActivityBucket.class;
        for (boolean active:new boolean[]{true,false}) {
            start(D);GameplayAudit.set(cls,"closedAtMs",System.currentTimeMillis());
            GameplayAudit.set(cls,"world","Hub");GameplayAudit.set(cls,"zone","Village");
            GameplayAudit.set(WorldUtils.class,"cachedWorldName","Hub");
            GameplayAudit.set(WorldUtils.class,"cachedZoneName","Village");
            var lines=active?List.of("Slayer Quest",INFERNO+" IV"):List.<String>of();
            CostLedger.INSTANCE.onConsumableUsed(GUMMY,1);
            var tick=SackForgeReview.method(cls,"onTick",ClientTickEvent.class);
            tick.invoke(ActivityBucket.INSTANCE,new ClientTickEvent(lines));
            expect("Village tail quest="+active,bucket.getSessionCosts().getOrDefault(GUMMY,0L),0L);
            GameplayAudit.set(WorldUtils.class,"cachedWorldName","Crimson Isle");
            GameplayAudit.set(WorldUtils.class,"cachedZoneName","Smoldering Tomb");
            for(int i=0;i<2;i++)tick.invoke(ActivityBucket.INSTANCE,new ClientTickEvent(List.of("Slayer Quest",INFERNO+" IV")));
            expect("valid region charges once",bucket.getSessionCosts().getOrDefault(GUMMY,0L),1L);
        }
        for (int mode=0;mode<4;mode++) {
            start(M);
            if(mode==0 || mode==2)s.getTransfers().toSacks(time,Map.of(UMBER,7));
            if(mode!=2)s.getTransfers().toSacks(time,Map.of());
            if(mode==1)s.getTransfers().toSacks(time,Map.of(UMBER,7));
            s.queueSack(new SackBatch(List.of(new SackPickup("Enchanted Umber",7,"Mining Sack"),
                new SackPickup("Enchanted Mithril",5,"Mining Sack")),List.of(),5000,time,scope,1));
            stay(900);
            expect("known transfer "+mode,qty(UMBER),0L);
            expect("mixed transfer "+mode,qty(M),mode==2?5L:0L);
            expect("mixed review "+mode,review(PickupJournal.ReviewReason.STASH_MIXED),mode!=2);
            sack(3);stay(800);expect("next independent sack",qty(M),mode==2?8L:3L);
        }
    }

    static void phaseThree() throws Exception {
        var corpse = (ChatLootBlock)SackForgeReview.field(CorpseLootPublisher.class,"block").get(null);
        var nucleus = (ChatLootBlock)SackForgeReview.field(NucleusLootPublisher.class,"block").get(null);
        var last = SackForgeReview.field(ChatLootBlock.class,"lastLineMs");
        var active = SackForgeReview.field(ChatLootBlock.class,"activeScope");
        start(M);
        corpse.onChat("  UMBER CORPSE LOOT!");
        long before=System.currentTimeMillis()-9500;
        last.setLong(corpse,before);
        corpse.onChat("ordinary chat");
        expect("chat cannot extend loot deadline",last.getLong(corpse),before);
        corpse.onChat("  VANGUARD CORPSE LOOT!");
        corpse.onChat("\u25ac".repeat(64));
        var b=GameplayAudit.mining(ActivityBucket.MINING_CORPSE);
        expect("replacement header opens second corpse",b.getSessionCorpses(),2L);
        expect("first corpse key",b.getSessionCosts().getOrDefault("UMBER_KEY",0L),1L);
        expect("second corpse key",b.getSessionCosts().getOrDefault("SKELETON_KEY",0L),1L);
        corpse.onChat("  LAPIS CORPSE LOOT!");
        last.setLong(corpse,System.currentTimeMillis()-11000);
        corpse.onChat("    Suspicious Scrap x3");
        expect("stale block cannot capture an item",b.getSessionItems().getOrDefault("SUSPICIOUS_SCRAP",0L),0L);
        for (boolean hasChat : new boolean[]{false,true}) {
            start(M);
            var state=(ConnectionState<?>)SackForgeReview.field(pub,"inFlight").get(null);
            state.clear();
            GameplayAudit.set(pub,"isInventoryLoaded",false);
            if(hasChat)chat("ordinary server chat");
            SackForgeReview.method(pub,"onGuiClosed",GuiClosedEvent.class).invoke(inv,new GuiClosedEvent("Bazaar",scope,false));
            var flight=state.get(scope);
            var ctx=flight==null?null:(BazaarInventoryContext)SackForgeReview.field(flight.getClass(),"bazaar").get(flight);
            expect("pre-stable Bazaar close chat="+hasChat,ctx!=null&&ctx.justClosed(time),true);
            expect("sign grace expires",ctx!=null&&ctx.justClosed(time+1500),false);
        }
        start(M);
        CorpseLootPublisher.INSTANCE.init();
        NucleusLootPublisher.INSTANCE.init();
        corpse.onChat("  UMBER CORPSE LOOT!");
        nucleus.onChat("  CRYSTAL NUCLEUS LOOT BUNDLE");
        expect("corpse active",active.get(corpse),scope);
        expect("nucleus active",active.get(nucleus),scope);
        com.skbprofitracker.events.EventBus.INSTANCE.publish(new WorldChangedEvent());
        expect("corpse closed on warp",active.get(corpse),null);
        expect("nucleus closed on warp",active.get(nucleus),null);
        var next=GameplayAudit.mining(ActivityBucket.MINING_CORPSE);
        expect("key survives same-scope warp",next.getSessionCosts().getOrDefault("UMBER_KEY",0L),1L);
        corpse.onChat("    Suspicious Scrap x3");
        expect("no leaked reward after warp",next.getSessionItems().getOrDefault("SUSPICIOUS_SCRAP",0L),0L);
    }

    public static void main(String[] args)throws Exception {
        ItemTable.INSTANCE.init();
        int phase=Integer.parseInt(args[0]);
        phaseOne();
        deliveryEdges();
        if(phase>=2)phaseTwo();
        if(phase>=3)phaseThree();
        System.out.printf("AUDIT %d FAIL %d%n",n,failed);
        if(failed!=0)throw new AssertionError("audit regressions");
    }
}
