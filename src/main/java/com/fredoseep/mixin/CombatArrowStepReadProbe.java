package com.fredoseep.mixin;

import com.fredoseep.combat.sandbox.CombatArrowStepCapture;
import net.minecraft.entity.projectile.ArrowEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Source observation only. Never cancels, redirects, writes entity fields, or changes args. */
@Mixin(ArrowEntity.class)
public abstract class CombatArrowStepReadProbe {
    @Inject(method="tick()V",at=@At("HEAD"))
    private void fredobot$observeStepBefore(CallbackInfo info){CombatArrowStepCapture.before((ArrowEntity)(Object)this);}
    @Inject(method="tick()V",at=@At("RETURN"))
    private void fredobot$observeStepAfter(CallbackInfo info){CombatArrowStepCapture.after((ArrowEntity)(Object)this);}
}
