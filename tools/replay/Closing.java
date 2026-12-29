import com.skbprofitracker.events.EventBus;
import com.skbprofitracker.events.models.GameClosedEvent;
import com.skbprofitracker.events.publishers.PickupSettlement;
import com.skbprofitracker.environment.TrackingScopeClosing;
import com.skbprofitracker.items.ItemTable;
import static com.skbprofitracker.utils.GuiUtils.time;

// Exercise the event hooks with an in-memory store. A second close must be a no-op.
public class Closing extends Permutations {
    public static void main(String[] args) throws Exception {
        ItemTable.INSTANCE.init();
        PickupSettlement.INSTANCE.registerFinalSettlement();
        for (boolean disconnect : new boolean[]{false,true}) {
            start(M);
            bz(10);
            scan(200,18,0);
            notice();
            if (disconnect) EventBus.INSTANCE.publish(new TrackingScopeClosing(scope));
            else EventBus.INSTANCE.publish(new GameClosedEvent());
            assertResult("final mixed disconnect="+disconnect,3);
            s.finish(time+1000);
            s.tick(time+3000,()->false);
            assertResult("idempotent disconnect="+disconnect,3);
        }
        start(M);
        scan(200,4,0);
        s.finish(time+50);
        assertResult("unconfirmed inventory never forced",0);
        start(M);
        scan(200,4,0);
        s.finish(time+700);
        assertResult("eligible inventory at close",4);
        var previous=s;
        start(M);
        previous.finish(time+900);
        assertResult("stale close",0);
        System.out.printf("TOTAL %d FAIL %d%n",n,failed);
        if(failed!=0 || n!=7)throw new AssertionError("closing");
    }
}
