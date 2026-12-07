package com.fredoseep.mixin;
import com.fredoseep.combat.sandbox.CombatObservedMobCapture;
import net.minecraft.util.Util;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
@Mixin(Util.class)
public abstract class CombatObservedTimeReadProbe {
    @Inject(method="getMeasuringTimeNano()J",at=@At("RETURN"))
    private static void fredobot$observeMobClock(CallbackInfoReturnable<Long> info){if(CombatObservedMobCapture.observing())CombatObservedMobCapture.time(info.getReturnValue());}
}
