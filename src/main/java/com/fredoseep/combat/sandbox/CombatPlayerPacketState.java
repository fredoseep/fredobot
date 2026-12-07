package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;
import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.server.network.ServerPlayNetworkHandler;
import net.minecraft.server.network.ServerPlayerEntity;

/** Read-only source projections. Only the owned worker handler is restored, once. */
public final class CombatPlayerPacketState {
    private CombatPlayerPacketState(){}
    public static Map<String,Object> handler(ServerPlayerEntity player){
        if(player.hasVehicle() || player.isFallFlying() || player.isSleeping())throw new UnsupportedOperationException("PLAYER_PACKET_PROFILE");
        ServerPlayNetworkHandler handler=player.networkHandler;
        for(String name:List.of("requestedTeleportPos","topmostRiddenEntity"))try{Field f=ServerPlayNetworkHandler.class.getDeclaredField(name);if(read(f,handler)!=null)throw new UnsupportedOperationException("PLAYER_PACKET_PENDING_TELEPORT_OR_VEHICLE "+name);}catch(NoSuchFieldException e){throw new IllegalStateException("PLAYER_PACKET_LAYOUT",e);}
        return CombatImpactActorState.primitiveObject(handler);
    }
    public static Map<String,Object> capture(ServerPlayerEntity player){
        var v=player.getVelocity();var box=player.getBoundingBox();
        Map<String,Object> motion=new LinkedHashMap<>();motion.put("position",List.of(encode(player.getX()),encode(player.getY()),encode(player.getZ())));motion.put("velocity",encode(v));motion.put("box",encode(box));motion.put("pose",player.getPose().name());motion.put("yaw",encode(player.yaw));motion.put("pitch",encode(player.pitch));motion.put("headYaw",encode(player.headYaw));motion.put("bodyYaw",encode(player.bodyYaw));motion.put("fallDistance",encode(player.fallDistance));motion.put("onGround",player.isOnGround());
        return Map.of("motion",motion,"handler",handler(player));
    }
    /** Small diagnostic/legacy-position projection; no repeated inventory, effects or damage graph. */
    public static Map<String,Object> positionInput(ServerPlayerEntity player){
        var box=player.getBoundingBox();return Map.of("base",Map.of("uuid",player.getUuid().toString(),"position",List.of(player.getX(),player.getY(),player.getZ()),"rotation",List.of(player.yaw,player.pitch),"box",List.of(box.minX,box.minY,box.minZ,box.maxX,box.maxY,box.maxZ),"onGround",player.isOnGround(),"fallDistance",player.fallDistance,"headYaw",player.headYaw,"bodyYaw",player.bodyYaw));
    }
    static void initialize(ServerPlayerEntity player,Map<String,Object> state)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native") || !CombatShadowPlayer.channelAbsent(player))throw new IllegalStateException("PLAYER_PACKET_WORKER_REQUIRED");
        handler(player);CombatImpactActorState.restorePrimitiveObject(player.networkHandler,state);
        if(!CombatSnapshotIO.hash(state).equals(CombatSnapshotIO.hash(handler(player))))throw new IllegalStateException("PLAYER_PACKET_INITIAL_HANDLER");
    }
    public static Map<String,Object> command(ServerPlayerEntity player,PlayerMoveC2SPacket packet){
        boolean position=Double.isFinite(packet.getX(Double.NaN)),look=Float.isFinite(packet.getYaw(Float.NaN));
        double x=packet.getX(player.getX()),y=packet.getY(player.getY()),z=packet.getZ(player.getZ());float yaw=packet.getYaw(player.yaw),pitch=packet.getPitch(player.pitch);
        if(!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z) || !Float.isFinite(yaw) || !Float.isFinite(pitch))throw new UnsupportedOperationException("PLAYER_PACKET_NONFINITE");
        return Map.of("positionChanged",position,"lookChanged",look,"x",encode(x),"y",encode(y),"z",encode(z),"yaw",encode(yaw),"pitch",encode(pitch),"onGround",packet.isOnGround());
    }
    static PlayerMoveC2SPacket packet(Map<String,Object> input){
        boolean p=(Boolean)input.get("positionChanged"),l=(Boolean)input.get("lookChanged"),g=(Boolean)input.get("onGround");
        double x=CombatArrowStepState.f64(input.get("x")),y=CombatArrowStepState.f64(input.get("y")),z=CombatArrowStepState.f64(input.get("z"));float yaw=(Float)CombatArrowStepState.scalar(input.get("yaw"),float.class),pitch=(Float)CombatArrowStepState.scalar(input.get("pitch"),float.class);
        if(p && l)return new PlayerMoveC2SPacket.Both(x,y,z,yaw,pitch,g);if(p)return new PlayerMoveC2SPacket.PositionOnly(x,y,z,g);if(l)return new PlayerMoveC2SPacket.LookOnly(yaw,pitch,g);return new PlayerMoveC2SPacket(g);
    }
    static void compare(String boundary,Map<String,Object> expected,ServerPlayerEntity player){Map<String,Object> actual=capture(player);if(!CombatSnapshotIO.hash(expected).equals(CombatSnapshotIO.hash(actual)))throw new IllegalStateException("PLAYER_PACKET_STATE_MISMATCH boundary="+boundary+" tick="+player.world.getTime()+" diff="+CombatArrowStepReplay.differences(expected,actual));}
    static void compareHash(String boundary,String expected,ServerPlayerEntity player){Map<String,Object> actual=capture(player);if(!expected.equals(CombatSnapshotIO.hash(actual)))throw new IllegalStateException("PLAYER_PACKET_STATE_MISMATCH boundary="+boundary+" tick="+player.world.getTime()+" actual="+actual+" expectedHash="+expected);}
}
