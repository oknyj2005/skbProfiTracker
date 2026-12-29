import com.skbprofitracker.capture.SlayerCoinFlow;
import com.skbprofitracker.capture.PickupJournal;
import com.skbprofitracker.items.ItemTable;
import com.skbprofitracker.tracker.*;
import java.math.BigDecimal;
import static com.skbprofitracker.utils.GuiUtils.time;

/** Uses the replay scanner, the real announcement parser and offline reset scope. */
public class R2Slayer extends Recheck {
    static int checks;
    static void expect(String label, long actual, long expected) {
        if (actual != expected) throw new AssertionError(label + " got=" + actual + " want=" + expected);
        checks++;
    }
    static void balance(String label, long expected) {
        expect(label + " session", bucket.getSessionItems().getOrDefault(key,0L), expected);
        expect(label + " total", bucket.getTotalItems().getOrDefault(key,0L), expected);
    }
    static void dice() throws Exception {
        for (String result : new String[]{dbl, "JACKPOT! You just DOUBLED 2x High Class Archfiend Dice!"}) {
            for (String mode : new String[]{"slow", "split", "stash"}) {
                start(D);
                chat(normal.replace("(High", "(2x High"));
                chat(result);
                if (mode.equals("split")) scan(200,1,0);
                stay(2000);
                balance("SL1 " + mode + " before arrival", 2);
                if (mode.equals("stash")) {
                    chat("From stash: High Class Archfiend Dice");
                    chat("You picked up 2 items from your item stash!");
                }
                scan(200,2,0);
                stay(4000);
                balance("SL1 " + mode + " after arrival", 2);
            }
        }
    }
    static void rounds() throws Exception {
        for (int lag : new int[]{5000,5001,16000,64000}) {
            start(D);
            chat(normal);
            scan(200,1,0);
            stay(4800);
            time+=lag-5000;
            chat(del);
            stay(2500);
            balance("SL2 same-world correction cutoff "+lag,lag==5000?0:1);
            if (lag>5000 && s.getReconciliation().getJournal().reviewSummary().stream()
                    .noneMatch(r->r.getFirst()==PickupJournal.ReviewReason.DROP))
                throw new AssertionError("unmatched result missing from review "+lag);
        }
        for (boolean warp : new boolean[]{false,true}) for (String result : new String[]{del,dbl}) {
            start(D);
            chat(normal);
            scan(200,1,0);
            stay(9800);
            if (warp) s.onWorldChanged(time);
            stay(15000);
            chat(result);
            stay(50);
            balance("SL2 immediate old kill",1);
            if (warp) chat(normal);
            stay(3500);
            balance("SL2 after wait warp=" + warp, warp && result.equals(dbl) ? 3 : 1);
        }
    }
    static void revenant(String item) throws Exception {
        start("SEVERED_HAND");
        key=item;
    }
    static void stashAndSack() throws Exception {
        revenant("WARDEN_HEART");
        chat("INSANE DROP! (Warden Heart)");
        chat("One or more items didn't fit in your inventory and were added to your item stash!");
        stay(3000);
        chat("From stash: Warden Heart");
        chat("You picked up 1 item from your item stash!");
        scan(200,1,0);
        stay(4000);
        balance("SL3 measured item pickup",1);

        revenant("REVENANT_VISCERA");
        chat("RARE DROP! (Revenant Viscera)");
        stay(3000);
        chat("From stash: Revenant Viscera");
        chat("You picked up all items from your material stash!");
        scan(200,1,0);
        stay(4800);
        balance("SL3 old material stash",0);
        s.getDrops().delivery(key,1,time,"sack",20000,"Revenant Horror",time-5000,time-5000);
        stay(4000);
        balance("SL3 real sack",1);

        for (int amount : new int[]{1,2}) for (int lag : new int[]{18000,35000}) {
            revenant("FOUL_FLESH");
            for (int i=0;i<amount;i++) {
                chat("RARE DROP! (Foul Flesh)");
                stay(3000);
            }
            s.onWorldChanged(time);
            stay(lag);
            s.getDrops().delivery(key,amount,time,"sack",20000,null,time-5000,time-5000);
            stay(3500);
            balance("SL3 merged cross-world Sack " + lag,amount);
        }
        revenant("FOUL_FLESH");
        chat("RARE DROP! (Foul Flesh)");
        stay(3000);
        s.onWorldChanged(time);
        time+=35001;
        s.getDrops().delivery(key,1,time,"sack",60000,null,time-45000,time-45000);
        stay(3500);
        balance("SL3 dated Sack outside the cross-world window",0);
    }
    static void costs() {
        for (int lag : new int[]{50,200,300,2500,2501}) for (boolean bank : new boolean[]{true,false}) {
            var flow=new SlayerCoinFlow();
            if (bank) flow.bankCharge(new SlayerCoinFlow.Charge(BigDecimal.valueOf(50000),true),10000);
            flow.walletDebit(BigDecimal.valueOf(12000),10000);
            flow.questEnded();
            flow.start(10000+lag,true);
            flow.observeSlice("Revenant Horror");
            long[] cost={0};
            flow.settle(16000, x->{cost[0]+=x.getCharge().getCoins().longValue();return kotlin.Unit.INSTANCE;});
            expect("C1 bank="+bank+" lag="+lag,cost[0],lag>2500 ? 0 : bank ? 50000 : 12000);
        }
        var flow=new SlayerCoinFlow();
        flow.start(10000,true);
        flow.observeSlice("Revenant Horror");
        flow.bankCharge(new SlayerCoinFlow.Charge(BigDecimal.valueOf(50000),true),10100);
        flow.questEnded();
        flow.start(10300,true);
        flow.observeSlice("Inferno Demonlord");
        long[] cost={0,0};
        flow.settle(16000,x->{
            cost[x.getSlice().equals("Revenant Horror")?0:1]+=x.getCharge().getCoins().longValue();
            return kotlin.Unit.INSTANCE;
        });
        expect("C1 prior fee retained",cost[0],50000);
        expect("C1 no double spend",cost[1],0);
        flow.clear();
        flow.bankCharge(new SlayerCoinFlow.Charge(BigDecimal.valueOf(50000),true),10000);
        flow.bankCharge(new SlayerCoinFlow.Charge(BigDecimal.valueOf(20000),true),10100);
        flow.walletDebit(BigDecimal.valueOf(12000),10100);
        flow.questEnded();
        flow.start(10300,true);
        flow.observeSlice("Inferno Demonlord");
        flow.settle(16000,x->{throw new AssertionError("C1 conflicting banks must not fall back to wallet");});
    }
    static void glacite() throws Exception {
        for (String slice : new String[]{"Mining",BucketLedger.ALL,"Nucleus"}) {
            for (TrackerViewMode mode : new TrackerViewMode[]{TrackerViewMode.SESSION,TrackerViewMode.TOTAL}) {
                start(M);
                var owner=ActivityBucket.class;
                var gate=(CrystalHollowsGate)SackForgeReview.field(owner,"gate").get(null);
                GameplayAudit.set(owner,"world","Glacite Mineshafts");
                gate.restoreMiningSignal(time,"mining");
                SackForgeReview.method(owner,"onWorldChanged").invoke(ActivityBucket.INSTANCE);
                if (SackForgeReview.field(owner,"pendingGlaciteTransfer").get(null)==null)
                    throw new AssertionError("missing initial Glacite transfer");
                time+=2000;
                if (!BucketLedger.INSTANCE.reset(new TrackerViewTarget(Activity.MINING,slice,mode,scope)))
                    throw new AssertionError("offline reset unavailable");
                time+=3000;
                GameplayAudit.set(owner,"world","Dwarven Mines");
                GameplayAudit.set(owner,"zone","Dwarven Base Camp");
                GameplayAudit.set(owner,"current",Activity.MINING);
                SackForgeReview.method(owner,"resumeGlaciteTransfer",long.class).invoke(ActivityBucket.INSTANCE,time);
                expect("L3 "+slice+" "+mode,gate.hasActiveSignal(time,60000)?1:0,slice.equals("Nucleus")?1:0);
                if (!slice.equals("Nucleus")) {
                    expect("L3 session elapsed",bucket.getSessionElapsedSeconds(),0);
                    expect("L3 total elapsed",bucket.getTotalElapsedSeconds(),0);
                }
            }
        }
    }
    public static void main(String[] args) throws Exception {
        ItemTable.INSTANCE.init();
        helmet(true);
        dice();
        rounds();
        stashAndSack();
        helmet(false);
        costs();
        glacite();
        System.out.println("R2 Slayer + Glacite PASS " + checks);
    }
}
