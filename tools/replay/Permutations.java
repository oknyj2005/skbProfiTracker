import com.skbprofitracker.items.ItemTable;
import com.skbprofitracker.capture.PickupJournal;
import java.util.*;

// The oracle knows only what was actually mined. Every delivery has a matching signed receipt.
// Each run also verifies the next unrelated Sack gain and the unspent evidence, not just net items.
public class Permutations extends Follow {
    static void assertResult(String label, int expected) throws Exception {
        var rec = s.getReconciliation();
        long max = SackForgeReview.field(PickupJournal.class, "evidenceSequence").getLong(rec.getJournal());
        long live = 0;
        for (long id = 1; id <= max; id++)
            live += rec.getDeliveries().balance(id) + s.getTransfers().balance(M, id);
        var session = bucket.getSessionItems().getOrDefault(M, 0L);
        var total = bucket.getTotalItems().getOrDefault(M, 0L);
        boolean ok = session == expected && total == expected && live == 0 &&
            rec.getJournal().reviewSummary().stream().noneMatch(pair -> pair.getFirst().getInvariant());
        n++;
        if (!ok) failed++;
        System.out.printf("CHECK|%s|%d|%d|%d|%d|%s%n",label,expected,session,total,live,ok?"pass":"diff");
    }
    static void replay(int index, List<Integer> orders, List<Integer> stacks, int phase, int fresh) throws Exception {
        start(M);
        int quantity = 0;
        if (phase == 0) for (int q : orders) receipt(q);
        for (int size : stacks) {
            quantity += size;
            scan(200,quantity,0);
        }
        if (phase == 2) stay(650);
        if (phase != 0) for (int q : orders) { receipt(q); stay(100); }
        stay(3200);
        String label = index+" orders="+orders+" stacks="+stacks+" phase="+phase;
        assertResult(label+" initial",fresh);
        sack(3);stay(800);
        assertResult(label+" subsequent",fresh+3);
    }
    static void receipt(int q)throws Exception { if(q>0) bz(q);else pickup(-q); }
    public static void main(String[] args) throws Exception {
        ItemTable.INSTANCE.init();
        Random random = new Random(12132026L);
        for(int i=0;i<100;i++){
            int a=2+random.nextInt(63), b=2+random.nextInt(63);
            List<Integer> receipts = switch(i%4){
                case 0 -> List.of(a,b);
                case 1 -> List.of(-a,-b);
                default -> List.of(a,-b);
            };
            int fresh=i%4==3?1:0;
            int sum=a+b+fresh;
            int cut=1+random.nextInt(sum-1);
            List<Integer> stacks = i%3==0 ? List.of(sum): List.of(cut,sum-cut);
            for(int phase=0;phase<=2;phase++){
                replay(i,receipts,stacks,phase,fresh);
                replay(i,List.of(receipts.get(1),receipts.get(0)),stacks,phase,fresh);
            }
        }
        System.out.printf("TOTAL %d FAIL %d%n",n,failed);
    }
}
