import com.skbprofitracker.capture.*;
import com.skbprofitracker.tracker.*;
import com.skbprofitracker.items.ItemTable;
import com.skbprofitracker.events.publishers.SacksItemPickupPublisher.*;
import com.skbprofitracker.utils.data.PersistentDataManager;
import java.util.*;
import java.math.BigDecimal;
import static com.skbprofitracker.utils.GuiUtils.*;

public class ReportChecks extends Recheck {
    static final String T="TUNGSTEN", E="ENCHANTED_TUNGSTEN", H="SEVERED_HAND";
    static final String all="You picked up all items from your material stash!";
    static final String full="One or more items didn't fit in your inventory and were added to your material stash!";
    static final String takeT="From stash: Tungsten";
    static int errors;
    static void expect(String id, long actual, long expected) {
        if (actual != expected) errors++;
        System.out.println("AUDIT "+id+" got="+actual+" want="+expected);
    }
    static void mining() throws Exception { start(M); key=T; }
    static long qty(String k){return bucket.getSessionItems().getOrDefault(k,0L);}
    static void bag(Map<String,Integer> m,int ms)throws Exception {inventory=m;stay(ms);}
    static SackPickup ore(String name,int amount){return new SackPickup(name,amount,"Mining Sack");}
    static void batch(List<SackPickup> plus,List<SackPickup> minus)throws Exception{
        s.queueSack(new SackBatch(plus,minus,5000,time,scope,1)); stay(1000);
    }
    static void recover() throws Exception {chat(all);stay(3200);chat(full);}
    static void stashCases() throws Exception {
        mining(); recover();chat(takeT);chat(all);scan(200,64,0);stay(4000);expect("S-1",qty(T),64);
        mining();chat(takeT);chat("From stash: Umber");chat(all);
        bag(Map.of(T,64,"UMBER",64),3000);expect("S-2",qty(T)+qty("UMBER"),0);
        mining();s.observeStash(Map.of(T,1),time,true);s.transferStash(time);s.observeStash(Map.of(),time+100,false);
        batch(List.of(ore("Tungsten",5000)),List.of());expect("S-3",qty(T),0);
        mining();s.observeStash(Map.of("ENCHANTED_MITHRIL",1),time,true);s.transferStash(time);
        batch(List.of(ore("Tungsten",100)),List.of());stay(4000);sack(10000);stay(1200);
        expect("S-3-unrelated",qty(T),100);expect("S-3-delayed",qty(M),0);
        mining();chat(takeT);chat("You picked up 1,600 items from your material stash!");
        bag(Map.of(E,10),4000);expect("S-4",qty(E),0);
        mining();recover();scan(200,3,0);stay(800);scan(200,8,0);stay(650);chat(takeT);
        chat("You picked up 5 items from your material stash!");stay(4000);expect("S-5",qty(T),8);
    }
    static void forgeCases() throws Exception {
        mining();var d=s.getReconciliation().getDeliveries();
        d.record(Set.of("REFINED_TITANIUM"),1,time,true,"forge",false);
        d.prune(time+14000);
        expect("F-1",d.takeSack("REFINED_TITANIUM",1,time+15000,15000,null),1);
        mining();d=s.getReconciliation().getDeliveries();
        for(int i=0;i<2;i++)d.record(Set.of(M),4,time+i,true,"forge",false);
        d.confirmSplitClaim(M,time+900,4);
        expect("F-2",d.takeInventory(M,2,time+900,Long.MAX_VALUE,null),2);
        start(M);forge(4);close(0);scan(900,2,0);stay(3000);sack(2);stay(2500);expect("F-2-split",qty(M),0);
        mining();d=s.getReconciliation().getDeliveries();
        for(String k:List.of(T,M))d.record(Set.of(k),1,time,true,"forge",false);
        expect("F-3",d.resolveClaim(null,false,time+50)==null?0:1,1);
        mining();s.getForge().noteProcessConfirmed(time);scan(200,64,0);stay(900);
        batch(List.of(),List.of(ore("Tungsten",64)));expect("F-4",qty(T),0);
    }
    static void ores() throws Exception {
        mining();bag(Map.of(T,120),1200);bag(Map.of(),200);bag(Map.of(E,1),3000);
        expect("TT-1",qty(T)+160*qty(E),160);
        mining();batch(List.of(),List.of(ore("Tungsten",100)));stay(4000);
        batch(List.of(ore("Enchanted Tungsten",1)),List.of());expect("TT-2",qty(T)+160*qty(E),60);
        mining();batch(List.of(ore("Fine Jade Gemstone",10)),List.of(ore("Flawed Jade Gemstone",600),ore("Rough Jade Gemstone",15000)));
        expect("TT-2-gem",qty("ROUGH_JADE_GEM")+80*qty("FLAWED_JADE_GEM")+6400*qty("FINE_JADE_GEM"),1000);
        mining();s.getReconciliation().noteMiningReward(T,160,time);
        batch(List.of(ore("Enchanted Tungsten",2)),List.of());expect("TT-3-sack",qty(E),1);
        mining();s.getReconciliation().noteMiningReward(T,160,time);bag(Map.of(E,1),3000);expect("TT-3",qty(E),0);
        mining();bucket.getSessionItems().put(T,350L);GameplayAudit.mining("Corpse").getSessionItems().put(T,50L);
        var view=BucketLedger.INSTANCE.view(Activity.MINING,BucketLedger.ALL);
        expect("TT-4",view.getItems().stream().filter(i->i.getKey().equals(E)).findFirst().orElseThrow().getFine().getStacks().get(T),320);
    }
    static void slayer() throws Exception {
        String hand="CRAZY RARE DROP! (Severed Hand) (+184 Magic Find)";
        start(H);chat("VERY RARE DROP! (3x Foul Flesh) (+184 Magic Find)");chat("JACKPOT! You just DOUBLED 3x Foul Flesh!");stay(3000);
        expect("SL-1",qty("FOUL_FLESH"),6);
        start(H);chat(hand);stay(25000);s.getDrops().outcome(new SlayerDropAnnouncements.Outcome(H,true,null),time,false);stay(100);
        expect("SL-2-old",qty(H),1);s.getDrops().announce(new SlayerDrop(SlayerType.REVENANT,H,1),time,true,hand);stay(3000);expect("SL-2-new",qty(H),1);
        start(H);chat("INSANE DROP! (Warden Heart)");stay(3000);expect("SL-3",qty("WARDEN_HEART"),1);
        start(H);helmet(true);chat(hand);stay(3000);s.onWorldChanged(time);stay(7000);
        s.getDrops().delivery(H,1,time,"sack",20000,null,time-5000,time-5000);stay(3000);
        expect("SL-4-warp",qty(H),1);
        start(H);helmet(true);chat(hand);stay(5000);chat("From stash: Severed Hand");chat("You picked up all items from your item stash!");
        scan(200,1,0);stay(4000);expect("SL-4",qty(H),1);helmet(false);
    }
    static void concurrent()throws Exception{
        var f=new SlayerCoinFlow();f.walletDebit(BigDecimal.valueOf(50000),1000);f.questEnded();f.start(1050,true);f.observeSlice("Revenant Horror");
        long[] got={0};f.settle(4000, x->{got[0]+=x.getCharge().getCoins().longValue();return kotlin.Unit.INSTANCE;});expect("C-1",got[0],50000);
        got[0]=0;var bank=new SlayerCoinFlow();bank.bankCharge(new SlayerCoinFlow.Charge(BigDecimal.valueOf(100000),false),1000);
        bank.questEnded();bank.start(1050,true);bank.observeSlice("Revenant Horror");bank.settle(4000,x->{got[0]+=x.getCharge().getCoins().longValue();return kotlin.Unit.INSTANCE;});
        expect("C-1-bank",got[0],100000);
        start(M);sack(10);stay(2000);scan(200,50,0);stay(700);chat(buy.replace("10x","50x")+"!");stay(4100);expect("C-2",qty(M),10);
    }
    static void ledger() throws Exception {
        mining();
        var ledger = BucketLedger.INSTANCE;
        var data=PersistentDataManager.INSTANCE.getActiveData();
        data.setMiningFilter("Mining");data.setViewMode("SESSION");
        bucket.getTotalItems().put(T,90L);
        var credit=ledger.add(Activity.MINING,T,10L,"Mining",time,scope);
        ledger.editItem(ledger.currentTarget(),T,-10);
        expect("L-1-edit",qty(T),0);
        var reverse=Arrays.stream(BucketLedger.class.getDeclaredMethods()).filter(m->m.getName().startsWith("reverseCredit")).findFirst().orElseThrow();
        reverse.invoke(ledger,credit,10L);
        expect("L-1-history",bucket.getTotalItems().get(T),90);
        start(M);
        var target=new ActivityBucket.PickupTarget(Activity.MINING,"Mining",scope);
        s.beginBazaar(time);s.queueTransaction(M,10,time,target,true,0);
        stay(300);ledger.reset(new TrackerViewTarget(Activity.MINING,"Mining",TrackerViewMode.SESSION,scope));
        stay(100);chat(buy+"!");stay(2600);s.endBazaar();
        expect("L-2-pre",bucket.getTotalItems().getOrDefault(M,0L),0);
        scan(200,10,0);stay(2500);expect("L-2-post",qty(M),10);
        start(M);scan(200,5,0);chat(stash);stay(100);
        ledger.reset(new TrackerViewTarget(Activity.MINING,"Mining",TrackerViewMode.SESSION,scope));
        stay(100);chat(take);stay(1200);scan(200,10,0);stay(3000);
        expect("L-2-named-stash",qty(M),5);
        expect("L-2-named-total",bucket.getTotalItems().getOrDefault(M,0L),5);
        mining();
        GameplayAudit.set(com.skbprofitracker.utils.WorldUtils.class,"cachedWorldName","Crystal Hollows");
        CostLedger.INSTANCE.onItemRemoved("JUNGLE_KEY",1);
        stay(500);ledger.reset(new TrackerViewTarget(Activity.MINING,"Nucleus",TrackerViewMode.SESSION,scope));
        CostLedger.INSTANCE.onNucleusOpened();
        var nuc=GameplayAudit.mining("Nucleus");
        expect("L-3-nucleus-total",nuc.getTotalCosts().getOrDefault("JUNGLE_KEY",0L),1);
        expect("L-3-nucleus-session",nuc.getSessionCosts().getOrDefault("JUNGLE_KEY",0L),0);
        mining();long startAt=time;
        stay(3000);ledger.reset(new TrackerViewTarget(Activity.MINING,"Mining",TrackerViewMode.SESSION,scope));
        var elapsed=Arrays.stream(BucketLedger.class.getDeclaredMethods()).filter(m->m.getName().startsWith("addElapsed") && !java.lang.reflect.Modifier.isStatic(m.getModifiers())).findFirst().orElseThrow();
        if(elapsed.getParameterCount()==5)elapsed.invoke(ledger,scope,Activity.MINING,"Mining",5L,startAt);
        else elapsed.invoke(ledger,scope,Activity.MINING,"Mining",5L);
        expect("L-3-glacite-session",bucket.getSessionElapsedSeconds(),2);
        expect("L-3-glacite-total",bucket.getTotalElapsedSeconds(),5);
        mining();batch(List.of(ore("Enchanted Tungsten",1)),List.of(ore("Tungsten",1760)));
        ledger.reset(new TrackerViewTarget(Activity.MINING,"Mining",TrackerViewMode.SESSION,scope));
        stay(5500);batch(List.of(ore("Enchanted Tungsten",10)),List.of());expect("L-3-pool",qty(E),0);
    }
    public static void main(String[] args)throws Exception{
        ItemTable.INSTANCE.init();stashCases();forgeCases();ores();slayer();concurrent();ledger();
        if(errors>0)throw new AssertionError(errors+" mismatches");
    }
}
