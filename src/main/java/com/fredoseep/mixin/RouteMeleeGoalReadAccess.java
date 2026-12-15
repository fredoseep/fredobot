package com.fredoseep.mixin;

import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.ai.goal.MeleeAttackGoal;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Yarn 1.16.1: field_24667 is the attack timer, not navigation's updateCountdownTicks. */
@Mixin(MeleeAttackGoal.class)
public interface RouteMeleeGoalReadAccess {
    @Accessor("field_24667") int fredobot$attackCooldown();
    @Invoker("getSquaredMaxAttackDistance") double fredobot$attackReachSquared(LivingEntity target);
}
