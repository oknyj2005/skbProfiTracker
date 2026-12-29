import com.skbprofitracker.events.publishers.*;
import com.skbprofitracker.events.models.*;
import com.skbprofitracker.environment.*;
import com.skbprofitracker.tracker.*;
import com.skbprofitracker.utils.*;
import com.skbprofitracker.utils.data.*;
import com.skbprofitracker.items.*;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.*;
import java.util.*;
import static com.skbprofitracker.utils.GuiUtils.*;
public class UpgradeQA {
 static final String M="ENCHANTED_MITHRIL", W="WOLF_TOOTH", D="HIGH_CLASS_ARCHFIEND_DICE";
 static final String normal="CRAZY RARE DROP! (High Class Archfiend Dice) (+140\uE01A Magic Find)";
 static final String del="WOMP WOMP! You just DELETED a High Class Archfiend Dice!";
 static final String dbl="JACKPOT! Your High Class Archfiend Helmet just DOUBLED a High Class Archfiend Dice!";
 static final String buy="[Bazaar] Bought 10x Enchanted Mithril for 10,000 coins";
 static final String stash="From stash: Enchanted Mithril",take="You picked up 5 items from your material stash!";
 static final Class<?> pub=InventoryItemPickupPublisher.class;
 static final InventoryItemPickupPublisher inv=InventoryItemPickupPublisher.INSTANCE;
 static TrackingScope scope; static PickupSettlement.Session s;
 static BucketData bucket; static String key; static int seq,n,failed;
 @SuppressWarnings("unchecked")
 static void start(String k)throws Exception{
   key=k; boolean mining=k.equals(M);
   boolean rev=k.equals("SEVERED_HAND");
   String slice=mining?"Mining":rev?"Revenant Horror":k.equals(W)?"Sven Packmaster":"Inferno Demonlord";
   Activity act=mining?Activity.MINING:Activity.SLAYER;
   scope=GameplayAudit.setup(mining?"Dwarven Mines":rev?"Hub":k.equals(W)?"The Park":"Crimson Isle",mining?"Royal Mines":rev?"Crypts":k.equals(W)?"Howling Cave":"Smoldering Tomb",act);
   time=System.currentTimeMillis();
   var h=(PickupHistory<ActivityBucket.PickupTarget>)SackForgeReview.field(ActivityBucket.class,"bucketHistory").get(null);
   h.clear();h.record(scope,new ActivityBucket.PickupTarget(act,slice,scope),time-20000);
   GameplayAudit.set(ActivityBucket.class,"lastSlayerTypeName",mining?null:slice);
   s=PickupSettlement.INSTANCE.session(scope);
   bucket=mining?GameplayAudit.mining(slice):PersistentDataManager.INSTANCE.getActiveData().slayerTypeBucket(slice);
   SackForgeReview.method(pub,"resetInventoryBaseline").invoke(inv);
   for(String f:List.of("lastMarketClosedMs","lastScreenClosedMs","lastTradeMs","lastNpcMessageMs","lastAuctionMessageMs","lastAuctionGuiClosedMs"))
     GameplayAudit.set(pub,f,0L);
   GameplayAudit.set(pub,"isInventoryLoaded",true);
   title=null;screen=null;scan(0,0,0);
 }
 static Map<String,Integer> items(int q){return q==0?Map.of():Map.of(key,q);}
 static void scan(int dt,int in,int out)throws Exception{
   time+=dt;inventory=items(in);container=items(out);
   SackForgeReview.method(pub,"detectInventoryChanges",boolean.class,boolean.class).invoke(inv,false,false);
   s.tick(time,()->true);
 }
 static void open(String t,int in,int out)throws Exception{screen=new Screen();title=t;scan(200,in,out);}
 static void close(int in)throws Exception{
   var old=title;screen=null;title=null;inventory=items(in);container=Map.of();time+=20;
   SackForgeReview.method(pub,"onGuiClosed",GuiClosedEvent.class).invoke(inv,new GuiClosedEvent(old,scope,false));
 }
 static void chat(String msg)throws Exception{
   SlayerDropPublisher.INSTANCE.onServerChat(++seq,msg);
   SackForgeReview.craftChat(msg);
 }
 static void sack(int q)throws Exception{
    String n=(q>0?"+":"")+q;
    String desc=(q>0?"Added":"Removed")+" items:\n"+n+" Enchanted Mithril (Mining Sack)";
    var hover=new HoverEvent.ShowText(Component.literal(desc));
    var msg=Component.literal("[Sacks]").append(Component.literal(" "+n+" items").withStyle(st->st.withHoverEvent(hover))).append(Component.literal(". (Last 5s.)"));
    SackForgeReview.method(SacksItemPickupPublisher.class,"onChat",ChatEvent.class).invoke(SacksItemPickupPublisher.INSTANCE,new ChatEvent(msg,msg.getString()));
 }
 static void end(String label,long exp)throws Exception{
   scan(1300,inventory.getOrDefault(key,0),container.getOrDefault(key,0));
   time+=2500;s.tick(time,()->true);
   long a=bucket.getSessionItems().getOrDefault(key,0L), b=bucket.getTotalItems().getOrDefault(key,0L);
   n++;boolean ok=a==exp && b==exp;if(!ok)failed++;
   System.out.printf("QA %s | %s | expected=%d Session=%d Total=%d%n",ok?"PASS":"FAIL",label,exp,a,b);
 }
 static void containers()throws Exception{
   for(String k:List.of(M,W)){
     start(k);scan(200,9,0);end("control "+k,9);
     for(String t:List.of("Chest","Large Chest","Ender Chest (1/9)","Large Backpack (Slot #1)","Storage")){
       String label=t+" "+k+" ";
       start(k);open(t,0,64);scan(200,64,0);end(label+"same scan",0);
       start(k);open(t,0,64);scan(200,64,64);scan(200,64,0);end(label+"inventory first",0);
       start(k);open(t,0,64);scan(200,0,0);scan(200,64,0);end(label+"container first",0);
       start(k);open(t,0,64);scan(200,64,64);close(64);end(label+"close before slot sync",0);
       start(k);open(t,0,64);close(64);end(label+"sync at close",0);
       start(k);open(t,0,64);close(0);scan(300,64,0);end(label+"late 300ms",0);
       start(k);open(t,0,64);scan(200,64,0);close(64);scan(1600,67,0);end(label+"then fresh 3",3);
     }
   }
 }

