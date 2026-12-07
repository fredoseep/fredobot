package com.fredoseep.mixin;
import com.fredoseep.combat.sandbox.CombatMovementCapture;
import com.fredoseep.combat.sandbox.CombatObservedMobCapture;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
/** Only observes the local camera sender; never invokes or changes the original method. */
@Mixin(ClientPlayerEntity.class)
public abstract class CombatClientSendReadProbe {
    @Inject(method="sendMovementPackets()V",at=@At("HEAD"))
    private void fredobot$beforeSend(CallbackInfo info){if(!CombatMovementCapture.observing() && !CombatObservedMobCapture.observing())return;MinecraftClient c=MinecraftClient.getInstance();ClientPlayerEntity p=(ClientPlayerEntity)(Object)this;if(c!=null && c.isOnThread() && c.player==p && c.getCameraEntity()==p){if(CombatMovementCapture.observing())CombatMovementCapture.beforeSend(p);CombatObservedMobCapture.clientBeforeSend(p);}}
    @Inject(method="sendMovementPackets()V",at=@At("RETURN"))
    private void fredobot$afterSend(CallbackInfo info){if(!CombatMovementCapture.observing() && !CombatObservedMobCapture.observing())return;MinecraftClient c=MinecraftClient.getInstance();ClientPlayerEntity p=(ClientPlayerEntity)(Object)this;if(c!=null && c.isOnThread() && c.player==p){if(CombatMovementCapture.observing())CombatMovementCapture.afterSend(p);CombatObservedMobCapture.clientAfterSend(p);}}
}
