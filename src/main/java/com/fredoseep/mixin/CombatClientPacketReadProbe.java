package com.fredoseep.mixin;
import com.fredoseep.combat.sandbox.CombatMovementCapture;
import com.fredoseep.combat.sandbox.CombatObservedMobCapture;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.network.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
/** Completed enqueue observation, not proof of server acceptance. */
@Mixin(ClientPlayNetworkHandler.class)
public abstract class CombatClientPacketReadProbe {
    @Inject(method="sendPacket(Lnet/minecraft/network/Packet;)V",at=@At("HEAD"))
    private void fredobot$observeIntent(Packet<?> packet,CallbackInfo info){if(!CombatObservedMobCapture.observing())return;MinecraftClient c=MinecraftClient.getInstance();if(c!=null && c.isOnThread() && c.player!=null)CombatObservedMobCapture.clientOutgoing(c.player,packet);}
    @Inject(method="sendPacket(Lnet/minecraft/network/Packet;)V",at=@At("RETURN"))
    private void fredobot$observePacket(Packet<?> packet,CallbackInfo info){if(!CombatMovementCapture.observing() && !CombatObservedMobCapture.observing())return;MinecraftClient c=MinecraftClient.getInstance();if(c!=null && c.isOnThread() && c.player!=null)CombatMovementCapture.outgoing(c.player,packet);}
}
