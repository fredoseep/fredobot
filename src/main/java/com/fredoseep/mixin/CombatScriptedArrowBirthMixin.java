package com.fredoseep.mixin;

import com.fredoseep.combat.sandbox.CombatScriptedArrowBirths;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The hook is inert outside a worker-owned prediction scope. */
@Mixin(ArrowEntity.class)
public abstract class CombatScriptedArrowBirthMixin {
    @Inject(method="<init>(Lnet/minecraft/world/World;Lnet/minecraft/entity/LivingEntity;)V",at=@At("RETURN"))
    private void fredobot$scriptedBirth(World world,LivingEntity shooter,CallbackInfo info){
        CombatScriptedArrowBirths.born((ArrowEntity)(Object)this,shooter);
    }
}
