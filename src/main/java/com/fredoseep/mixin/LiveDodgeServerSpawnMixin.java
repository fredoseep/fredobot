package com.fredoseep.mixin;

import com.fredoseep.testing.combat.LiveDodgeScenario;
import net.minecraft.entity.Entity;
import net.minecraft.server.world.ServerWorld;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ServerWorld.class)
public abstract class LiveDodgeServerSpawnMixin {
    @Inject(method="spawnEntity(Lnet/minecraft/entity/Entity;)Z",at=@At("RETURN"))
    private void fredobot$stampArrowLaunch(Entity entity,CallbackInfoReturnable<Boolean> ci){
        if(Boolean.TRUE.equals(ci.getReturnValue()))LiveDodgeScenario.acceptedSpawn((ServerWorld)(Object)this,entity);
    }
}
