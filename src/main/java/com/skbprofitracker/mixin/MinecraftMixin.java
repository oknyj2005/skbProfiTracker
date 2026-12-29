package com.skbprofitracker.mixin;

import com.skbprofitracker.events.publishers.InventoryItemPickupPublisher;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
    @Inject(method = "startAttack", at = @At("HEAD"))
    private void skbprofitracker$onSackAttack(CallbackInfoReturnable<Boolean> cir) {
        InventoryItemPickupPublisher.INSTANCE.onHandSackUse();
    }

    @Inject(method = "startUseItem", at = @At("HEAD"))
    private void skbprofitracker$onSackUse(CallbackInfo ci) {
        InventoryItemPickupPublisher.INSTANCE.beginItemUse();
        InventoryItemPickupPublisher.INSTANCE.onHandSackUse();
    }

    @Inject(method = "startUseItem", at = @At("RETURN"))
    private void skbprofitracker$finishItemUse(CallbackInfo ci) {
        InventoryItemPickupPublisher.INSTANCE.endItemUse();
    }
}
