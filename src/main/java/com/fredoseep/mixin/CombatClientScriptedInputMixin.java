package com.fredoseep.mixin;

import com.fredoseep.combat.sandbox.CombatObservedMobCapture;
import com.fredoseep.testing.combat.LiveDodgeScenario;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Vec3d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Controls only the local player while the explicit sandbox script is armed. */
@Mixin(LivingEntity.class)
public abstract class CombatClientScriptedInputMixin {
    @ModifyArg(method="tickMovement()V",at=@At(value="INVOKE",target="Lnet/minecraft/entity/LivingEntity;travel(Lnet/minecraft/util/math/Vec3d;)V"),index=0)
    private Vec3d fredobot$scriptedTravel(Vec3d input){
        if(!((Object)this instanceof PlayerEntity player) || !player.world.isClient)return input;
        MinecraftClient client=MinecraftClient.getInstance();
        if(client==null || !client.isOnThread() || client.player!=player)return input;
        return CombatObservedMobCapture.observing()?CombatObservedMobCapture.scriptedTravel(player,input):
                LiveDodgeScenario.scriptedTravel(player,input);
    }
}
