import com.skbprofitracker.tracker.*;
import com.skbprofitracker.items.ItemTable;
import com.skbprofitracker.events.publishers.SacksItemPickupPublisher.*;
import java.util.*;
import static com.skbprofitracker.utils.GuiUtils.*;

/** Audit R2. Replay with the reset fixture and the normal four-tick scanner. */
public class R2Stash extends Recheck {
    static final String T = "TUNGSTEN", E = "ENCHANTED_TUNGSTEN";
    static final String all = "You picked up all items from your material stash!";
    static final String from = "From stash: Tungsten";
    static int errors, tests;

    static void mining() throws Exception { start(M); key = T; }
    static void pickup() throws Exception { chat(from); chat(all); }
    static void recovery() throws Exception {
        chat(all); stay(3200);
        chat("One or more items didn't fit in your inventory and were added to your material stash!");
    }
    static void expect(String label, String k, long n) {
        long session = bucket.getSessionItems().getOrDefault(k, 0L);
        long total = bucket.getTotalItems().getOrDefault(k, 0L);
        if (session != n || total != n) errors++;
        tests++;
        System.out.printf("R2 %s %s: got=%d/%d want=%d%n", label, k, session, total, n);
    }
    static void batch(String name, int amount) throws Exception {
        s.queueSack(new SackBatch(List.of(new SackPickup(name,amount,"Mining Sack")), List.of(),5000,time,scope,1));
        stay(1000);
    }
    static void resetSession() {
        if (!BucketLedger.INSTANCE.reset(new TrackerViewTarget(Activity.MINING,"Mining",TrackerViewMode.SESSION,scope)))
            throw new AssertionError("reset failed");
    }
    public static void main(String[] args) throws Exception {
        ItemTable.INSTANCE.init();
        mining(); pickup(); inventory = Map.of(T,40,E,1); stay(3000);
        expect("S1 remainder",T,0); expect("S1 product",E,0);
        mining(); pickup(); scan(200,128,0); scan(200,200,0); stay(2000);
        expect("S1 split",T,0);
        mining(); recovery(); pickup(); inventory = Map.of(E,1); stay(3000);
        expect("S1 overflow",E,1);
        mining(); scan(200,200,0); stay(650); pickup(); scan(350,264,0); stay(3000);
        expect("S1 late",T,64);

        mining(); s.getReconciliation().noteManualDeposit(T,64,time);
        s.observeStash(Map.of(T,1),time,true); s.transferStash(time);
        batch("Tungsten",64); batch("Tungsten",5000); expect("S2 zero",T,0);
        mining(); s.observeStash(Map.of(T,1),time,true); s.transferStash(time);
        batch("Tungsten",100); batch("Tungsten",5000); expect("S2 unmeasured review",T,0);
        if (s.getReconciliation().getJournal().reviewSummary().isEmpty()) throw new AssertionError("missing icon review");
        stay(2400); batch("Tungsten",17); expect("S2 after icon",T,17);
        mining(); s.observeStash(Map.of(T,5000),time,true,Set.of(T),false); s.transferStash(time);
        batch("Tungsten",100); batch("Tungsten",5000); expect("S2 measured",T,100);
        mining(); s.observeStash(Map.of(T,1),time,true,null,true); s.transferStash(time);
        batch("Tungsten",5000); batch("Umber",3000); expect("S2 paged","UMBER",0);

        for (boolean gui : List.of(false,true)) {
            mining(); if (gui) open("Material Stash",0,0);
            inventory = Map.of(E,10); stay(200); stay(gui ? 700 : 650);
            chat(from); chat("You picked up 1,600 items from your material stash!"); stay(3200);
            expect("S3 gui="+gui,E,0);
        }
        for (boolean recover : List.of(false,true)) {
            mining(); if (recover) recovery();
            scan(200,3,0); stay(800); scan(200,8,0); scan(200,10,0); stay(650);
            chat(from); chat("You picked up 5 items from your material stash!"); stay(4000);
            expect("S4 overflow="+recover,T,recover ? 10 : 5);
        }
        mining(); scan(200,50,0); stay(200); resetSession(); stay(100); pickup(); stay(700);
        scan(200,100,0); stay(3000); expect("L2 all",T,50);
        start(M); open("Bazaar",0,0); close(0); scan(1600,10,0); stay(200); resetSession();
        stay(100); chat(buy+"!"); stay(2500); scan(200,20,0); stay(3000); expect("L2 market",M,10);
        if (errors > 0) throw new AssertionError("R2Stash failures: " + errors);
        System.out.println("TOTAL " + tests + " FAIL 0");
    }
}
