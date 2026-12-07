package com.fredoseep.mixin;
import com.fredoseep.combat.sandbox.CombatMovementCapture;
import com.fredoseep.combat.sandbox.CombatObservedMobCapture;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.server.network.ServerPlayNetworkHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
/** The observer filters out the initial Netty-thread invocation. No packet is changed. */
@Mixin(ServerPlayNetworkHandler.class)
public abstract class CombatMovementPacketReadProbe {
    @Inject(method="onPlayerMove(Lnet/minecraft/network/packet/c2s/play/PlayerMoveC2SPacket;)V",at=@At("HEAD"))
    private void fredobot$packetBefore(PlayerMoveC2SPacket packet,CallbackInfo info){if(CombatMovementCapture.observing())CombatMovementCapture.beforePacket(((ServerPlayNetworkHandler)(Object)this).player,packet);if(CombatObservedMobCapture.observing())CombatObservedMobCapture.beforePacket(((ServerPlayNetworkHandler)(Object)this).player,packet);}
    @Inject(method="onPlayerMove(Lnet/minecraft/network/packet/c2s/play/PlayerMoveC2SPacket;)V",at=@At("RETURN"))
    private void fredobot$packetAfter(PlayerMoveC2SPacket packet,CallbackInfo info){if(CombatMovementCapture.observing())CombatMovementCapture.afterPacket(((ServerPlayNetworkHandler)(Object)this).player);if(CombatObservedMobCapture.observing())CombatObservedMobCapture.afterPlayer(((ServerPlayNetworkHandler)(Object)this).player,"MOVE_PACKET");}
}
