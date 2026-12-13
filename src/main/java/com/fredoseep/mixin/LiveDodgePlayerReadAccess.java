package com.fredoseep.mixin;

import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Observe vanilla join protection without changing it. */
@Mixin(ServerPlayerEntity.class)
public interface LiveDodgePlayerReadAccess {
    @Accessor("joinInvulnerabilityTicks")
    int fredobot$getJoinInvulnerabilityTicks();
}