 static void dice()throws Exception{
    start(D);chat(normal);end("dice notice only (unaffected)",1);
    start(D);chat(normal);scan(200,1,0);end("dice notice and +1",1);
    start(D);scan(200,1,0);scan(900,1,0);chat(normal);end("dice +1 then notice",1);
    start(D);chat(normal);SlayerDropPublisher.INSTANCE.onServerChat(seq,normal);end("dice repeated packet",1);
    start(D);chat(normal);chat(normal);end("dice two separate notices",2);
    start(D);chat(normal);chat(del);end("dice deleted",0);
    start(D);chat(del);chat(normal);end("dice deleted reverse order",0);
    // R2-SL2: keeping the old receipt for delivery matching does not identify
    // a later helmet notice as a correction to that kill.
    start(D);chat(normal);time+=16000;chat(del);end("unbound deletion after 16s keeps old dice",1);
    start(D);chat(normal);time+=64000;chat(del);end("unbound deletion after 64s keeps old dice",1);
    start(D);chat(normal);chat(dbl);scan(200,2,0);end("dice doubled and +2",2);
    start(D);chat(dbl);chat(normal);scan(200,2,0);end("dice doubled reverse order and +2",2);
    start(D);scan(200,2,0);chat(normal);chat(dbl);end("dice +2 before both notices",2);
    start(D);chat(normal.replace("(High","(2x High"));chat(dbl);scan(200,2,0);end("dice explicit 2x and +2",2);
    start(D);chat(normal);scan(200,1,0);time+=5000;chat(normal);chat(del);end("dice kept one deleted second",1);
    start(D);chat(del);end("dice only deletion",0);
    start(D);chat(dbl);end("dice only doubling, unconfirmed",0);
    start(D);chat("You picked up all items from your item stash!");chat(normal);
    chat("One or more items didn't fit in your inventory and were added to your item stash!");
    time+=3000;chat("From stash: High Class Archfiend Dice");chat("You picked up 1 item from your item stash!");scan(200,1,0);end("dice stash recovery",1);
    start(D);open("Chest",0,1);scan(200,1,0);close(1);end("old dice in chest",0);
    start(D);ActivityBucket.INSTANCE.setPaused(true);chat(normal);end("paused dice",0);
 }
 static void bz()throws Exception{
    for(String msg:List.of(buy+"!","[Bazaar] Claimed 10x Enchanted Mithril worth 10,000 coins bought for 1,000 each!","[Bazaar] Cancelled! Refunded 10x Enchanted Mithril from cancelling Sell Offer!")){
      start(M);chat(msg);scan(200,13,0);end("BZ mixed "+msg,3);
      start(M);scan(200,10,0);time+=500;chat(msg);end("BZ delayed "+msg,0);
    }
    start(M);chat(buy+" into your sacks!");scan(200,3,0);sack(10);end("BZ sacks + separate inventory",3);
    start(M);chat(buy+" to your sacks!");sack(13);end("BZ sacks mixed",3);
    start(M);chat(buy+" into your sacks!");chat(stash);chat(take);scan(200,5,0);sack(10);end("BZ and old stash",0);
    start(M);chat(buy+"!");scan(200,10,0);scan(800,10,0);open("Sack of Sacks",10,0);scan(200,0,0);close(0);sack(13);end("BZ then deposit +3",3);
    start(M);open("Bazaar",0,0);chat(buy+"!");scan(200,10,0);close(10);scan(1800,13,0);end("BZ after close +3",3);
    start(M);open("Bazaar",0,0);chat(buy+"!");scan(200,10,0);close(10);scan(800,13,0);end("BZ real +3 during grace",3);
    start(M);chat("[Bazaar] Buy Order Setup! 10x Enchanted Mithril for 10,000 coins.");chat("[Bazaar] Your Buy Order for 10x Enchanted Mithril was filled!");sack(10);end("BZ order without claim",10);
    start(M);chat("[Bazaar] Sold 10x Enchanted Mithril for 10,000 coins!");sack(-10);time+=800;s.tick(time,()->true);sack(10);end("BZ sell then mine",10);
    start(M);chat(buy+"!");scan(200,10,0);open("Confirm Process",10,0);s.getForge().noteProcessConfirmed(time);scan(200,0,0);sack(13);end("BZ outside market -> fast Forge +13",13);
    start(M);open("Bazaar",0,0);chat(buy+"!");scan(200,10,0);open("Confirm Process",10,0);s.getForge().noteProcessConfirmed(time);scan(200,0,0);sack(13);end("BZ inside market -> fast Forge +13",13);
    for(int ms:List.of(599,600,601,1200)){
      start(M);scan(200,10,0);time+=ms;chat(buy+"!");end("BZ receipt lag "+ms,0);
    }
 }
 static void forge(int quantity)throws Exception{
    open("The Forge",0,quantity);
    var claim=Objects.requireNonNull(s.getForge().onSlotClick(5,10,title,true,key,quantity,List.of(),time));
    s.getReconciliation().getDeliveries().record(Set.of(key),claim.getSecond(),time,true,"forge",false);
 }
 static void other()throws Exception{
    start(M);forge(4);scan(200,4,0);close(4);scan(1800,7,0);end("Forge direct then fresh +3",3);
    start(M);forge(4);close(0);scan(1900,4,0);end("Forge delayed delivery",0);
    start(M);forge(4);close(0);sack(7);end("Forge sack 4 mixed +3",3);
    start(M);forge(4);close(0);scan(1900,7,0);end("Forge delayed inventory 4 mixed +3",3);
    start(M);forge(4);close(0);scan(5100,4,0);end("Forge beyond grace 5.1s",0);
    start(M);forge(4);close(0);scan(2000,3,0);end("Forge unsuccessful claim then independent +3",3);
    start(M);scan(200,3,0);s.getForge().noteProcessConfirmed(time);sack(-10);end("Forge consume and real pending 3",3);
    start(M);open("Mining Sack",0,0);scan(200,10,0);close(10);sack(-10);end("Sack withdraw",0);
    start(M);scan(200,10,0);scan(800,10,0);sack(-10);end("Sack withdrawal reported late",0);
    start(M);open("Mining Sack",0,0);scan(200,10,0);close(10);sack(-10);scan(1800,13,0);end("Sack withdraw then fresh inventory 3",3);
    start(M);open("Mining Sack",0,0);scan(200,10,0);close(10);sack(-10);scan(5200,13,0);end("Sack withdraw then fresh inventory 3 at 5.2s",3);
    start(M);open("Mining Sack",0,0);scan(200,10,0);close(10);sack(-10);scan(1000,10,0);sack(3);end("Sack withdraw then independent new sack 3",3);
    start(M);open("Mining Sack",0,0);scan(200,10,0);close(10);sack(-10);scan(1000,10,0);open("Sack of Sacks",10,0);scan(200,0,0);sack(13);end("Sack withdraw redeposit 10 mixed +3",3);
    start(M);open("Mining Sack",0,0);scan(200,10,0);close(10);sack(-10);scan(1000,10,0);open("Sack of Sacks",10,0);scan(200,0,0);sack(10);scan(1000,0,0);sack(3);end("Sack withdraw redeposit 10 then +3",3);
 }

