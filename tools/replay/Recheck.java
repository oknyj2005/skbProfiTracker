import java.util.*;
import static com.skbprofitracker.utils.GuiUtils.*;
import com.skbprofitracker.events.publishers.*;
import com.skbprofitracker.tracker.*;
import com.skbprofitracker.items.ItemTable;
public class Recheck extends UpgradeQA {
 static final String transfer="You have successfully transferred your items from this stash to your sacks!";
 static void helmet(boolean value)throws Exception{
   GameplayAudit.set(SlayerDropPublisher.class,"wearingHelmet",(kotlin.jvm.functions.Function0<Boolean>)()->value);
 }
 static final java.lang.reflect.Method scanTick=Arrays.stream(pub.getDeclaredMethods()).filter(x->x.getName().startsWith("scanTick$")).findFirst().orElseThrow();
 static void start(String k)throws Exception{
   UpgradeQA.start(k); GameplayAudit.set(pub,"tickCounter",0);
 }
 static void stay(int ms)throws Exception{
   for(int i=0;i<ms;i+=50){
      time+=50;
      s.tick(time,()->{try{return (Boolean)scanTick.invoke(inv);}catch(Exception e){throw new RuntimeException(e);}});
   }
 }
 static void scan(int ms,int in,int out)throws Exception{
   if(ms>200)stay(ms-200);
   inventory=items(in);container=items(out);stay(Math.min(200,ms));
 }
 static void open(String t,int in,int out)throws Exception{
   title=t;screen=new net.minecraft.client.gui.screens.Screen();scan(200,in,out);
 }
 static void forge(int q)throws Exception{
   open("The Forge",0,q);
   var claim=Objects.requireNonNull(s.getForge().onSlotClick(5,10,title,true,key,q,List.of(),time));
   s.getReconciliation().getDeliveries().record(Set.of(key),claim.getSecond(),time,true,"forge",false);
 }
 static void check(String name,int expect)throws Exception{
   stay(4000);
   report(name,expect,bucket.getSessionItems().getOrDefault(key,0L),bucket.getTotalItems().getOrDefault(key,0L));
 }
 static void switchCases()throws Exception{
   for(String prev:List.of("Bazaar","Mining Sack","Material Stash","The Forge","Chest")){
     for(int lag:List.of(0,1800)){
       start(M);open(prev,0,0);close(0);stay(lag);
       open("Large Backpack (Slot #1)",0,64);
       s.getContainers().click(33,10,M,64,time);
       scan(200,64,0);close(64);
       check(prev+" -> Backpack 64 lag "+lag,0);
     }
   }
   start(W);open("Chest",0,64);s.getContainers().click(1,1,W,64,time);scan(200,32,32);close(32);check("partial chest withdrawal",0);
   start(W);open("Chest",0,64);s.getContainers().click(1,1,W,64,time);scan(200,32,32);close(32);scan(200,64,0);check("partial chest then 32 independent",32);
   start(M);open("Material Stash",0,5);scan(200,5,0);close(5);check("stash visible decrease and inventory no summary",0);
   start(M);open("Material Stash",0,5);scan(200,8,0);close(8);check("stash visible decrease mixed 3 no summary",3);
   start(M);open("Material Stash",0,10);scan(200,0,0);chat(transfer);sack(6);stay(1400);sack(4);check("measured 10 to sack split 6 4",0);
   start(M);open("Material Stash",0,10);scan(200,0,0);chat(transfer);sack(6);stay(1400);sack(7);check("measured 10 to sack split 6 4 plus 3",3);
   start(M);open("Material Stash",0,10);scan(200,0,6);scan(200,0,0);chat(transfer);sack(10);check("measured 10 two stash slot updates 4 and 6",0);
   start(M);open("Material Stash",0,10);chat(transfer);scan(200,0,0);sack(13);check("transfer message before slot update",3);
   for(int lag:List.of(400,1000,2200)){
     start(M);scan(200,5,0);stay(lag);chat(stash);chat(take);check("stash command with ticks lag "+lag,0);
   }
 }
 static void sacks()throws Exception{
   for(int lag:List.of(200,1600,2600,5200,8200)){
     start(M);open("Mining Sack",0,10);scan(200,13,0);close(13);stay(lag);sack(-10);check("Sack 10 real 3 notice lag "+lag,3);
   }
   start(M);open("Mining Sack",0,10);scan(200,10,0);close(10);stay(2600);sack(-10);check("Sack 10 exact lag 2600",0);
   start(M);open("Mining Sack",0,10);scan(200,4,6);scan(200,10,0);close(10);stay(3000);sack(-10);check("Sack 4+6 combined -10 late",0);
   start(M);open("Mining Sack",0,10);scan(200,10,0);close(10);stay(3000);sack(-4);stay(1200);sack(-6);check("Sack 10 split -4 -6 late",0);
   start(M);open("Mining Sack",0,10);scan(200,10,0);close(10);stay(2600);sack(-10);scan(200,13,0);check("Sack exact late plus 3 after",3);
   start(M);open("Mining Sack",0,10);scan(200,10,0);close(10);sack(-10);stay(1200);scan(200,13,0);check("Sack exact immediate plus 3",3);
   start(M);open("Mining Sack",0,10);scan(200,10,0);close(10);s.getForge().noteProcessConfirmed(time);sack(-10);check("Sack withdraw then unrelated Forge confirm",0);
 }
 static void bazaar()throws Exception{
   start(M);open("Bazaar",0,0);chat(buy+"!");scan(200,10,0);close(10);stay(3000);check("BZ normal control",0);
   start(M);scan(200,20,0);stay(800);open("Bazaar",20,0);chat(buy+"!");stay(800);check("BZ earlier 20 before delivery delayed",20);
   start(M);scan(200,20,0);stay(800);open("Bazaar",20,0);chat(buy+"!");scan(200,30,0);close(30);check("BZ earlier 20 and full 10 delivered",20);
   start(M);scan(200,20,0);stay(800);open("Bazaar",20,0);chat(buy+"!");scan(200,30,0);close(30);s.onWorldChanged(time);check("BZ earlier 20 then rebase before delivery settles",20);
   start(M);scan(200,6,0);scan(200,10,0);stay(1000);chat(buy+"!");check("BZ 6+4 then late receipt",0);
   start(M);scan(200,6,0);stay(800);scan(200,10,0);time+=100;chat(buy+"!");check("BZ 6 booked 4 pending receipt 10",0);
   start(M);scan(200,6,0);stay(800);scan(200,10,0);time+=100;chat(buy+"!");sack(3);check("BZ 6 booked 4 pending then fresh sack 3",3);
   start(M);open("Bazaar",0,0);scan(200,6,0);scan(200,10,0);stay(1000);chat(buy+"!");close(10);check("BZ GUI 6+4 then late receipt",0);
   start(M);forge(4);close(0);stay(1200);scan(200,2,0);scan(200,4,0);check("Forge delayed split 2 + 2",0);
   start(M);forge(4);scan(200,0,0);close(0);stay(1200);scan(200,2,0);scan(200,4,0);check("Forge confirmed delayed split 2 + 2",0);
   start(M);forge(4);close(0);stay(8000);sack(4);check("Forge no slot update sack at 8s",0);
   start(M);forge(4);scan(200,0,0);close(0);stay(8000);sack(4);check("Forge confirmed sack at 8s",0);
 }
 static void slayer()throws Exception{
   helmet(true);
   start(D);chat(normal);scan(200,1,0);check("helmet one real",1);
   start(D);chat(normal);check("helmet notice no evidence",0);
   start(D);chat(normal);chat(del);check("helmet deletion",0);
   start(D);chat(normal);chat(dbl);scan(200,2,0);check("helmet doubled",2);
   start(D);chat(normal);scan(200,1,0);stay(600);chat(normal);chat(del);check("helmet first confirmed then second deleted",1);
   start(D);chat(normal);scan(200,1,0);stay(2600);chat(del);check("helmet late deletion",0);
   start(D);chat(normal);scan(200,1,0);stay(2600);ActivityBucket.INSTANCE.setPaused(true);stay(200);ActivityBucket.INSTANCE.setPaused(false);chat(del);check("helmet late deletion after pause resume",0);
   start(D);chat(normal);stay(2200);scan(200,1,0);check("helmet delivery after 2400ms",1);
   start(D);chat(normal);open("Chest",0,0);scan(200,1,0);stay(2000);check("helmet +1 while chest open",1);
   start(D);chat(normal);scan(200,1,0);scan(200,2,0);chat(normal);check("helmet two delivered before second notice",2);
   start(D);chat(normal);chat(normal);scan(200,2,0);check("helmet two notices merged two items",2);
   start(D);chat(normal);chat(dbl);stay(3000);chat(normal);chat(del);check("helmet doubled then separate deletion",2);
   start(D);chat(normal.replace("(High","(2x High"));chat(dbl.replace("Dice!","Dice x2!"));scan(200,4,0);check("explicit 2x with doubled and 4 delivered",4);
   helmet(false);
   start(D);chat(normal);scan(200,1,0);stay(1000);scan(200,2,0);stay(800);chat(normal);check("two independent dice second delivery before notice",2);
   start(D);chat(normal);scan(200,1,0);stay(2600);scan(200,2,0);chat(normal);check("two spaced dice control",2);
 }
 static void edges()throws Exception{
   for(int lag:List.of(599,601,1000,1500)){
     start(M);scan(200,5,0);stay(lag/50*50);time+=lag%50;chat(stash);chat(take);check("Stash ticks "+lag,0);
     start(M);scan(200,10,0);stay(lag/50*50);time+=lag%50;chat(buy+"!");check("BZ ticks single "+lag,0);
   }
   for(String prev: List.of("Bazaar","Mining Sack")){
     for(int lag:List.of(200,400,800,1200)){
       start(W);open(prev,0,0);close(0);stay(lag);open("Ender Chest (1/9)",0,64);
       s.getContainers().click(1,1,W,64,time);scan(200,64,0);close(64);check(prev+" -> Ender Chest wolf 64 lag "+lag,0);
     }
   }
   start(M);open("Mining Sack",0,10);scan(200,13,0);close(13);stay(1200);sack(-10);check("Sack mixed 1200ms lag",3);
   start(M);open("Mining Sack",0,10);scan(200,13,0);close(13);stay(1400);sack(-10);check("Sack mixed 1400ms lag",3);
   start(M);open("Mining Sack",0,10);scan(200,13,0);close(13);stay(1450);sack(-10);check("Sack mixed 1450ms lag",3);
   start(M);open("Material Stash",0,10);scan(200,0,0);chat(transfer);sack(13);check("Stash one batch control",3);
   start(M);chat(buy+"!");scan(200,10,0);stay(200);s.onWorldChanged(time);stay(1000);sack(3);check("BZ delivered before world change then independent sack",3);
   start(M);open("Bazaar",0,0);scan(200,10,0);close(10);chat(buy+"!");stay(200);s.onWorldChanged(time);stay(1000);sack(3);check("BZ GUI change world then independent sack",3);
   start(M);open("Bazaar",0,0);scan(200,10,0);close(10);chat(buy+"!");stay(2600);s.onWorldChanged(time);stay(1000);sack(3);check("BZ change world after settlement control",3);
   start(M);open("Material Stash",0,10);scan(200,5,5);chat(stash);chat(take);stay(3000);scan(200,5,0);chat(transfer);sack(8);check("stash partly retrieved then transfer rest",3);
   start(M);open("Material Stash",0,10);scan(200,5,5);chat(stash);chat(take);stay(3000);chat(transfer);scan(200,5,0);sack(8);check("stash partly retrieved transfer before refresh",3);
   start(M);open("Material Stash",0,7);scan(200,5,2);chat(stash);chat(take);stay(3000);chat(transfer);scan(200,5,0);sack(5);check("stale previous 5 instead of 2",3);
   start(M);chat(buy+"!");scan(200,10,0);stay(3000);open("Mining Sack",10,0);scan(200,0,0);sack(13);check("purchase manual deposit +3",3);
   start(M);scan(200,10,0);stay(1000);open("Bazaar",10,0);chat(buy+"!");scan(200,20,0);close(20);check("earlier 10 then BZ 10 final",10);
   start(M);scan(200,20,0);stay(1000);open("Bazaar",20,0);chat(buy+"!");scan(200,30,0);open("Confirm Process",30,0);s.getForge().noteProcessConfirmed(time);scan(200,20,0);check("earlier 20 BZ 10 then fast Forge",20);
   start(M);open("The Forge",0,4);s.getReconciliation().getDeliveries().record(Set.of(M),4,time,true,"forge",false);scan(200,0,0);close(0);stay(8000);scan(200,4,0);check("confirmed Forge late inventory 8s",0);
   start(M);forge(4);chat("Your inventory is full!");stay(1000);
   var retry=s.getForge().onSlotClick(5,10,title,true,M,4,List.of(),time);
   if(retry!=null)s.getReconciliation().getDeliveries().record(Set.of(M),retry.getSecond(),time,true,"forge",false);
   scan(200,4,0);close(4);check("Forge retry same slot after explicit failure",0);
   start(M);open("Mining Sack",0,10);scan(200,10,0);close(10);stay(8000);sack(-10);check("Sack exact 8s",0);
   start(M);scan(200,10,0);stay(1000);chat(stash);chat(take);check("ordinary real 5 mixed with stash 5 chat lag 1s",5);
   helmet(true);
   start(D);chat(normal);scan(200,1,0);stay(1000);chat(del);check("helmet with delivery then deleted",0);
   start(D);chat(normal);stay(1800);scan(200,1,0);check("helmet delivery at exactly 2000ms",1);
   start(D);chat(normal);stay(2000);scan(200,1,0);check("helmet delivery at 2200ms",1);
   start(D);chat(normal);scan(200,1,0);stay(2200);ActivityBucket.INSTANCE.setPaused(true);stay(200);ActivityBucket.INSTANCE.setPaused(false);chat(dbl);check("helmet delayed jackpot after pause resume",2);
   start(D);chat(normal);stay(2200);chat(del);check("helmet only notice then delete",0);
   start(D);chat(normal);stay(2200);chat(dbl);check("helmet only notice then double",2);
   start(D);chat(normal);scan(200,1,0);stay(3000);chat(normal);scan(200,2,0);check("two spaced helmet deliveries",2);
   start(D);chat(normal);scan(200,1,0);stay(3000);chat(normal);chat(del);check("second deleted with spacing",1);
   helmet(false);
 }
 public static void main(String[] args)throws Exception{
   ItemTable.INSTANCE.init();switchCases();sacks();bazaar();slayer();edges();
   System.out.printf("TOTAL %d FAIL %d%n",n,failed);
 }
}


