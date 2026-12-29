import com.skbprofitracker.items.ItemTable;
import com.skbprofitracker.tracker.*;
import com.skbprofitracker.capture.PickupJournal;
import java.util.*;
public class AuditClock extends ClockCheck {
 static void bz()throws Exception {SackForgeReview.craftChat("[Bazaar] Bought 10x Enchanted Mithril for 10,000 coins!");}
 static void notice()throws Exception {SackForgeReview.craftChat("From stash: Enchanted Mithril");SackForgeReview.craftChat("You picked up 5 items from your material stash!");}
 static void check(String name,int expS,int expT)throws Exception{
   var b=GameplayAudit.mining("Mining");var rec=s.getReconciliation();
   long last=SackForgeReview.field(PickupJournal.class,"evidenceSequence").getLong(rec.getJournal());
   int rem=0;for(long i=1;i<=last;i++)rem+=rec.getDeliveries().balance(i);
   System.out.printf("REAL %s expected=%d/%d got=%d/%d BZremaining=%d review=%s%n",name,expS,expT,b.getSessionItems().getOrDefault(M,0L),b.getTotalItems().getOrDefault(M,0L),rem,rec.getJournal().reviewSummary());
 }
 static void fresh()throws Exception{GameplayAudit.sack(" +3 items","Added items:\n+3 Enchanted Mithril (Mining Sack)");}
 static void reset(boolean all)throws Exception{
    var targetView=new TrackerViewTarget(Activity.MINING,"Mining",all?TrackerViewMode.TOTAL:TrackerViewMode.SESSION,scope);
    if(!BucketLedger.INSTANCE.reset(targetView))throw new AssertionError("no reset");
 }
 public static void main(String[] args)throws Exception{
   ItemTable.INSTANCE.init();
   for(int ms:new int[]{350,750}){
    setup(false);gain(M,10);waitMs(100);gain(M,5);waitMs(750);notice();waitMs(ms);bz();waitMs(2200);fresh();check("stash-first-"+ms,3,3);
   }
   setup(false);gain(M,10);waitMs(150);gain(M,10);waitMs(800);bz();bz();waitMs(2100);fresh();check("two-BZ",3,3);
   setup(false);gain(M,5);waitMs(150);gain(M,5);waitMs(800);notice();notice();waitMs(2100);fresh();check("two-Stash",3,3);
   for(boolean all:new boolean[]{false,true}){
    setup(false);gain(M,5);waitMs(800);reset(all);notice();waitMs(850);gain(M,5);waitMs(900);gain(M,3);waitMs(900);check("Stash-reset-all="+all,3,all?3:8);
    setup(false);gain(M,10);waitMs(800);reset(all);bz();gain(M,10);waitMs(2200);gain(M,3);waitMs(900);check("BZ-reset-all="+all,3,all?3:13);
   }
   // Reset while the first observation is still pending. New receipts belong to
   // the second operation, and the first pickup must survive only in the old Total.
   for(boolean all:new boolean[]{false,true})for(boolean market:new boolean[]{false,true}){
    setup(false);
    int q=market?10:5;
    gain(M,q);waitMs(100);reset(all);waitMs(100);
    if(market)bz();else notice();
    waitMs(800);gain(M,q);waitMs(2200);gain(M,3);waitMs(900);
    check("pending-reset-all="+all+" market="+market,3,all?3:3+q);
   }
   setup(false);bz();s.queueInventory(M,15,System.currentTimeMillis(),target,true,true,0);notice();s.onWorldChanged(System.currentTimeMillis());
   waitMs(5300);fresh();check("warp",3,3);
 }
}
