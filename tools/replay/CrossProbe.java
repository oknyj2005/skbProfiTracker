public class CrossProbe extends Recheck {
 static void notice()throws Exception {chat(stash);chat(take);}
 static void cross(boolean gui,String timing,int fresh,boolean sackFresh)throws Exception {
    start(M);
    if(!timing.equals("merged")){
       scan(200,10,0);stay(800);
    }
    int base=timing.equals("merged")?0:10;
    if(gui)open("Material Stash",base,5);
    switch(timing){
      case "merged":scan(200,15+fresh,0);notice();chat(buy+"!");break;
      case "stashThenBZ":scan(200,15+fresh,0);notice();chat(buy+"!");break;
      case "BZThenStash":scan(200,15+fresh,0);chat(buy+"!");notice();break;
      case "between":scan(200,15+fresh,0);chat(stash);chat(buy+"!");chat(take);break;
      case "split":scan(200,12,3);scan(200,15+fresh,0);notice();chat(buy+"!");break;
      case "afterSettlement":scan(200,15+fresh,0);stay(800);notice();chat(buy+"!");break;
      case "beforeScan":notice();chat(buy+"!");scan(200,15+fresh,0);break;
      case "splitNotice":scan(200,12,3);notice();chat(buy+"!");scan(200,15+fresh,0);break;
    }
    if(gui)close(15+fresh);
    if(sackFresh){stay(2600);sack(3);}
    check(timing+" gui="+gui+" inventoryFresh="+fresh+" sackFresh="+sackFresh,fresh+(sackFresh?3:0));
 }
 public static void main(String[] a)throws Exception{
    com.skbprofitracker.items.ItemTable.INSTANCE.init();
    for(String timing:new String[]{"merged","stashThenBZ","BZThenStash","between","split","afterSettlement","beforeScan","splitNotice"})
     for(boolean gui:new boolean[]{true,false}) for(int fresh:new int[]{0,3}) for(boolean sackFresh:new boolean[]{false,true})cross(gui,timing,fresh,sackFresh);
    helmet(true);
    for(int lag:new int[]{2100,16000,64000,65000,65200}){
      start(D);chat(normal);stay(lag);chat(del);check("helmet late delete "+lag,0);
      // A result alone cannot identify an older kill beyond the announcement grace.
      start(D);chat(normal);stay(lag);chat(dbl);check("helmet late double "+lag,lag>5000?0:2);
      start(D);chat(normal);stay(lag-200);scan(200,1,0);check("helmet late delivery "+lag,lag>65000?0:1);
    }
    helmet(false);
    start(D);chat(normal);stay(3000);chat(del);check("booked then delete",0);
    start(D);chat(normal);stay(3000);chat(dbl);check("booked then double",2);
    System.out.printf("TOTAL %d FAIL %d%n",n,failed);
 }
}
