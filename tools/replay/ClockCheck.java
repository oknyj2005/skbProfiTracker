import com.skbprofitracker.events.publishers.*;
import com.skbprofitracker.tracker.*;
import com.skbprofitracker.items.ItemTable;
import com.skbprofitracker.utils.data.*;
import com.skbprofitracker.environment.TrackingScope;
import java.util.*;
public class ClockCheck {
  static final String M="ENCHANTED_MITHRIL",D="HIGH_CLASS_ARCHFIEND_DICE";
  static TrackingScope scope;static PickupSettlement.Session s;
  static ActivityBucket.PickupTarget target;
  static void setup(boolean dice)throws Exception{
    var act=dice?Activity.SLAYER:Activity.MINING;
    scope=GameplayAudit.setup(dice?"Crimson Isle":"Dwarven Mines",dice?"Smoldering Tomb":"Royal Mines",act);
    s=PickupSettlement.INSTANCE.session(scope);target=new ActivityBucket.PickupTarget(act,dice?"Inferno Demonlord":"Mining",scope);
    var h=(PickupHistory<ActivityBucket.PickupTarget>)SackForgeReview.field(ActivityBucket.class,"bucketHistory").get(null);
    h.clear();h.record(scope,target,System.currentTimeMillis()-20000);
  }
  static void waitMs(int ms)throws Exception{
    long finish=System.nanoTime()+ms*1000000L;
    do{Thread.sleep(50);s.tick(System.currentTimeMillis(),()->true);}while(System.nanoTime()<finish);
  }
  static void gain(String k,int n){s.queueInventory(k,n,System.currentTimeMillis(),target,false,true,0);}
  static void print(String test,String k,int exp){
    var b=k.equals(M)?GameplayAudit.mining("Mining"):PersistentDataManager.INSTANCE.getActiveData().slayerTypeBucket("Inferno Demonlord");
    System.out.printf("REAL %s expected=%d Session=%d Total=%d%n",test,exp,b.getSessionItems().getOrDefault(k,0L),b.getTotalItems().getOrDefault(k,0L));
  }
  public static void main(String[]args)throws Exception{
    ItemTable.INSTANCE.init();
    setup(false);gain(M,5);waitMs(850);SackForgeReview.craftChat("From stash: Enchanted Mithril");SackForgeReview.craftChat("You picked up 5 items from your material stash!");waitMs(750);print("late stash",M,0);
    setup(false);gain(M,6);waitMs(200);gain(M,4);waitMs(950);SackForgeReview.craftChat("[Bazaar] Bought 10x Enchanted Mithril for 10,000 coins!");waitMs(750);print("split BZ",M,0);
    setup(false);s.queueSackCandidate(M,13,System.currentTimeMillis(),target);waitMs(2200);GameplayAudit.sack(" -10 items","Removed items:\n-10 Enchanted Mithril (Mining Sack)");print("late sack 10 plus 3",M,3);
    setup(false);s.observeStash(Map.of(M,10),System.currentTimeMillis(),true);s.observeStash(Map.of(),System.currentTimeMillis(),false);s.transferStash(System.currentTimeMillis());
    GameplayAudit.sack(" +6 items","Added items:\n+6 Enchanted Mithril (Mining Sack)");GameplayAudit.sack(" +4 items","Added items:\n+4 Enchanted Mithril (Mining Sack)");print("measured stash split",M,0);
    setup(true);GameplayAudit.set(SlayerDropPublisher.class,"wearingHelmet",(kotlin.jvm.functions.Function0<Boolean>)()->true);
    SlayerDropPublisher.INSTANCE.onServerChat(1,"CRAZY RARE DROP! (High Class Archfiend Dice) (+140\uE01A Magic Find)");waitMs(2250);gain(D,1);waitMs(2300);print("late dice",D,1);
  }
}
