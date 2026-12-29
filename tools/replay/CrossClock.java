import com.skbprofitracker.items.ItemTable;
public class CrossClock extends ClockCheck {
 static void bz()throws Exception{SackForgeReview.craftChat("[Bazaar] Bought 10x Enchanted Mithril for 10,000 coins!");}
 static void pickup()throws Exception{SackForgeReview.craftChat("From stash: Enchanted Mithril");SackForgeReview.craftChat("You picked up 5 items from your material stash!");}
 public static void main(String[]args)throws Exception{
  ItemTable.INSTANCE.init();
  for(String order:new String[]{"control","bzFirst","bothSettled","chatFirst","split"}){
   setup(false);gain(M,10);waitMs(900);
   switch(order){
    case "control" -> {gain(M,5);pickup();bz();}
    case "bzFirst" -> {gain(M,5);bz();pickup();}
    case "bothSettled" -> {gain(M,5);waitMs(800);pickup();bz();}
    case "chatFirst" -> {pickup();bz();gain(M,5);}
    case "split" -> {gain(M,2);pickup();bz();gain(M,3);}
   }
   waitMs(2200);print(order,M,0);
   GameplayAudit.sack(" +3 items","Added items:\n+3 Enchanted Mithril (Mining Sack)");print(order+" then fresh +3",M,3);
  }
 }
}
