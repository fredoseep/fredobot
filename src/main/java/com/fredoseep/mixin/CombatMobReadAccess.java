package com.fredoseep.mixin;

import net.minecraft.entity.ai.goal.GoalSelector;
import net.minecraft.entity.mob.MobEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Common-side getters only. Never replaces AI, consumes RNG, or writes a server field. */
@Mixin(MobEntity.class)
public interface CombatMobReadAccess {
    @Accessor("goalSelector") GoalSelector fredobot$readGoals();
    @Accessor("targetSelector") GoalSelector fredobot$readTargetGoals();
}
