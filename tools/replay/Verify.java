import com.skbprofitracker.events.publishers.*;
import com.skbprofitracker.items.ItemTable;
import com.skbprofitracker.utils.data.*;
import com.skbprofitracker.tracker.*;
import com.skbprofitracker.capture.RemovalVerdict;
import java.util.Map;
public class Verify {
    static void print(String label,BucketData b,String k,long expect){
        if(b.getSessionItems().getOrDefault(k,0L)!=expect || b.getTotalItems().getOrDefault(k,0L)!=expect)
            throw new AssertionError(label);
        System.out.printf("%s expected=%d session=%d total=%d%n",label,expect,b.getSessionItems().getOrDefault(k,0L),b.getTotalItems().getOrDefault(k,0L));
    }
    public static void main(String[] args)throws Exception{
        ItemTable.INSTANCE.init();
        String m="ENCHANTED_MITHRIL",raw="MITHRIL_ORE";
        for(boolean delete:new boolean[]{true,false}){
            var scope=GameplayAudit.setup("Crimson Isle","Smoldering Tomb",Activity.SLAYER);
            var s=PickupSettlement.INSTANCE.session(scope);
            String key="HIGH_CLASS_ARCHFIEND_DICE",slayer="Inferno Demonlord";
            SlayerDropPublisher.INSTANCE.onServerChat(1,"CRAZY RARE DROP! (High Class Archfiend Dice) (+140\uE01A Magic Find)");
            SlayerDropPublisher.INSTANCE.onServerChat(2,delete?"WOMP WOMP! You just DELETED a High Class Archfiend Dice!":"JACKPOT! You just DOUBLED a High Class Archfiend Dice!");
            if(!delete)s.queueInventory(key,2,System.currentTimeMillis(),new ActivityBucket.PickupTarget(Activity.SLAYER,slayer,scope),false,true,0);
            Thread.sleep(700);s.settleInventory(System.currentTimeMillis());
            var diceBucket = PersistentDataManager.INSTANCE.getActiveData().slayerTypeBucket(slayer);
            if(diceBucket.getTotalItems().getOrDefault(key,0L)!=0L) throw new AssertionError("premature dice credit");
            Thread.sleep(1450);
            s.tick(System.currentTimeMillis(),()->false);
            print(delete?"deleted":"doubled",PersistentDataManager.INSTANCE.getActiveData().slayerTypeBucket(slayer),key,delete?0:2);
        }
        var scope=GameplayAudit.setup("Dwarven Mines","Royal Mines",Activity.MINING);
        var s=PickupSettlement.INSTANCE.session(scope);
        GameplayAudit.inventoryGain(scope,raw,140);
        long at=System.currentTimeMillis();
        Thread.sleep(2);
        SackForgeReview.method(InventoryItemPickupPublisher.class,"recordInventoryRemovals",Map.class,Map.class,RemovalVerdict.class,String.class,boolean.class,long.class,boolean.class,boolean.class,boolean.class)
            .invoke(InventoryItemPickupPublisher.INSTANCE,Map.of(raw,140),Map.of(raw,10,m,1),RemovalVerdict.COST_AND_CREDIT,null,false,at,false,false,false);
        s.queueInventory(m,1,at,new ActivityBucket.PickupTarget(Activity.MINING,"Mining",scope),false,true,130);
        Thread.sleep(700);s.settleInventory(System.currentTimeMillis());
        var b=GameplayAudit.mining("Mining");print("raw",b,raw,170);print("product",b,m,0);
        scope=GameplayAudit.setup("Dwarven Mines","Royal Mines",Activity.MINING);
        GameplayAudit.inventoryGain(scope,m,2);
        GameplayAudit.sack(" -10 items","Removed items:\n-10 Enchanted Mithril (Mining Sack)");
        print("withdrawal missing skipped entry",GameplayAudit.mining("Mining"),m,2);
        scope=GameplayAudit.setup("Dwarven Mines","Royal Mines",Activity.MINING);
        s=PickupSettlement.INSTANCE.session(scope);
        s.queueInventory(m,10,System.currentTimeMillis(),new ActivityBucket.PickupTarget(Activity.MINING,"Mining",scope),false,true,0);
        Thread.sleep(710);SackForgeReview.craftChat("[Bazaar] Bought 10x Enchanted Mithril for 10,000 coins!");
        s.settleInventory(System.currentTimeMillis());print("late receipt",GameplayAudit.mining("Mining"),m,0);
    }
}
