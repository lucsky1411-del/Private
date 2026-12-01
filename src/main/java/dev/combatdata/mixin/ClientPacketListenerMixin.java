package dev.combatdata.mixin;

import dev.combatdata.client.IncomingCapture;
import dev.combatdata.client.Safe;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundAnimatePacket;
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The server (ServerPlayer.crit) sends ClientboundAnimatePacket CRITICAL_HIT with the target id to everyone
 * tracking the attacker. TAIL because handleAnimate first runs on the network thread and returns early in
 * PacketUtils.ensureRunningOnSameThread; it only completes on the main thread.
 */
@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerMixin {
    @Inject(method = "handleAnimate", at = @At("TAIL"))
    private void combatdata$animate(ClientboundAnimatePacket packet, CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        if (packet.getAction() == ClientboundAnimatePacket.CRITICAL_HIT && mc.player != null && packet.getId() == mc.player.getId()) {
            Safe.run("крит по нам", IncomingCapture::onCritOnMe);
        }
    }

    /** Totem pops (35) and deaths (3) of players. TAIL for the same reason as handleAnimate. */
    @Inject(method = "handleEntityEvent", at = @At("TAIL"))
    private void combatdata$entityEvent(ClientboundEntityEventPacket packet, CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        byte id = packet.getEventId();
        if (id != 35 && id != 3) return;
        Entity e = packet.getEntity(mc.level);
        if (e != null) Safe.run("событие сущности", () -> dev.combatdata.client.ActionCapture.onEntityEvent(e, id));
    }
}
