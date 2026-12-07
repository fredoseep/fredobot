package com.fredoseep.mixin;
import com.fredoseep.combat.sandbox.CombatMovementCapture;
import net.minecraft.entity.Entity;
import net.minecraft.entity.MovementType;
import net.minecraft.util.math.Vec3d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(Entity.class)
public abstract class CombatMovementCollisionReadProbe {
    @Inject(method="move(Lnet/minecraft/entity/MovementType;Lnet/minecraft/util/math/Vec3d;)V",at=@At("HEAD"))
    private void fredobot$moveBefore(MovementType type,Vec3d delta,CallbackInfo info){if(!CombatMovementCapture.observing())return;CombatMovementCapture.beforeMove((Entity)(Object)this,type,delta);}
    @Inject(method="move(Lnet/minecraft/entity/MovementType;Lnet/minecraft/util/math/Vec3d;)V",at=@At("RETURN"))
    private void fredobot$moveAfter(MovementType type,Vec3d delta,CallbackInfo info){if(!CombatMovementCapture.observing())return;CombatMovementCapture.afterMove((Entity)(Object)this);}
}
