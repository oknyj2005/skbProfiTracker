import com.skbprofitracker.items.ItemTable;
import com.skbprofitracker.tracker.*;
import com.skbprofitracker.events.publishers.SacksItemPickupPublisher.SackBatch;
import com.skbprofitracker.events.publishers.SacksItemPickupPublisher.SackPickup;
import java.util.*;
import static com.skbprofitracker.utils.GuiUtils.*;

public class R2Compaction extends Recheck {
    static final String T = "TUNGSTEN", E = "ENCHANTED_TUNGSTEN";
    static int checks;
    static void mining() throws Exception { start(M); key = T; }
    static void expect(String label, String item, long expected) {
        long session = bucket.getSessionItems().getOrDefault(item, 0L);
        long total = bucket.getTotalItems().getOrDefault(item, 0L);
        if (session != expected || total != expected)
            throw new AssertionError(label+" "+item+" expected="+expected+" session="+session+" total="+total);
        checks++;
    }
    static SackPickup ore(String name, int amount) { return new SackPickup(name,amount,"Mining Sack"); }
    static void batch(List<SackPickup> plus, List<SackPickup> minus) throws Exception {
        s.queueSack(new SackBatch(plus,minus,5000,time,scope,1));
        stay(1000);
    }
    static void storageCases() throws Exception {
        mining();
        var buffer = s.getReconciliation().getBuffer();
        buffer.addRemoval(T,20,time-2000);
        buffer.addRemoval(T,120,time);
        var result = buffer.reconcileInventoryCompaction(T,1,160,0,time+200);
        if (result.getDirectRemoval()!=120 || result.getNewlyAddedInputs()!=40 ||
            buffer.takeCredit(T,20,time-100,k->null)!=0) throw new AssertionError("TT1 old FIFO entry");
        for (String name : List.of("Large Backpack (Slot #1)", "Ender Chest (1/9)")) {
            for (int initial : new int[]{0,120,160}) {
                mining();
                if (initial>0) {scan(200,initial,0); stay(1000);}
                open(name,initial,160-initial);
                inventory = Map.of(E,1);
                container = Map.of();
                stay(3000);
                expect(name+" compaction "+initial,E,0);
                expect(name+" raw "+initial,T,initial);
            }
            mining(); open(name,0,64);
            s.getContainers().click(1,1,T,64,time);
            scan(200,0,64); close(0);
            scan(200,3,0); scan(200,8,0); stay(3000);
            expect(name+" cancelled click",T,8);
            mining(); open(name,0,64);
            s.getContainers().click(1,1,T,64,time);
            scan(200,0,64); close(0);
            scan(200,64,0); stay(3000);
            expect(name+" cancelled click then equal new gain",T,64);
            mining(); scan(200,120,0); stay(1000);
            open(name,120,40);
            scan(200,0,0);
            inventory=Map.of(E,1);
            stay(3000);
            expect(name+" delayed compaction output",E,0);
            expect(name+" delayed raw",T,120);
        }
    }
    static void sackCases() throws Exception {
        mining();
        batch(List.of(ore("Hard Stone",200)),List.of(ore("Tungsten",160)));
        batch(List.of(ore("Enchanted Tungsten",1)),List.of());
        expect("mixed removals",E,0);
        expect("unrelated gain","HARD_STONE",200);
        mining();
        for (int i=0;i<2;i++) batch(List.of(),List.of(ore("Tungsten",80)));
        batch(List.of(ore("Enchanted Tungsten",1)),List.of());
        expect("two withdrawals",T,0); expect("two withdrawals",E,0);
        mining();
        batch(List.of(ore("Enchanted Mithril",1)),List.of(ore("Mithril",160),ore("Rough Jade Gemstone",6400)));
        batch(List.of(ore("Fine Jade Gemstone",1)),List.of());
        for (String tier:List.of("FINE","FLAWED","ROUGH")) expect("tiered pool",tier+"_JADE_GEM",0);
        mining(); key="COAL"; open("Mining Sack",0,0); scan(200,10,0); close(10);
        batch(List.of(ore("Enchanted Mithril",1)),List.of(ore("Mithril",160),ore("Coal",10)));
        stay(3000); expect("compaction with independent withdrawal","COAL",0);
        for (boolean all : new boolean[]{true,false}) {
            mining();
            batch(List.of(ore("Enchanted Mithril",1)),List.of(ore("Mithril",160),ore("Tungsten",160)));
            BucketLedger.INSTANCE.reset(new TrackerViewTarget(Activity.MINING,"Mining",
                all ? TrackerViewMode.TOTAL : TrackerViewMode.SESSION,scope));
            stay(5100);
            batch(List.of(ore("Enchanted Tungsten",1)),List.of());
            expect("reset total="+all,E,all?1:0);
        }
    }
    static void rewardCases() throws Exception {
        for (int window : new int[]{5000,0}) {
            mining(); s.getReconciliation().noteMiningReward(T,160,time);
            stay(window+2000);
            s.queueSack(new SackBatch(List.of(ore("Tungsten",163)),List.of(),window,time,scope,1));
            stay(1000); expect("late reward window="+window,T,3);
        }
        mining(); s.getReconciliation().noteMiningReward(T,100,time);
        batch(List.of(ore("Tungsten",40),ore("Enchanted Tungsten",1)),List.of());
        expect("partial reward",T,100); expect("partial reward",E,0);
        mining(); s.getReconciliation().noteMiningReward("FLAWED_JADE_GEM",40,time);
        s.getReconciliation().noteMiningReward("ROUGH_JADE_GEM",3200,time);
        batch(List.of(ore("Fine Jade Gemstone",1)),List.of());
        for (String tier:List.of("FINE","FLAWED","ROUGH")) expect("tiered reward",tier+"_JADE_GEM",0);
        mining(); s.getReconciliation().noteMiningReward(T,100,time);
        inventory=Map.of(E,1); stay(2000);
        expect("inventory mixed reward",T,60); expect("inventory mixed reward",E,0);
    }
    static void forgeCases() throws Exception {
        mining(); scan(200,16,0); stay(1000);
        s.getForge().noteProcessConfirmed(time);
        batch(List.of(),List.of(ore("Tungsten",16)));
        expect("Forge preserves earlier ore",T,16);
        mining(); s.getForge().noteProcessConfirmed(time);
        batch(List.of(),List.of(ore("Tungsten",16)));
        scan(200,3,0); stay(1500);
        expect("Forge leaves later ore",T,3);
    }
    public static void main(String[] args) throws Exception {
        ItemTable.INSTANCE.init();
        storageCases();
        sackCases();
        rewardCases();
        forgeCases();
        mining();
        s.queueSack(new SackBatch(List.of(),List.of(ore("Tungsten",160)),5000,time,scope,1));
        stay(200);
        BucketLedger.INSTANCE.reset(new TrackerViewTarget(Activity.MINING,"Mining",TrackerViewMode.TOTAL,scope));
        stay(5100);
        batch(List.of(ore("Enchanted Tungsten",1)),List.of());
        expect("pre-reset queued withdrawal cannot seed a new pool",E,1);
        System.out.println("R2Compaction passed "+checks+" ledger assertions");
    }
}
