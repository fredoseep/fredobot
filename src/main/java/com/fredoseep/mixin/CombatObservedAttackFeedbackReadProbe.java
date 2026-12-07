package com.fredoseep.mixin;

import com.fredoseep.combat.sandbox.CombatObservedMobCapture;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Records a completed native notification without changing its arguments or result. */
@Mixin(LivingEntity.class)
public abstract class CombatObservedAttackFeedbackReadProbe {
    @Inject(method="onAttacking(Lnet/minecraft/entity/Entity;)V",at=@At("RETURN"))
    private void fredobot$observeOwnerFeedback(Entity target,CallbackInfo callback){
        if(CombatObservedMobCapture.observing())CombatObservedMobCapture.attackFeedback((LivingEntity)(Object)this,target);
    }
}
