package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.data.TrackedData;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

/** Common physical fields, deliberately excluding client/server bookkeeping, health,
 * animation, network policy and RNG. Only the dry standing, non-sneaking kernel is supported. */
public final class CombatPlayerMotionState {
    private CombatPlayerMotionState(){}
    private static final Set<String> ENTITY=Set.of("yaw","pitch","prevYaw","prevPitch","onGround","horizontalCollision","verticalCollision","velocityDirty","velocityModified","noClip","stepHeight","fallDistance");
    private static final Set<String> LIVING=Set.of("flyingSpeed","movementSpeed","jumping","sidewaysSpeed","upwardSpeed","forwardSpeed","leaningPitch","lastLeaningPitch");
    private static Map<String,Field> fields(PlayerEntity player){Map<String,Field> result=new TreeMap<>();for(Field f:fieldMap(player).values())if(f.getDeclaringClass()==Entity.class && ENTITY.contains(f.getName()) || f.getDeclaringClass()==LivingEntity.class && LIVING.contains(f.getName()))result.put(key(f),f);if(result.size()!=ENTITY.size()+LIVING.size())throw new IllegalStateException("MOVEMENT_FIELD_LAYOUT "+result.keySet());return result;}
    public static Map<String,Object> motion(PlayerEntity player){Map<String,Object> scalars=new TreeMap<>();for(var entry:fields(player).entrySet())scalars.put(entry.getKey(),encode(read(entry.getValue(),player)));return Map.of("schema","fredobot-player-motion/1","position",List.of(encode(player.getX()),encode(player.getY()),encode(player.getZ())),"box",encode(player.getBoundingBox()),"velocity",encode(player.getVelocity()),"pose",player.getPose().name(),"flags",Byte.toUnsignedInt(player.getDataTracker().get(flags())),"noGravity",player.hasNoGravity(),"scalars",scalars);}
    public static Map<String,Object> capture(PlayerEntity player){
        if(player.hasVehicle() || !player.getPassengerList().isEmpty() || player.isFallFlying() || player.abilities.flying || player.isSwimming() || player.isTouchingWater() || player.isUsingItem() || (player.getPose()!=EntityPose.STANDING || player.isSneaking()) || player.getStatusEffects().stream().anyMatch(e->e.getEffectType()!=StatusEffects.ABSORPTION && e.getEffectType()!=StatusEffects.RESISTANCE))throw new UnsupportedOperationException("MOVEMENT_DRY_PLAYER_PROFILE");
        return Map.of("motion",motion(player),"loadout",CombatActorLoadout.capture(player),"action",CombatActionState.capture(player),"abilities",CombatImpactActorState.primitiveObject(player.abilities));
    }
    static void restore(ServerWorld world,ServerPlayerEntity player,Map<String,Object> context)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native") || world.getEntity(player.getUuid())!=player)throw new IllegalStateException("MOVEMENT_OWNED_PLAYER_REQUIRED");
        CombatActorLoadout.restore(player,map(context.get("loadout")));CombatImpactActorState.restorePrimitiveObject(player.abilities,map(context.get("abilities")));CombatActionState.restore(world,Map.of("actors",List.of(Map.of("uuid",player.getUuid().toString(),"action",context.get("action")))));
        Map<String,Object> state=map(context.get("motion"));if(!"fredobot-player-motion/1".equals(state.get("schema")))throw new IllegalStateException("MOVEMENT_SCHEMA");List<?> pos=(List<?>)state.get("position"),box=(List<?>)map(state.get("box")).get("box");player.refreshPositionAndAngles(CombatArrowStepState.f64(pos.get(0)),CombatArrowStepState.f64(pos.get(1)),CombatArrowStepState.f64(pos.get(2)),0,0);player.setPose(EntityPose.valueOf((String)state.get("pose")));player.getDataTracker().set(flags(),((Number)state.get("flags")).byteValue());player.setNoGravity((Boolean)state.get("noGravity"));player.setBoundingBox(new Box(n(box,0),n(box,1),n(box,2),n(box,3),n(box,4),n(box,5)));player.setVelocity(vector(state.get("velocity")));
        Map<String,Object> saved=map(state.get("scalars"));if(!saved.keySet().equals(fields(player).keySet()))throw new IllegalStateException("MOVEMENT_SCALAR_LAYOUT");for(var entry:fields(player).entrySet()){Field f=entry.getValue();if(!f.trySetAccessible())throw new IllegalStateException("MOVEMENT_ACCESS");f.set(player,CombatArrowStepState.scalar(saved.get(entry.getKey()),f.getType()));}
        if(!CombatSnapshotIO.hash(state).equals(CombatSnapshotIO.hash(motion(player))))throw new IllegalStateException("MOVEMENT_RESTORE_MISMATCH");
    }
    @SuppressWarnings("unchecked")private static TrackedData<Byte> flags(){try{return (TrackedData<Byte>)read(Entity.class.getDeclaredField("FLAGS"),null);}catch(NoSuchFieldException e){throw new IllegalStateException("MOVEMENT_FLAGS",e);}}
    static Vec3d vector(Object value){List<?> v=(List<?>)map(value).get("vec3");return new Vec3d(n(v,0),n(v,1),n(v,2));}
    private static double n(List<?> v,int i){return ((Number)v.get(i)).doubleValue();}
}
