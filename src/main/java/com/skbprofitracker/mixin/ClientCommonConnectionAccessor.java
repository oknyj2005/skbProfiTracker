package com.skbprofitracker.mixin;

import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.network.Connection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ClientCommonPacketListenerImpl.class)
public interface ClientCommonConnectionAccessor {
    @Accessor("connection")
    Connection skbprofitracker$getConnection();

    @Accessor("serverData")
    ServerData skbprofitracker$getServerData();
}
