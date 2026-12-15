package com.fredoseep.mixin;

import com.fredoseep.combat.sandbox.CombatArrowStepCapture;
import com.fredoseep.testing.FusionArrowTimingProbe;
import net.minecraft.entity.projectile.ArrowEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Source observation only. Never cancels, redirects, writes entity fields, or changes args. */
@Mixin(ArrowEntity.class)
public abstract class CombatArrowStepReadProbe {
    @Inject(method="tick()V",at=@At("HEAD"))
    private void fredobot$observeStepBefore(CallbackInfo info){
        var arrow=(ArrowEntity)(Object)this;
        FusionArrowTimingProbe.arrowTick(arrow,false);
        CombatArrowStepCapture.before(arrow);
    }
    @Inject(method="tick()V",at=@At("RETURN"))
    private void fredobot$observeStepAfter(CallbackInfo info){
        var arrow=(ArrowEntity)(Object)this;
        FusionArrowTimingProbe.arrowTick(arrow,true);
        CombatArrowStepCapture.after(arrow);
    }
}
