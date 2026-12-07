package com.fredoseep.mixin;

import com.fredoseep.combat.sandbox.CombatObservedMobCapture;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Reads exhaustion call arguments/results. Never substitutes, cancels or invokes the source method. */
@Mixin(PlayerEntity.class)
public abstract class CombatPlayerExhaustionReadProbe {
    @Inject(method="addExhaustion(F)V",at=@At("HEAD"))
    private void fredobot$beforeExhaustion(float amount,CallbackInfo info){if(CombatObservedMobCapture.observing() && (Object)this instanceof ServerPlayerEntity player)CombatObservedMobCapture.beforeExhaustion(player,amount);}
    @Inject(method="addExhaustion(F)V",at=@At("RETURN"))
    private void fredobot$afterExhaustion(float amount,CallbackInfo info){if(CombatObservedMobCapture.observing() && (Object)this instanceof ServerPlayerEntity player)CombatObservedMobCapture.afterExhaustion(player);}
}
