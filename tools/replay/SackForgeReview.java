import com.skbprofitracker.environment.ConnectionEnvironment;
import com.skbprofitracker.environment.TrackingEnvironment;
import com.skbprofitracker.environment.TrackingScope;
import com.skbprofitracker.events.models.ChatEvent;
import com.skbprofitracker.events.publishers.InventoryItemPickupPublisher;
import com.skbprofitracker.events.publishers.PickupSettlement;
import com.skbprofitracker.events.publishers.SacksItemPickupPublisher;
import com.skbprofitracker.tracker.Activity;
import com.skbprofitracker.tracker.ActivityBucket;
import com.skbprofitracker.tracker.PickupHistory;
import com.skbprofitracker.utils.data.PersistentDataManager;
import net.minecraft.network.chat.Component;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Objects;

public final class SackForgeReview {
    private static final String SLICE = ActivityBucket.MINING_NORMAL;
    private static final Class<InventoryItemPickupPublisher> INVENTORY = InventoryItemPickupPublisher.class;

    @SuppressWarnings("unchecked")
    static TrackingScope setUp(long now, boolean forgeConfirmed) throws Exception {
        PersistentDataManager.INSTANCE.reset();
        var state = (ConnectionEnvironment<Object>) field(TrackingEnvironment.class, "state").get(null);
        Object connection = new Object();
        state.connect(connection, "hypixel.net", now - 30_000);
        field(TrackingEnvironment.class, "readyForCapture").setBoolean(null, true);
        TrackingScope scope = Objects.requireNonNull(TrackingEnvironment.INSTANCE.getCaptureScope());

        var history = (PickupHistory<ActivityBucket.PickupTarget>) field(ActivityBucket.class, "bucketHistory").get(null);
        history.clear();
        history.record(scope, new ActivityBucket.PickupTarget(Activity.MINING, SLICE, scope), now - 10_000);
        history.record(scope, null, now - 1_000);
        var forge = PickupSettlement.INSTANCE.session(scope).getForge();
        if (forgeConfirmed) forge.noteProcessConfirmed(now - 900);
        return scope;
    }

    static void craftChat(String text) throws Exception {
        method(SacksItemPickupPublisher.class, "onChat", ChatEvent.class).invoke(SacksItemPickupPublisher.INSTANCE,
            new ChatEvent(Component.literal(text), text));
        method(INVENTORY, "onChat", String.class).invoke(InventoryItemPickupPublisher.INSTANCE, text);
    }

    static void receiveSack(Component message) throws Exception {
        var sacks = SacksItemPickupPublisher.INSTANCE;
        method(SacksItemPickupPublisher.class, "onChat", ChatEvent.class)
            .invoke(sacks, new ChatEvent(message, message.getString()));
        Thread.sleep(650);
        PickupSettlement.INSTANCE.session(TrackingEnvironment.INSTANCE.getCaptureScope()).tick(System.currentTimeMillis(), () -> false);
    }

    static Field field(Class<?> owner, String name) throws Exception {
        Field result = owner.getDeclaredField(name);
        result.setAccessible(true);
        return result;
    }

    static Method method(Class<?> owner, String name, Class<?>... params) throws Exception {
        Method result = owner.getDeclaredMethod(name, params);
        result.setAccessible(true);
        return result;
    }

}
