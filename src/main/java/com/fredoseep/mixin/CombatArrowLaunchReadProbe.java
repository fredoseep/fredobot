package com.fredoseep.mixin;

import com.fredoseep.combat.sandbox.CombatArrowLaunchCapture;
import net.minecraft.entity.projectile.ProjectileEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Observer only: no field writes, cancellation, argument changes or return replacement. */
@Mixin(ProjectileEntity.class)
public abstract class CombatArrowLaunchReadProbe {
    @Inject(method="setVelocity(DDDFF)V",at=@At("HEAD"))
    private void fredobot$observeLaunchBefore(double x,double y,double z,float speed,float divergence,CallbackInfo info){CombatArrowLaunchCapture.before((ProjectileEntity)(Object)this,x,y,z,speed,divergence);}
    @Inject(method="setVelocity(DDDFF)V",at=@At("RETURN"))
    private void fredobot$observeLaunchAfter(double x,double y,double z,float speed,float divergence,CallbackInfo info){CombatArrowLaunchCapture.after((ProjectileEntity)(Object)this);}
}