 static void stashes()throws Exception{
    for(String mode:List.of("none","open","closing","late","lateChat")){
      start(M);
      if(!mode.equals("none"))open("Material Stash",0,5);
      if(!mode.equals("lateChat")){chat(stash);chat(take);}
      if(mode.equals("closing"))close(8);
      else{if(mode.equals("late"))close(0);scan(200,8,0);}
      if(mode.equals("lateChat")){time+=500;chat(stash);chat(take);}
      end("Stash mixed 5+3 "+mode,3);
    }
    start(M);chat(stash);chat(take);scan(100,2,0);scan(200,6,0);end("Stash 5 split +1",1);
    start(M);chat(stash);chat(take);scan(200,5,0);scan(800,8,0);end("Stash 5 then +3",3);
    start(M);chat(stash);chat("You picked up all items from your material stash!");scan(200,5,0);end("Stash all old",0);
    start(M);chat(stash);chat("You picked up all items from your material stash!");scan(200,5,0);scan(900,8,0);end("Stash all then +3",3);
    start(M);chat(stash+" (x17)");chat("You picked up 1,088 items from your material stash!");scan(200,1091,0);end("Stash x17 +3",3);
    start(M);chat("You picked up all items from your material stash!");time+=4000;chat("One or more items didn't fit in your inventory and were added to your material stash!");time+=1000;chat(stash);chat(take);scan(100,5,0);end("Stash new overflow once",5);
    start(M);chat(stash);chat(take);scan(100,5,0);sack(3);end("Stash old inventory plus Sack +3",3);
    start(M);chat("You have successfully transferred your items from this stash to your sacks!");sack(7);end("Stash to sack 7",0);
    start(M);chat("You have successfully transferred your items from this stash to your sacks!");sack(7);scan(7000,0,0);sack(3);end("Stash to sack 7 then new +3 after 7s",3);
    start(M);chat("You have successfully transferred your items from this stash to your sacks!");sack(7);scan(22000,0,0);sack(3);end("Stash to sack 7 then new +3 after 22s",3);
    start(M);open("Material Stash",0,5);chat(stash);chat(take);scan(200,5,0);scan(200,8,0);end("Stash 5 then +3 still open",3);
    start(M);open("Material Stash",0,5);chat(stash);chat(take);scan(200,8,0);ActivityBucket.INSTANCE.setPaused(true);end("Stash paused",0);
 }

