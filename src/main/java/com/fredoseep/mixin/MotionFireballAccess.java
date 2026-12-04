package com.fredoseep.mixin;

import net.minecraft.entity.projectile.ExplosiveProjectileEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Yarn 1.16.1 calls the acceleration fields posX/Y/Z (not the modern powerX/Y/Z). */
@Mixin(ExplosiveProjectileEntity.class)
public interface MotionFireballAccess {
    @Accessor("posX") double fredobot$accelerationX();
    @Accessor("posY") double fredobot$accelerationY();
    @Accessor("posZ") double fredobot$accelerationZ();
    @Invoker("getDrag") float fredobot$drag();
}
