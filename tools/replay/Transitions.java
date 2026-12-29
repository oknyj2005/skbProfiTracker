import com.skbprofitracker.items.ItemTable;
import com.skbprofitracker.tracker.ActivityBucket;
import static com.skbprofitracker.utils.GuiUtils.time;

/** The old-world snapshot is complete, even though its delivery timer hasn't fired. */
public class Transitions extends Permutations {
    public static void main(String[] args) throws Exception {
        ItemTable.INSTANCE.init();
        for (boolean gui : new boolean[]{false,true}) {
            for (boolean paused : new boolean[]{false,true}) {
                for (int elapsed : new int[]{0,400,2400}) {
                    start(M);
                    bz(10);
                    if (gui) open("Material Stash",0,5);
                    scan(200,18,0);
                    notice();
                    if (paused) ActivityBucket.INSTANCE.setPaused(true);
                    stay(elapsed);
                    s.onWorldChanged(time);
                    ActivityBucket.INSTANCE.setPaused(false);
                    stay(5400);
                    sack(3);
                    stay(800);
                    assertResult("warp mixed gui="+gui+" paused="+paused+" elapsed="+elapsed, paused?3:6);
                }
            }
        }
        // No visible inventory arrival. Keep a directed receipt for the delayed Sack report.
        start(M);
        chat(buy+" into your sacks!");
        s.onWorldChanged(time);
        stay(5400);
        sack(13);
        stay(800);
        assertResult("direct Sack after warp",3);

        // Never transfer pending state into a new connection.
        start(M);
        bz(10);
        var old=s;
        start(M);
        old.onWorldChanged(time);
        old.tick(time+4000,()->true);
        scan(200,10,0);
        stay(3000);
        assertResult("next connection unaffected",10);
        System.out.printf("TOTAL %d FAIL %d%n",n,failed);
    }
}
