package com.fredoseep.mixin;

import com.fredoseep.testing.combat.LiveDodgeScenario;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.entity.EntityType;
import net.minecraft.network.packet.s2c.play.EntitySpawnS2CPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPlayNetworkHandler.class)
public abstract class LiveDodgeClientSpawnMixin {
    @Inject(method="onEntitySpawn(Lnet/minecraft/network/packet/s2c/play/EntitySpawnS2CPacket;)V",at=@At("RETURN"))
    private void fredobot$seeArrow(EntitySpawnS2CPacket packet,CallbackInfo ci){
        if(packet.getEntityTypeId()==EntityType.ARROW)LiveDodgeScenario.clientSpawn(MinecraftClient.getInstance(),packet.getUuid());
    }
}
