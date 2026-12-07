package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.network.Packet;
import net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;

/** Source reads only. This helper never calls sendMovementPackets or changes its caches. */
public final class CombatClientSenderState {
    private CombatClientSenderState(){}
    public static Map<String,Object> capture(PlayerEntity player){if(!(player instanceof ClientPlayerEntity) || player.hasVehicle())throw new UnsupportedOperationException("CLIENT_SENDER_PROFILE");Map<String,Object> state=new LinkedHashMap<>();for(String name:List.of("lastX","lastBaseY","lastZ","lastYaw","lastPitch","lastOnGround","lastSprinting","lastIsHoldingSneakKey","ticksSinceLastPositionPacketSent"))try{state.put(name,encode(read(ClientPlayerEntity.class.getDeclaredField(name),player)));}catch(NoSuchFieldException e){throw new IllegalStateException("CLIENT_SENDER_LAYOUT",e);}return Map.copyOf(state);}
    public static Map<String,Object> input(PlayerEntity player){return CombatClientPacketPolicy.input(CombatPlayerMotionState.motion(player),player.isSprinting(),player.isSneaking());}
    public static Map<String,Object> packet(Packet<?> raw){
        if(raw instanceof ClientCommandC2SPacket command)return Map.of("kind","COMMAND","mode",command.getMode().name());
        if(!(raw instanceof PlayerMoveC2SPacket packet))throw new UnsupportedOperationException("CLIENT_SENDER_PACKET "+raw.getClass().getName());
        boolean position=Double.isFinite(packet.getX(Double.NaN)),look=Float.isFinite(packet.getYaw(Float.NaN));Map<String,Object> result=new LinkedHashMap<>();result.put("kind",position?(look?"BOTH":"POSITION"):(look?"LOOK":"GROUND"));result.put("onGround",packet.isOnGround());if(position)result.put("position",List.of(encode(packet.getX(0)),encode(packet.getY(0)),encode(packet.getZ(0))));if(look)result.put("rotation",List.of(encode(packet.getYaw(0)),encode(packet.getPitch(0))));return Map.copyOf(result);
    }
}
