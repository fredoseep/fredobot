package com.fredoseep.mixin;
import com.fredoseep.combat.sandbox.CombatObservedMobCapture;
import net.minecraft.entity.Entity;
import net.minecraft.server.world.ServerWorld;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(ServerWorld.class)
public abstract class CombatObservedMobReadProbe {
    @Inject(method="tickEntity(Lnet/minecraft/entity/Entity;)V",at=@At("HEAD"))
    private void fredobot$observeMobBefore(Entity entity,CallbackInfo info){if(CombatObservedMobCapture.observing())CombatObservedMobCapture.before((ServerWorld)(Object)this,entity);}
    @Inject(method="tickEntity(Lnet/minecraft/entity/Entity;)V",at=@At("RETURN"))
    private void fredobot$observeMobAfter(Entity entity,CallbackInfo info){if(CombatObservedMobCapture.observing())CombatObservedMobCapture.after((ServerWorld)(Object)this,entity);}
}
