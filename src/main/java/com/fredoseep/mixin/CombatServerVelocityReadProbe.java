package com.fredoseep.mixin;
import com.fredoseep.combat.sandbox.CombatObservedMobCapture;
import net.minecraft.network.Packet;
import net.minecraft.network.packet.s2c.play.EntityVelocityUpdateS2CPacket;
import net.minecraft.server.network.ServerPlayNetworkHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(ServerPlayNetworkHandler.class)
public abstract class CombatServerVelocityReadProbe {
    @Inject(method="sendPacket(Lnet/minecraft/network/Packet;)V",at=@At("HEAD"))
    private void fredobot$serverVelocity(Packet<?> packet,CallbackInfo info){if(CombatObservedMobCapture.observing() && packet instanceof EntityVelocityUpdateS2CPacket velocity)CombatObservedMobCapture.serverVelocity(((ServerPlayNetworkHandler)(Object)this).player,velocity);}
}
