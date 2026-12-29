import com.skbprofitracker.items.ItemTable;

// All permutations of three inventory packets and two independent system receipts.
// Tick between every event, including between both receipts. No change in provenance.
public class Ordering extends Permutations {
    static void visit(String prefix, String rest) throws Exception {
        if (!rest.isEmpty()) {
            for (int i=0; i<rest.length(); i++)
                visit(prefix + rest.charAt(i), rest.substring(0,i) + rest.substring(i+1));
            return;
        }
        for (int interval : new int[]{200,400}) {
            start(M);
            int bag = 0;
            for (char event : prefix.toCharArray()) {
                if (event == 'B' || event == 'S') {
                    stay(interval);
                    if (event=='B') bz(10); else notice();
                } else {
                    bag += event - '0';
                    scan(interval, bag, 0);
                }
            }
            stay(3200);
            String test = prefix + " interval=" + interval;
            assertResult(test + " settled",0);
            sack(3); stay(800);
            assertResult(test + " fresh",3);
        }
    }
    public static void main(String[] args) throws Exception {
        ItemTable.INSTANCE.init();
        visit("", "645BS");
        System.out.printf("TOTAL %d FAIL %d%n", n, failed);
    }
}
