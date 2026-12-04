package com.fredoseep.mixin;

import com.fredoseep.testing.combat.ArrowBlockGuard;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.network.packet.s2c.play.BlockUpdateS2CPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Observe server packets after vanilla applies them. Never interprets local prediction as an ack. */
@Mixin(ClientPlayNetworkHandler.class)
public abstract class MixinBlockGuardAck {
    @Inject(method="onBlockUpdate",at=@At("TAIL"))
    private void fredobot$blockGuardAck(BlockUpdateS2CPacket packet,CallbackInfo ci){
        ArrowBlockGuard.blockUpdate(MinecraftClient.getInstance().world,packet.getPos(),packet.getState());
    }
}
