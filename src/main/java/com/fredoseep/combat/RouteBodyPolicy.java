package com.fredoseep.combat;

import net.minecraft.entity.Entity;
import net.minecraft.entity.mob.AbstractSkeletonEntity;
import net.minecraft.entity.mob.PillagerEntity;
import net.minecraft.entity.mob.ZombieEntity;
import net.minecraft.entity.mob.DrownedEntity;
import net.minecraft.item.Items;

/** These armed mobs can displace a player, but body contact is not an attack. */
public final class RouteBodyPolicy {
    private RouteBodyPolicy() {}

    public static boolean measuredMelee(Entity entity) {
        return entity instanceof ZombieEntity zombie && !(zombie instanceof DrownedEntity) && !zombie.isAiDisabled();
    }

    public static boolean softContact(Entity entity) {
        return measuredMelee(entity) || (entity instanceof AbstractSkeletonEntity skeleton
                    && (skeleton.getMainHandStack().getItem() == Items.BOW
                        || skeleton.getOffHandStack().getItem() == Items.BOW))
                || (entity instanceof PillagerEntity pillager
                    && (pillager.getMainHandStack().getItem() == Items.CROSSBOW
                        || pillager.getOffHandStack().getItem() == Items.CROSSBOW));
    }
}
