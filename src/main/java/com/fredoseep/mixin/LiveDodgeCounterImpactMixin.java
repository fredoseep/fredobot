package com.fredoseep.mixin;

import com.fredoseep.testing.combat.LiveDodgeScenario;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Read only. Capture the native result before another entity tick changes the velocity. */
@Mixin(PlayerEntity.class)
public abstract class LiveDodgeCounterImpactMixin {
    @Inject(method="attack(Lnet/minecraft/entity/Entity;)V",at=@At("HEAD"))
    private void fredobot$beforeLiveCounter(Entity target,CallbackInfo ci){
        LiveDodgeScenario.observeCounter((PlayerEntity)(Object)this,target,false);
    }
    @Inject(method="attack(Lnet/minecraft/entity/Entity;)V",at=@At("RETURN"))
    private void fredobot$afterLiveCounter(Entity target,CallbackInfo ci){
        LiveDodgeScenario.observeCounter((PlayerEntity)(Object)this,target,true);
    }
}
