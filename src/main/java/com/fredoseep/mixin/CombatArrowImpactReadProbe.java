package com.fredoseep.mixin;

import com.fredoseep.combat.sandbox.CombatArrowImpactCapture;
import net.minecraft.entity.projectile.PersistentProjectileEntity;
import net.minecraft.util.hit.EntityHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Read-only source boundary observer. Native worker owns all replay mutations. */
@Mixin(PersistentProjectileEntity.class)
public abstract class CombatArrowImpactReadProbe {
    @Inject(method="onEntityHit(Lnet/minecraft/util/hit/EntityHitResult;)V",at=@At("HEAD"))
    private void fredobot$observeImpactBefore(EntityHitResult hit,CallbackInfo info){CombatArrowImpactCapture.before((PersistentProjectileEntity)(Object)this,hit);}
    @Inject(method="onEntityHit(Lnet/minecraft/util/hit/EntityHitResult;)V",at=@At("RETURN"))
    private void fredobot$observeImpactAfter(EntityHitResult hit,CallbackInfo info){CombatArrowImpactCapture.after((PersistentProjectileEntity)(Object)this);}
}
