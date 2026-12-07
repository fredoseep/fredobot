package com.fredoseep.mixin;

import com.fredoseep.combat.sandbox.CombatObservedMobCapture;
import net.minecraft.entity.Entity;
import net.minecraft.server.world.ServerWorld;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Reads only the native spawn acceptance result. Does not change registration timing. */
@Mixin(ServerWorld.class)
public abstract class CombatObservedSpawnReadProbe {
    @Inject(method="spawnEntity(Lnet/minecraft/entity/Entity;)Z",at=@At("RETURN"))
    private void fredobot$observeAcceptedSpawn(Entity entity,CallbackInfoReturnable<Boolean> result){
        if(CombatObservedMobCapture.observing())CombatObservedMobCapture.spawned((ServerWorld)(Object)this,entity,Boolean.TRUE.equals(result.getReturnValue()));
    }
}
