import com.skbprofitracker.tracker.ActivityBucket;
import static com.skbprofitracker.utils.GuiUtils.time;

public class Additional extends UpgradeQA {
    public static void main(String[] args) throws Exception {
        com.skbprofitracker.items.ItemTable.INSTANCE.init();
        String hand = "CRAZY RARE DROP! (Severed Hand) (+184\uE01A Magic Find)";
        for (boolean fresh : new boolean[]{false, true}) {
            start("SEVERED_HAND");
            if (fresh) chat(hand);
            chat("RARE! Severed Hand (+7.61M)");
            for (int i = 0; i < 95; i++) scan(200, 0, 0);
            if (bucket.getSessionItems().getOrDefault(key, 0L) != (fresh ? 1L : 0L) ||
                bucket.getTotalItems().getOrDefault(key, 0L) != (fresh ? 1L : 0L))
                throw new AssertionError("full inventory before withdrawal fresh=" + fresh);
            chat("From stash: Severed Hand");
            chat("You picked up all items from your item stash!");
            chat("From stash: Ender Pearl");
            chat("From stash: Ender Pearl (x2)");
            chat("You picked up 32 items from your material stash!");
            scan(200, 1, 0);
            end("item and material stash together fresh=" + fresh, fresh ? 1 : 0);
        }
        start("SEVERED_HAND");
        chat(hand);
        scan(200, 1, 0);
        end("announced hand in inventory", 1);
        start(D);
        chat(normal);
        scan(2200, 0, 0);
        if (bucket.getTotalItems().getOrDefault(D,0L) != 1L) throw new AssertionError("missing initial credit");
        time += 14000;
        chat(del);
        end("unbound result after 16s cannot delete an earlier kill", 1);

        start(D);
        chat(normal);
        scan(2200, 0, 0);
        bucket.getSessionItems().clear();
        var revision = SackForgeReview.field(bucket.getClass(), "sessionRevision");
        revision.setLong(bucket, revision.getLong(bucket) + 1);
        bucket.getSessionItems().put(D, 1L);
        bucket.getTotalItems().put(D, 2L);
        chat(del);
        end("late delete respects reset and new stock", 1);

        start(D);
        chat(normal);
        s.onWorldChanged(time + 100);
        end("notice survives world change", 1);

        start(D);
        chat(normal);
        ActivityBucket.INSTANCE.setPaused(true);
        scan(2100, 0, 0);
        ActivityBucket.INSTANCE.setPaused(false);
        end("resume settles announcement received before pause", 1);

        start(D);
        chat(normal);
        var old = s;
        start(D);
        old.tick(time + 3000, () -> false);
        end("disconnected session cannot post", 0);

        start(M);
        scan(100, 120, 0);
        scan(900, 120, 0);
        time += 300;
        chat(buy.replace("10x", "100x") + "!");
        end("late purchase mixed after booking", 20);

        start(M);
        open("Mining Sack", 0, 10);
        scan(200, 13, 0);
        close(13);
        sack(-10);
        end("withdraw 10 plus independent 3", 3);

        start(M);
        open("Material Stash", 0, 7);
        scan(200, 0, 0);
        chat("You have successfully transferred your items from this stash to your sacks!");
        sack(10);
        end("measured stash transfer plus fresh", 3);

        start(M);
        chat(stash);
        chat(take);
        scan(200, 2, 0);
        scan(200, 8, 0);
        end("two then six with five transferred", 3);

        start(M);
        forge(4);
        chat("Your inventory is full!");
        close(0);
        scan(2200, 4, 0);
        end("failed claim identical quantity", 4);

        start(M);
        chat(buy.replace("10x", "600x") + "!");
        scan(200, 600, 0);
        open("Confirm Process", 600, 0);
        s.getForge().noteProcessConfirmed(time);
        scan(200, 0, 0);
        sack(620);
        end("600 straight to forge then 620 fresh", 620);

        start(M);
        chat(buy.replace("10x", "100x") + "!");
        scan(200, 60, 0);
        sack(40);
        end("shared delivery budget 60 plus 40", 0);

        start(M);
        open("Mining Sack", 0, 100);
        scan(200, 100, 0);
        close(100);
        sack(-100);
        scan(1200, 100, 0);
        sack(80);
        end("100 still held then 80 fresh", 80);

        start(W);
        open("Personal Vault", 0, 64);
        scan(200, 0, 0);
        close(0);
        scan(300, 67, 0);
        end("vault loss persists after Esc", 3);

        System.out.printf("ADDITIONAL %d FAIL %d%n", n, failed);
        if (failed != 0) throw new AssertionError("additional regressions");
    }
}
