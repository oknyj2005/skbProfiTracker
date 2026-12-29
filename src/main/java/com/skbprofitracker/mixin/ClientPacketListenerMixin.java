package com.skbprofitracker.mixin;

import com.skbprofitracker.environment.TrackingEnvironment;
import com.skbprofitracker.environment.ServerScoreboard;
import com.skbprofitracker.environment.ServerScoreboardSource;
import com.skbprofitracker.events.publishers.InventoryItemPickupPublisher;
import com.skbprofitracker.events.publishers.PurseWatcher;
import com.skbprofitracker.events.publishers.RiftBossPublisher;
import com.skbprofitracker.events.publishers.SlayerDropPublisher;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket;
import net.minecraft.network.protocol.game.ClientboundResetScorePacket;
import net.minecraft.network.protocol.game.ClientboundSetDisplayObjectivePacket;
import net.minecraft.network.protocol.game.ClientboundSetObjectivePacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket;
import net.minecraft.network.protocol.game.ClientboundSetScorePacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public class ClientPacketListenerMixin implements ServerScoreboardSource {
    @Unique
    private static final String SKBPROFITRACKER_PACKET_THREAD_CHECK = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V";

    @Unique
    private final ServerScoreboard skbprofitracker$serverScoreboard = new ServerScoreboard();

    // A new play listener may replace the old one without changing the tracking connection.
    @Unique
    private static long skbprofitracker$systemChatSequence;

    @Override
    public ServerScoreboard getServerScoreboard() {
        return skbprofitracker$serverScoreboard;
    }

    @Inject(method = "handleAddObjective", at = @At(value = "INVOKE", target = SKBPROFITRACKER_PACKET_THREAD_CHECK, shift = At.Shift.AFTER))
    private void skbprofitracker$onObjective(ClientboundSetObjectivePacket packet, CallbackInfo ci) {
        if (skbprofitracker$serverScoreboard.apply(packet)) skbprofitracker$checkSidebarConflict();
    }

    @Inject(method = "handleSetDisplayObjective", at = @At(value = "INVOKE", target = SKBPROFITRACKER_PACKET_THREAD_CHECK, shift = At.Shift.AFTER))
    private void skbprofitracker$onDisplayObjective(ClientboundSetDisplayObjectivePacket packet, CallbackInfo ci) {
        if (skbprofitracker$serverScoreboard.apply(packet)) skbprofitracker$checkSidebarConflict();
    }

    @Inject(method = "handleSetScore", at = @At(value = "INVOKE", target = SKBPROFITRACKER_PACKET_THREAD_CHECK, shift = At.Shift.AFTER))
    private void skbprofitracker$onScore(ClientboundSetScorePacket packet, CallbackInfo ci) {
        if (skbprofitracker$serverScoreboard.apply(packet)) skbprofitracker$checkSidebarConflict();
    }

    @Inject(method = "handleResetScore", at = @At(value = "INVOKE", target = SKBPROFITRACKER_PACKET_THREAD_CHECK, shift = At.Shift.AFTER))
    private void skbprofitracker$onResetScore(ClientboundResetScorePacket packet, CallbackInfo ci) {
        if (skbprofitracker$serverScoreboard.apply(packet)) skbprofitracker$checkSidebarConflict();
    }

    @Inject(method = "handleSetPlayerTeamPacket", at = @At(value = "INVOKE", target = SKBPROFITRACKER_PACKET_THREAD_CHECK, shift = At.Shift.AFTER))
    private void skbprofitracker$onTeam(ClientboundSetPlayerTeamPacket packet, CallbackInfo ci) {
        if (skbprofitracker$serverScoreboard.apply(packet)) skbprofitracker$checkSidebarConflict();
    }

    @Unique
    private void skbprofitracker$checkSidebarConflict() {
        TrackingEnvironment.INSTANCE.onServerScoreboardChanged((ClientPacketListener) (Object) this);
    }
    @Inject(method = "handleSystemChat", at = @At("RETURN"))
    private void skbprofitracker$onSystemChat(ClientboundSystemChatPacket packet, CallbackInfo ci) {
        if (packet.overlay() || !skbprofitracker$isTrackedListener()) return;
        String message = packet.content().getString();
        SlayerDropPublisher.INSTANCE.onServerChat(++skbprofitracker$systemChatSequence, message);
        PurseWatcher.INSTANCE.onServerChat(message);
        RiftBossPublisher.INSTANCE.onServerChat(message);
    }

    // At RETURN the packet handler has already moved execution to the client thread.
    @Inject(method = "handleContainerSetSlot", at = @At("RETURN"))
    private void skbprofitracker$onContainerSlot(ClientboundContainerSetSlotPacket packet, CallbackInfo ci) {
        if (!InventoryItemPickupPublisher.INSTANCE.hasPendingConsumableUses() || !skbprofitracker$isTrackedListener()) return;
        InventoryItemPickupPublisher.INSTANCE.onPlayerMenuSlot(packet.getContainerId(), packet.getSlot(), packet.getItem());
    }

    @Inject(method = "handleSetPlayerInventory", at = @At("RETURN"))
    private void skbprofitracker$onInventorySlot(ClientboundSetPlayerInventoryPacket packet, CallbackInfo ci) {
        if (!InventoryItemPickupPublisher.INSTANCE.hasPendingConsumableUses() || !skbprofitracker$isTrackedListener()) return;
        InventoryItemPickupPublisher.INSTANCE.onPlayerInventorySlot(packet.slot(), packet.contents());
    }

    @Inject(method = "handleContainerContent", at = @At("RETURN"))
    private void skbprofitracker$onContainerContent(ClientboundContainerSetContentPacket packet, CallbackInfo ci) {
        if (!InventoryItemPickupPublisher.INSTANCE.hasPendingConsumableUses() || !skbprofitracker$isTrackedListener()) return;
        InventoryItemPickupPublisher.INSTANCE.onPlayerMenuContents(packet.containerId(), packet.items());
    }

    @Unique
    private boolean skbprofitracker$isTrackedListener() {
        return TrackingEnvironment.INSTANCE.acceptsPacket((ClientPacketListener) (Object) this);
    }
}
