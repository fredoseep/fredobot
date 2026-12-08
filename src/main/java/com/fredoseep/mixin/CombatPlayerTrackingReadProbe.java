package com.fredoseep.mixin;
import com.fredoseep.combat.sandbox.CombatObservedMobCapture;
import net.minecraft.entity.Entity;
import net.minecraft.server.network.EntityTrackerEntry;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(EntityTrackerEntry.class)
public abstract class CombatPlayerTrackingReadProbe {
    @Shadow @Final private Entity entity;
    @Inject(method="tick()V",at=@At("HEAD"))
    private void fredobot$trackingBefore(CallbackInfo info){if(CombatObservedMobCapture.observing() && entity instanceof ServerPlayerEntity player)CombatObservedMobCapture.beforeTracking((EntityTrackerEntry)(Object)this,player);}
    @Inject(method="tick()V",at=@At("RETURN"))
    private void fredobot$trackingAfter(CallbackInfo info){if(CombatObservedMobCapture.observing() && entity instanceof ServerPlayerEntity player)CombatObservedMobCapture.afterTracking((EntityTrackerEntry)(Object)this,player);}
}
