package com.fredoseep.mixin;

import com.fredoseep.combat.ProjectileFusion;
import net.minecraft.entity.projectile.TridentEntity;
import net.minecraft.util.hit.EntityHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Trident overrides the arrow entity-hit implementation without invoking it. */
@Mixin(TridentEntity.class)
public abstract class MixinTridentContact {
    @Inject(method="onEntityHit",at=@At("HEAD"))
    private void fredobot$contact(EntityHitResult hit,CallbackInfo ci){ProjectileFusion.contact((TridentEntity)(Object)this);}
}
