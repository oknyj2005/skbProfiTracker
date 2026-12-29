import com.skbprofitracker.capture.PickupJournal;
import com.skbprofitracker.items.ItemTable;
import com.skbprofitracker.tracker.*;
import java.util.*;
import static com.skbprofitracker.utils.GuiUtils.time;
public class Follow extends CrossProbe {
 static void bz(int q)throws Exception{chat(buy.replace("10x",q+"x")+"!");}
 static void pickup(int q)throws Exception{chat(stash);chat("You picked up "+q+" items from your material stash!");}
 static void verify(String label,long session,long total)throws Exception{
   var state=s.getReconciliation();
   var journal=state.getJournal();
   long last=SackForgeReview.field(PickupJournal.class,"evidenceSequence").getLong(journal);
   int purchases=0,moves=0;
   for(long id=1;id<=last;id++){purchases+=state.getDeliveries().balance(id);moves+=s.getTransfers().balance(M,id);}
   long a=bucket.getSessionItems().getOrDefault(M,0L),b=bucket.getTotalItems().getOrDefault(M,0L);
   boolean ok=a==session && b==total;
   if(!ok)failed++;
   System.out.printf("CASE|%d|%s|%s|%d|%d|%d|%d|%d|%d|%s%n",++n,label,ok?"pass":"diff",session,a,total,b,purchases,moves,journal.reviewSummary());
 }
 static void done(String label,int exp)throws Exception{stay(4200);verify(label,exp,exp);}
 static void reset(boolean all)throws Exception{
   var rev=SackForgeReview.field(bucket.getClass(),"sessionRevision");
   rev.setLong(bucket,rev.getLong(bucket)+1);bucket.getSessionItems().clear();
   if(all){rev=SackForgeReview.field(bucket.getClass(),"totalRevision");rev.setLong(bucket,rev.getLong(bucket)+1);bucket.getTotalItems().clear();}
 }
 static void gapTests()throws Exception{
   for(boolean first:new boolean[]{true,false})for(int delay:new int[]{0,400,550,600,650,800,1000,1500,2100}){
     start(M);scan(200,10,0);scan(200,15,0);stay(800);
     if(first)bz(10);else pickup(5);
     stay(delay);if(first)pickup(5);else bz(10);
     stay(3200);sack(3);done("gap "+(first?"BZ":"Stash")+" first "+delay,3);
   }
   for(int fresh:new int[]{0,3})for(int split:new int[]{0,1,2,3})for(boolean first:new boolean[]{true,false}){
     start(M);
     if(split==0){scan(200,15+fresh,0);}
     if(split==1){scan(200,10,0);scan(200,15+fresh,0);}
     if(split==2){scan(200,10+fresh,0);scan(200,15+fresh,0);}
     if(split==3){scan(200,6,0);scan(200,10,0);scan(200,15+fresh,0);}
     stay(800);if(first){bz(10);notice();}else{notice();bz(10);}
     done("split "+split+" "+fresh+" real BZfirst="+first,fresh);
   }
 }
 static void stackTests()throws Exception{
   for(int count:new int[]{1,2,3})for(boolean toBag:new boolean[]{true,false})for(boolean late:new boolean[]{true,false}){
     start(M);
     if(!late)for(int i=0;i<count;i++)bz(10);
     for(int i=1;i<=count;i++)scan(200,10*i,0);
     stay(800);
     if(late)for(int i=0;i<count;i++)bz(10);
     stay(2300);if(toBag)scan(200,10*count+3,0);else sack(3);
     done("BZ count="+count+" freshBag="+toBag+" late="+late,3);
   }
   for(int count:new int[]{1,2,3})for(boolean late:new boolean[]{true,false}){
     start(M);if(!late)for(int i=0;i<count;i++)notice();
     for(int i=1;i<=count;i++)scan(200,5*i,0);stay(800);
     if(late)for(int i=0;i<count;i++)notice();
     stay(2300);scan(200,5*count+3,0);done("Stash count="+count+" late="+late,3);
   }
   for(int lag:new int[]{0,400,800,1400,2100}){
     start(M);scan(200,10,0);stay(800);scan(200,12,0);notice();stay(lag);bz(10);scan(200,15,0);stay(2600);sack(3);done("split Stash 2+3 BZ delay "+lag,3);
   }
 }
 static void boundaries()throws Exception{
   for(boolean all:new boolean[]{false,true})for(boolean receiptFirst:new boolean[]{false,true})for(boolean gui:new boolean[]{false,true}){
     start(M);scan(200,5,0);stay(800);reset(all);
     if(gui)open("Material Stash",5,5);
     if(receiptFirst){notice();stay(800);}
     scan(200,10,0);if(!receiptFirst)notice();if(gui)close(10);stay(3000);
     scan(200,13,0);stay(1000);verify("reset all="+all+" Stash noticeFirst="+receiptFirst+" gui="+gui,3,all?3:8);
   }
   for(boolean all:new boolean[]{false,true})for(boolean gui:new boolean[]{false,true}){
     start(M);scan(200,10,0);stay(800);reset(all);
     if(gui)open("Bazaar",10,0);
     bz(10);scan(200,20,0);if(gui)close(20);stay(3000);scan(200,23,0);stay(1000);
     verify("reset all="+all+" BZ new purchase gui="+gui,3,all?3:13);
   }
   for(boolean warp:new boolean[]{false,true})for(boolean gui:new boolean[]{false,true}){
     start(M);bz(10);if(gui)open("Material Stash",0,5);scan(200,15,0);notice();if(gui)close(15);
     if(warp)s.onWorldChanged(time);
     stay(6000);sack(3);done("delivered mixed 15 warp="+warp+" gui="+gui,3);
   }
   for(boolean paused:new boolean[]{true,false})for(boolean gui:new boolean[]{true,false}){
     start(M);scan(200,10,0);stay(800);
     if(paused)ActivityBucket.INSTANCE.setPaused(true);
     if(gui)open("Material Stash",10,5);
     notice();stay(900);scan(200,15,0);if(gui)close(15);stay(2600);
     ActivityBucket.INSTANCE.setPaused(false);scan(200,18,0);done("pause="+paused+" stash same name after real 10 gui="+gui,13);
   }
 }
 static void sackAndBuy()throws Exception{
   for(boolean gui:new boolean[]{true,false})for(boolean first:new boolean[]{true,false})for(int wait:new int[]{0,800,2600}){
     start(M);if(gui)open("Material Stash",0,5);
     if(first)chat(buy+" into your sacks!");
     scan(200,5,0);notice();if(gui)close(5);stay(wait);
     if(!first)chat(buy+" into your sacks!");
     sack(13);done("direct sack BZ + stash gui="+gui+" first="+first+" wait="+wait,3);
   }
   for(boolean gui:new boolean[]{true,false})for(boolean ready:new boolean[]{true,false})for(int lag:new int[]{0,800,2200}){
     start(M);if(gui)open("Mining Sack",0,5);
     scan(200,5,0);if(gui)close(5);
     if(ready)sack(-5);
     stay(lag);bz(10);scan(200,15,0);
     if(!ready)sack(-5);
     stay(2400);sack(3);done("withdraw then BZ gui="+gui+" earlyMinus="+ready+" lag="+lag,3);
   }
 }
 public static void main(String[] args)throws Exception{
    ItemTable.INSTANCE.init();gapTests();stackTests();boundaries();sackAndBuy();
    System.out.printf("TOTAL %d FAIL %d%n",n,failed);
 }
}
