import com.skbprofitracker.environment.TrackingScope;
import com.skbprofitracker.events.models.ChatEvent;
import com.skbprofitracker.events.publishers.CorpseLootPublisher;
import com.skbprofitracker.events.publishers.InventoryItemPickupPublisher;
import com.skbprofitracker.events.publishers.PickupSettlement;
import com.skbprofitracker.tracker.Activity;
import com.skbprofitracker.tracker.ActivityBucket;
import com.skbprofitracker.utils.WorldUtils;
import com.skbprofitracker.utils.data.BucketData;
import com.skbprofitracker.utils.data.PersistentDataManager;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;


public final class GameplayAudit {
    private static final ActivityBucket ACTIVITY = ActivityBucket.INSTANCE;
    private static final String MINING = ActivityBucket.MINING_NORMAL;

    static TrackingScope setup(String world, String zone, Activity current) throws Exception {
        set(WorldUtils.class, "cachedIsInSkyblock", true);
        set(WorldUtils.class, "cachedWorldName", world);
        set(WorldUtils.class, "cachedZoneName", zone);
        set(ActivityBucket.class, "world", world);
        set(ActivityBucket.class, "zone", zone);
        set(ActivityBucket.class, "current", null);
        ACTIVITY.setPaused(false);
        TrackingScope scope = SackForgeReview.setUp(System.currentTimeMillis(), false);
        set(ActivityBucket.class, "current", current);
        return scope;
    }

    private static void corpseChat(String text) throws Exception {
        SackForgeReview.method(CorpseLootPublisher.class, "init$lambda$1", ChatEvent.class)
            .invoke(null, new ChatEvent(Component.literal(text), text));
    }

    static void inventoryGain(TrackingScope scope, String key, int amount) throws Exception {
        long now = System.currentTimeMillis();
        var settlement = PickupSettlement.INSTANCE.session(scope);
        settlement.queueInventory(key, amount, now, new ActivityBucket.PickupTarget(Activity.MINING, MINING, scope), false, false, 0);
        settlement.settleInventory(now + 700);
    }

    static void sack(String heading, String detail) throws Exception {
        var hover = new HoverEvent.ShowText(Component.literal(detail));
        var message = Component.literal("[Sacks]")
            .append(Component.literal(heading).withStyle(style -> style.withHoverEvent(hover)))
            .append(Component.literal(". (Last 5s.)"));
        SackForgeReview.receiveSack(message);
    }

    static BucketData mining(String slice) {
        return PersistentDataManager.INSTANCE.getActiveData().miningTypeBucket(slice);
    }

    static void set(Class<?> owner, String name, Object value) throws Exception {
        SackForgeReview.field(owner, name).set(null, value);
    }

}
