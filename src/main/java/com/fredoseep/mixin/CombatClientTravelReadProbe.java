package com.fredoseep.mixin;
import com.fredoseep.combat.sandbox.CombatMovementCapture;
import com.fredoseep.combat.sandbox.CombatObservedMobCapture;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Vec3d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(PlayerEntity.class)
public abstract class CombatClientTravelReadProbe {
    @Inject(method="travel(Lnet/minecraft/util/math/Vec3d;)V",at=@At("HEAD"))
    private void fredobot$travelBefore(Vec3d input,CallbackInfo info){if(!CombatMovementCapture.observing() && !CombatObservedMobCapture.observing())return;PlayerEntity p=(PlayerEntity)(Object)this;if(p.world.isClient){MinecraftClient c=MinecraftClient.getInstance();if(c!=null && c.isOnThread() && c.player==p){if(CombatMovementCapture.observing())CombatMovementCapture.beforeClient(p,input);CombatObservedMobCapture.clientBeforeTravel(p,input);}}}
    @Inject(method="travel(Lnet/minecraft/util/math/Vec3d;)V",at=@At("RETURN"))
    private void fredobot$travelAfter(Vec3d input,CallbackInfo info){if(!CombatMovementCapture.observing() && !CombatObservedMobCapture.observing())return;PlayerEntity p=(PlayerEntity)(Object)this;if(p.world.isClient){MinecraftClient c=MinecraftClient.getInstance();if(c!=null && c.isOnThread() && c.player==p){if(CombatMovementCapture.observing())CombatMovementCapture.afterClient(p);CombatObservedMobCapture.clientAfterTravel(p);}}}
}
