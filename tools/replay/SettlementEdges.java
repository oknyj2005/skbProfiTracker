import com.skbprofitracker.items.ItemTable;
import java.util.Map;
import static com.skbprofitracker.utils.GuiUtils.*;

/** Independent replay of split Forge delivery and delayed inventory conversion. */
public class SettlementEdges extends ReportChecks {
    static void both(String label, String item, long expected) {
        expect(label+" session",qty(item),expected);
        expect(label+" total",bucket.getTotalItems().getOrDefault(item,0L),expected);
    }

    static void forgeEdges() throws Exception {
        start(M); forge(4); close(0); scan(200,2,0); stay(24000);
        sack(5); stay(3000);
        both("early 2 then late 2+3", M, 3);

        start(M); forge(4); scan(1000,2,4); stay(2400);
        both("before slot confirmation", M, 2);
        scan(200,2,0); close(2); stay(1000);
        sack(2); stay(3000);
        both("slot confirmation after provisional credit", M, 0);
        scan(200,4,0); stay(3000);
        both("fresh after slot confirmation", M, 2);

        start(M); forge(4); close(0); scan(1000,2,0); stay(3000);
        scan(200,4,0); stay(3000);
        both("two separated inventory deliveries", M, 0);

        start(M); forge(4); close(0); scan(1000,2,0); stay(3000);
        s.getReconciliation().getDeliveries().resolveClaim(M,false,time);
        scan(200,4,0); stay(3000);
        both("cancelled slot cannot pair two real gains",M,4);

        start(M); forge(4); close(0); scan(1000,2,0); stay(3000);
        chat(buy.replace("10x","2x")+"!"); scan(200,4,0); stay(3000);
        both("separate Bazaar receipt wins",M,2);

        start(M); forge(4); close(0); scan(200,2,0); stay(36000);
        sack(5); stay(3000);
        both("expired split leaves later drop intact",M,5);

        start(M); forge(4); close(0); scan(1000,2,0); stay(5200);
        scan(200,4,0); stay(3000);
        both("same-channel coincidence outside grace",M,4);
    }

    static void conversions() throws Exception {
        mining(); bag(Map.of(T,160),1200); bag(Map.of(),800);
        bag(Map.of(E,2),1200);
        both("prior raw remains credited",T,160);
        both("one old and one new product",E,1);
        bag(Map.of(E,3),1400);
        both("unrelated next product",E,2);
        var b = new com.skbprofitracker.capture.CaptureBuffer();
        b.addRemoval(T,100,1000); b.addRemoval(T,90,1100);
        b.addRemoval(T,160,1200,true); b.addRemoval(T,160,3000);
        expect("one whole recipe only",b.takeCredit(E,3,2000,k->new kotlin.Pair<>(T,160)),2);
        expect("raw remainder preserved",b.takeCredit(T,31,2000,k->null),1);
        expect("future removal still available",b.takeCredit(E,1,3100,k->new kotlin.Pair<>(T,160)),0);
    }

    public static void main(String[] args) throws Exception {
        ItemTable.INSTANCE.init();
        forgeEdges();
        conversions();
        for (int delay : new int[]{0,50}) {
            start(M); scan(200,6,0); scan(200,10,0); stay(800);
            chat(buy.replace("10x","5x")+"!");
            stay(delay); sack(5); stay(4000);
            both("disputed purchase then independent Sack delay="+delay,M,15);
            var reasons = s.getReconciliation().getJournal().reviewSummary();
            expect("delivery dispute retained "+delay, reasons.stream().anyMatch(row ->
                row.getFirst() == com.skbprofitracker.capture.PickupJournal.ReviewReason.DELIVERY) ? 1 : 0,1);
        }
        if(errors!=0) throw new AssertionError(errors+" mismatches");
        System.out.println("Settlement edges PASS");
    }
}
