package com.fredoseep.mixin;
import com.fredoseep.combat.sandbox.CombatMovementCapture;
import com.fredoseep.combat.sandbox.CombatObservedMobCapture;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.network.packet.s2c.play.EntityVelocityUpdateS2CPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(ClientPlayNetworkHandler.class)
public abstract class CombatClientVelocityReadProbe {
    @Inject(method="onVelocityUpdate(Lnet/minecraft/network/packet/s2c/play/EntityVelocityUpdateS2CPacket;)V",at=@At("RETURN"))
    private void fredobot$velocityAfter(EntityVelocityUpdateS2CPacket packet,CallbackInfo info){if(!CombatMovementCapture.observing() && !CombatObservedMobCapture.observing())return;MinecraftClient c=MinecraftClient.getInstance();if(c!=null && c.isOnThread() && c.player!=null){if(CombatMovementCapture.observing())CombatMovementCapture.velocity(c.player,packet.getId(),packet.getVelocityX(),packet.getVelocityY(),packet.getVelocityZ());CombatObservedMobCapture.clientVelocity(c.player,packet.getId(),packet.getVelocityX(),packet.getVelocityY(),packet.getVelocityZ());}}
}
