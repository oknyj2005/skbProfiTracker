public class Mixed extends Recheck {
 static void run(int amount,boolean late,boolean fresh,boolean screen)throws Exception{
    start(M);
    if(!late)chat(buy+"!");
    scan(200,10,0);stay(800);
    if(screen)open("Material Stash",10,amount);
    scan(200,10+amount,0);
    chat(stash);chat("You picked up "+amount+" items from your material stash!");
    if(late)chat(buy+"!");
    if(screen)close(10+amount);
    if(fresh){stay(2400);sack(3);}
    check("BZ10 + stash"+amount+" late="+late+" fresh="+fresh+" gui="+screen,fresh?3:0);
 }
 public static void main(String[] a)throws Exception {
   com.skbprofitracker.items.ItemTable.INSTANCE.init();
   for(boolean screen:new boolean[]{true,false})for(boolean late:new boolean[]{true,false})for(int amount:new int[]{5,10})for(boolean fresh:new boolean[]{true,false})run(amount,late,fresh,screen);
   start(M);scan(200,10,0);stay(800);chat(buy+"!");check("late BZ control",0);
   start(M);open("Material Stash",0,5);scan(200,5,0);chat(stash);chat(take);close(5);check("Stash control",0);
   System.out.printf("TOTAL %d FAIL %d%n",n,failed);
 }
}
