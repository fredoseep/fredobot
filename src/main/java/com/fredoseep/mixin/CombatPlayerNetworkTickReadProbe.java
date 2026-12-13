package com.fredoseep.mixin;

import com.fredoseep.combat.sandbox.CombatObservedMobCapture;
import com.fredoseep.combat.sandbox.CombatLiveWalkTelemetry;
import net.minecraft.server.network.ServerPlayNetworkHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Read-only outer scope; the nested native playerTick must not be replayed twice. */
@Mixin(ServerPlayNetworkHandler.class)
public abstract class CombatPlayerNetworkTickReadProbe {
    @Inject(method="tick()V",at=@At("HEAD"))
    private void fredobot$beforeNetworkTick(CallbackInfo info){if(CombatObservedMobCapture.observing())CombatObservedMobCapture.beforePlayer(((ServerPlayNetworkHandler)(Object)this).player,"NETWORK_TICK");}
    @Inject(method="tick()V",at=@At("RETURN"))
    private void fredobot$afterNetworkTick(CallbackInfo info){
        var player=((ServerPlayNetworkHandler)(Object)this).player;
        if(CombatObservedMobCapture.observing())CombatObservedMobCapture.afterPlayer(player,"NETWORK_TICK");
        CombatLiveWalkTelemetry.observe(player);
    }
}
