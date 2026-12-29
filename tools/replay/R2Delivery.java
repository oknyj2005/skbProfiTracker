import com.skbprofitracker.tracker.BucketLedger;
import com.skbprofitracker.items.ItemTable;
import com.skbprofitracker.utils.data.PersistentDataManager;
import java.util.Set;
import static com.skbprofitracker.utils.GuiUtils.*;

public class R2Delivery extends ReportChecks {
    static void verify(String label,long expected) {
        expect(label+" session",qty(M),expected);
        expect(label+" total",bucket.getTotalItems().getOrDefault(M,0L),expected);
    }
    static void edit(long delta) {
        var data=PersistentDataManager.INSTANCE.getActiveData();
        data.setMiningFilter("Mining");
        data.setViewMode("SESSION");
        var ledger=BucketLedger.INSTANCE;
        ledger.editItem(ledger.currentTarget(),M,delta);
    }
    public static void main(String[] args)throws Exception {
        ItemTable.INSTANCE.init();
        for (var source : new String[]{"forge","bazaar","supercraft"}) {
            start(M);
            var d=s.getReconciliation().getDeliveries();
            long first=d.record(Set.of(M),4,time,true,"forge",false);
            long second=d.record(Set.of(M),2,time+500,true,source,false);
            expect("F1 "+source,d.takeInventory(M,2,time+1000,Long.MAX_VALUE,null),2);
            expect("F1 first",d.balance(first),4);
            expect("F1 next",d.balance(second),0);
        }
        for(int lag:new int[]{4000,18500,31000}){
            start(M);forge(4);close(0);scan(900,2,0);stay(lag);
            sack(lag==4000?3:2);stay(3000);
            verify("F2 split "+lag,lag==4000?1:0);
        }
        for(String product:new String[]{"REFINED_MITHRIL","REFINED_TITANIUM","REFINED_TUNGSTEN","REFINED_UMBER",
                "MITHRIL_PLATE","TUNGSTEN_PLATE","UMBER_PLATE","GEMSTONE_MIXTURE","GLACITE_AMALGAMATION","BEJEWELED_HANDLE"}){
            start(M); key=product; scan(200,1,0);stay(3500);
            expect("F2 "+product,qty(product),0);
        }
        start(M);
        bucket.getSessionItems().put(M,100L);bucket.getTotalItems().put(M,100L);
        scan(200,50,0);stay(900);edit(-1);verify("L1 edit",149);
        chat(buy.replace("10x","50x")+"!");stay(3200);verify("L1 receipt",100);
        scan(200,51,0);stay(2500);verify("L1 next",101);
        start(M);open("Mining Sack",0,64);scan(200,64,0);close(64);stay(2700);
        verify("L1 provisional",64);edit(-64);verify("L1 deleted",0);
        sack(-64);stay(800);scan(200,67,0);stay(3000);verify("L1 withdrawal",3);
        for(int i=0;i<3;i++){
            start(M);
            if(i!=1){sack(i==0?100:10);stay(1200);}
            if(i!=0){scan(200,10,0);stay(900);}
            if(i==1){sack(50);stay(1100);}else{scan(200,i==0?50:60,0);stay(900);}
            chat(buy.replace("10x","50x")+"!");stay(4100);
            verify("C2 "+i,i==0?100:i==1?10:20);
        }
        start(M);
        sack(50); stay(1000); scan(200,50,0); stay(800);
        chat(buy.replace("10x","50x")+"!"); stay(4100);
        verify("C2 equal stacks stay unresolved",100);
        if(s.getReconciliation().getJournal().reviewSummary().isEmpty())
            throw new AssertionError("C2 ambiguous channels missing review");
        if(errors!=0)throw new AssertionError(errors+" mismatches");
        System.out.println("R2 Delivery PASS");
    }
}

