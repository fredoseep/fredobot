package com.fredoseep.mixin;

import com.fredoseep.combat.ProjectileFusion;
import net.minecraft.entity.Entity;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.util.hit.HitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Clear at the native collision, rather than waiting for a server removal packet. */
@Mixin(ProjectileEntity.class)
public abstract class MixinProjectileContact {
    @Inject(method="onCollision",at=@At("HEAD"))
    private void fredobot$contact(HitResult hit,CallbackInfo ci){
        if(hit.getType()!=HitResult.Type.MISS)ProjectileFusion.contact((Entity)(Object)this);
    }
}
