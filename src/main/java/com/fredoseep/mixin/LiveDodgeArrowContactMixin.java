package com.fredoseep.mixin;

import com.fredoseep.testing.combat.LiveDodgeScenario;
import com.fredoseep.testing.FusionArrowTimingProbe;
import net.minecraft.entity.projectile.PersistentProjectileEntity;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.hit.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PersistentProjectileEntity.class)
public abstract class LiveDodgeArrowContactMixin {
    @Inject(method="onEntityHit(Lnet/minecraft/util/hit/EntityHitResult;)V",at=@At("HEAD"))
    private void fredobot$observeFirstArrowContact(EntityHitResult hit,CallbackInfo ci){
        var arrow=(PersistentProjectileEntity)(Object)this;
        FusionArrowTimingProbe.contact(arrow,hit.getEntity());
        LiveDodgeScenario.observedContact(arrow,hit.getEntity());
    }

    @Inject(method="onBlockHit(Lnet/minecraft/util/hit/BlockHitResult;)V",at=@At("HEAD"))
    private void fredobot$observeFirstArrowBlockContact(BlockHitResult hit,CallbackInfo ci){
        LiveDodgeScenario.observedBlockContact((PersistentProjectileEntity)(Object)this,hit.getBlockPos());
    }
}
