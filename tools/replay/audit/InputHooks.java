import com.skbprofitracker.capture.ConsumableClick;
import com.skbprofitracker.events.publishers.InventoryItemPickupPublisher;
import com.skbprofitracker.mixin.MinecraftMixin;
import com.skbprofitracker.mixin.MultiPlayerGameModeMixin;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerInput;
import org.spongepowered.asm.mixin.injection.Inject;
import java.lang.reflect.Method;
import java.util.Arrays;

// Invoke the real mixin callbacks. Only the reads of live slot data and the held Sack are replaced.
public class InputHooks {
    private static int observed;
    private static int checked;

    public static void record(int menu, int slot) {
        if (menu != 8 || slot != 12) throw new AssertionError("wrong container or slot");
        observed++;
    }

    private static Method hook(Class<?> cls, String name, String target, String at) {
        var result = Arrays.stream(cls.getDeclaredMethods())
            .filter(method -> method.getName().equals("skbprofitracker$" + name)).findFirst().orElseThrow();
        Inject inject = result.getAnnotation(Inject.class);
        if (!Arrays.asList(inject.method()).contains(target) || !inject.at()[0].value().equals(at))
            throw new AssertionError("wrong injection " + name);
        result.setAccessible(true);
        return result;
    }

    public static void main(String[] args) throws Exception {
        Minecraft.class.getDeclaredMethod("startUseItem");
        MultiPlayerGameMode.class.getDeclaredMethod("handleContainerInput",
            int.class, int.class, int.class, ContainerInput.class, Player.class);
        var before = hook(MultiPlayerGameModeMixin.class, "onBeforeContainerInput", "handleContainerInput", "HEAD");
        var mode = new MultiPlayerGameModeMixin();
        for (var input : ContainerInput.values()) {
            for (int key : new int[]{-1,0,1,2,3,4,5,6,7,8,9,40}) {
                observed = 0;
                before.invoke(mode, 8, 12, key, input, null, null);
                boolean expected = switch(input) {
                    case PICKUP, QUICK_MOVE -> true;
                    case SWAP -> key >= 0 && key <= 8;
                    default -> false;
                };
                if (observed != (expected ? 1 : 0)) throw new AssertionError(input+" "+key);
                checked++;
            }
        }
        var start = hook(MinecraftMixin.class, "onSackUse", "startUseItem", "HEAD");
        var end = hook(MinecraftMixin.class, "finishItemUse", "startUseItem", "RETURN");
        var game = new MinecraftMixin() {};
        var click = (ConsumableClick)SackForgeReview.field(InventoryItemPickupPublisher.class, "click").get(null);
        for (int i = 0; i < 2; i++) {
            start.invoke(game, new Object[]{null});
            if (!click.claim(true) || click.claim(true) || !click.claim(false) || click.claim(false))
                throw new AssertionError("duplicate hand or lost rapid click");
            end.invoke(game, new Object[]{null});
            if (!click.claim(true) || !click.claim(true)) throw new AssertionError("leaked click");
            checked++;
        }
        System.out.println("INPUT "+checked+" FAIL 0");
    }
}
