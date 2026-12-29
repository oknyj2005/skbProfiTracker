import com.skbprofitracker.capture.PickupJournal;
import com.skbprofitracker.items.ItemTable;

public class ReceiptChecks extends CrossProbe {
    static void balances(int purchases, int stashLeft) throws Exception {
        var state = s.getReconciliation();
        long last = SackForgeReview.field(PickupJournal.class, "evidenceSequence").getLong(state.getJournal());
        int bought = 0, moved = 0;
        for (long id = 1; id <= last; id++) {
            bought += state.getDeliveries().balance(id);
            moved += s.getTransfers().balance(M, id);
        }
        if (bought != purchases || moved != stashLeft)
            throw new AssertionError("unspent BZ=" + bought + ", Stash=" + moved);
        if (state.getJournal().reviewSummary().stream().anyMatch(row -> row.getFirst().getInvariant()))
            throw new AssertionError("inconsistent receipt history");
    }

    static void reviewed() {
        if (s.getReconciliation().getJournal().reviewSummary().stream()
                .noneMatch(row -> row.getFirst() == PickupJournal.ReviewReason.DELIVERY))
            throw new AssertionError("expected ambiguous delivery review");
    }

    public static void main(String[] args) throws Exception {
        ItemTable.INSTANCE.init();
        for (boolean buyFirst : new boolean[]{true, false}) {
            start(M);
            scan(200, 6, 0); scan(200, 10, 0); scan(200, 15, 0); stay(800);
            if (buyFirst) chat(buy + "!");
            notice();
            if (!buyFirst) chat(buy + "!");
            balances(10, 5);
            scan(200, 18, 0);
            stay(350);
            balances(10, 5);
            stay(50);
            balances(0, 0);
            stay(600); sack(3);
            check("booked 6+4+5 then independent inventory and sack, BZ first=" + buyFirst, 6);
        }

        start(M);
        scan(200, 10, 0); stay(800); scan(200, 12, 0);
        notice(); chat(buy + "!");
        balances(0, 3);
        stay(1000); balances(0, 3);
        scan(200, 15, 0); balances(0, 0);
        sack(3); check("split pickup retains only its own remaining three", 3);

        for (int delay : new int[]{0, 2600}) {
            start(M);
            scan(200, 6, 0); scan(200, 10, 0); stay(800);
            chat(buy.replace("10x", "5x") + "!"); stay(delay);
            sack(3); check("ambiguous purchase protects independent sack lag=" + delay, 13);
            balances(0, 0); reviewed();
        }

        start(M);
        scan(200, 10, 0); stay(800);
        var revision = SackForgeReview.field(bucket.getClass(), "sessionRevision");
        revision.setLong(bucket, revision.getLong(bucket) + 1);
        bucket.getSessionItems().clear();
        scan(200, 15, 0); stay(800);
        notice(); chat(buy + "!"); stay(2400);
        balances(0, 0); reviewed();
        if (bucket.getSessionItems().getOrDefault(M, 0L) != 5 || bucket.getTotalItems().getOrDefault(M, 0L) != 15)
            throw new AssertionError("reversal crossed session reset");
        System.out.println("RESET PASS");
        if (failed != 0 || n != 5) throw new AssertionError("receipt checks");

        // Replay the original matrix unchanged and inspect live balances after every case.
        for (String order : new String[]{"merged", "stashThenBZ", "BZThenStash", "between",
                "split", "afterSettlement", "beforeScan", "splitNotice"}) {
            for (boolean gui : new boolean[]{true, false}) {
                for (int fresh : new int[]{0, 3}) {
                    for (boolean sack : new boolean[]{true, false}) {
                        cross(gui, order, fresh, sack);
                        balances(0, 0);
                    }
                }
            }
        }
        if (failed != 0 || n != 69) throw new AssertionError("matrix receipts");
        System.out.println("BALANCES 64 PASS");
    }
}
