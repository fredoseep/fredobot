package com.fredoseep.mixin;

import com.fredoseep.combat.sandbox.CombatObservedMobCapture;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Records completed native player logic calls without changing server behavior. */
@Mixin(ServerPlayerEntity.class)
public abstract class CombatPlayerLogicReadProbe {
    @Inject(method="playerTick()V",at=@At("HEAD"))
    private void fredobot$beforePlayerLogic(CallbackInfo info){if(CombatObservedMobCapture.observing())CombatObservedMobCapture.beforePlayer((ServerPlayerEntity)(Object)this,"LIVING_TICK");}
    @Inject(method="playerTick()V",at=@At("RETURN"))
    private void fredobot$afterPlayerLogic(CallbackInfo info){if(CombatObservedMobCapture.observing())CombatObservedMobCapture.afterPlayer((ServerPlayerEntity)(Object)this,"LIVING_TICK");}
}