 static void extra()throws Exception{
   for(int lag:List.of(0,1)){
     for(int raw:List.of(140,160)){
       start(M);skew=lag;key="MITHRIL_ORE";scan(200,raw,0);scan(800,raw,0);
       time+=200;inventory=Map.of(key,raw==140?10:0,M,1);
       SackForgeReview.method(pub,"detectInventoryChanges",boolean.class,boolean.class).invoke(inv,false,false);
       time+=900;s.tick(time,()->true);skew=0;
       long a=bucket.getSessionItems().getOrDefault(key,0L)+160*bucket.getSessionItems().getOrDefault(M,0L);
       long b=bucket.getTotalItems().getOrDefault(key,0L)+160*bucket.getTotalItems().getOrDefault(M,0L);
       report("compaction raw="+raw+" clock skew="+lag,raw==140?170:160,a,b);
     }
   }
   start(M);scan(200,2,0);scan(900,2,0);open("Mining Sack",2,10);scan(200,12,0);close(12);sack(-10);end("Sack visible slots -10 with previous real 2",2);
   start(M);scan(200,2,0);scan(900,2,0);open("Mining Sack",2,0);scan(200,12,0);close(12);sack(-10);end("Sack static button with previous real 2",2);
   start(M);scan(200,2,0);scan(900,2,0);open("Mining Sack",2,0);close(12);sack(-10);end("Sack gained at close with previous real 2",2);
   start(M);scan(200,2,0);scan(900,2,0);open("Mining Sack",2,0);close(2);scan(200,12,0);sack(-10);end("Sack gained after close with previous real 2",2);
   start(M);scan(200,2,0);scan(900,2,0);open("Mining Sack",2,0);scan(200,12,0);close(12);sack(-10);scan(20000,12,0);sack(4);end("Sack fresh 4 after 20s with 10 still in bag",6);
   start(M);open("Mining Sack",0,0);scan(200,10,0);close(10);sack(-10);scan(1000,10,0);scan(601000,10,0);sack(4);end("Sack fresh 4 after return expiry",4);
   start(M);open("Bazaar",0,0);scan(200,10,0);close(10);time+=700;chat(buy+"!");sack(3);end("BZ 700ms late in GUI then fresh sack +3",3);
   start(M);chat(buy+" into your sacks!");scan(200,3,0);sack(10);scan(1000,3,0);sack(4);end("BZ independent inventory and later sack",7);
   start(M);chat(buy+"!");scan(200,6,0);scan(200,10,0);scan(800,13,0);end("BZ split delivery 6+4 then +3",3);
   start(M);chat(buy+"!");scan(200,6,0);sack(7);end("BZ split 6 inventory 4 sack +3",3);
   start(M);forge(4);scan(200,2,0);close(2);scan(1800,4,0);scan(800,7,0);end("Forge split +2 +2 fresh +3",3);
   start(M);forge(4);scan(200,2,0);close(2);sack(5);end("Forge split +2 bag and +2 Sack mixed +3",3);
   start(M);open("Material Stash",0,5);chat(stash);chat(take);scan(200,5,0);close(5);scan(400,8,0);end("Stash measured then +3 400ms after close",3);
   start(M);open("Material Stash",0,5);chat(stash);chat(take);scan(200,5,0);close(5);scan(1600,8,0);end("Stash measured then +3 1600ms after close",3);
   start(M);chat(stash);chat(take);scan(200,5,0);scan(800,5,0);chat(buy+"!");scan(200,15,0);sack(3);end("Stash then BZ then new sack +3",3);
   start(M);scan(200,5,0);time+=601;chat(stash);chat(take);end("Stash command 601ms late",0);
   start(W);open("Large Backpack (Slot #1)",0,64);scan(200,67,0);end("Backpack 64 and fresh 3",3);
   start(W);open("Large Backpack (Slot #1)",0,64);scan(200,0,0);scan(200,67,0);end("Backpack 64 first then mixed 67",3);
   start(W);open("Chest",0,64);scan(200,64,64);scan(1200,64,64);scan(200,64,0);end("Chest slot lag 1.4s",0);
   start(W);open("Large Backpack (Slot #1)",0,64);open("Large Backpack (Slot #2)",64,0);end("Backpack direct page change with gain",0);
   start(W);open("Chest",0,64);scan(200,3,64);end("Chest independent real 3",3);
   start(W);open("Chest",0,64);scan(200,64,64);scan(200,64,0);close(64);scan(1800,67,0);end("Chest settled lag and fresh 3",3);
   start(D);chat(normal);chat("WOMP WOMP! Your High Class Archfiend Helmet just DELETED a High Class Archfiend Dice!");end("dice deletion long form",0);
   start(D);chat(normal);chat("JACKPOT! You just DOUBLED a High Class Archfiend Dice!");scan(200,2,0);end("dice double short form",2);
   start(D);chat(normal);chat(dbl);chat("One or more items didn't fit in your inventory and were added to your item stash!");
   time+=3000;chat("From stash: High Class Archfiend Dice");chat("You picked up 2 items from your item stash!");scan(200,2,0);end("dice double recovered from stash",2);
   start(D);chat(normal);chat(del);chat("From stash: High Class Archfiend Dice");chat("You picked up 1 item from your item stash!");scan(200,1,0);end("dice deleted with old stash",0);
   start(M);GameplayAudit.set(ActivityBucket.class,"world","Glacite Mineshafts");
   for(String text:List.of("JACKPOT! You just DOUBLED Umber Key x2!","WOMP WOMP! You just DELETED a Glacite Amalgamation!","  VANGUARD CORPSE LOOT!","    Umber Key x4","    Suspicious Scrap x16","▬".repeat(64))){
     chat(text);SackForgeReview.method(GameplayAudit.class,"corpseChat",String.class).invoke(null,text);
   }
   var corpse=GameplayAudit.mining(ActivityBucket.MINING_CORPSE);
   for(var row:Map.of("UMBER_KEY",4,"SUSPICIOUS_SCRAP",16,"GLACITE_AMALGAMATION",0).entrySet()){
     report("corpse final rewards "+row.getKey(),row.getValue(),corpse.getSessionItems().getOrDefault(row.getKey(),0L),corpse.getTotalItems().getOrDefault(row.getKey(),0L));
   }
 }
 static void report(String label,long exp,long a,long b){
   n++;boolean ok=a==exp && b==exp;if(!ok)failed++;
   System.out.printf("QA %s | %s | expected=%d Session=%d Total=%d%n",ok?"PASS":"FAIL",label,exp,a,b);
 }
 public static void main(String[] args)throws Exception{
    ItemTable.INSTANCE.init();containers();dice();bz();other();stashes();extra();
    System.out.printf("TOTAL %d FAIL %d%n",n,failed);
 }
}
