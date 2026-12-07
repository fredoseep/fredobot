package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Set;
import java.util.ArrayList;
import java.util.UUID;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.entity.projectile.ProjectileEntity;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.Box;

/** Finite read-only tick projection, not every field of the mob/world. */
public final class CombatObservedMobState {
    private CombatObservedMobState(){}
    private static boolean scalar(Field f){return !Modifier.isFinal(f.getModifiers()) && !f.getName().equals("entityId") && (f.getDeclaringClass()==Entity.class || f.getDeclaringClass()==LivingEntity.class || f.getDeclaringClass()==MobEntity.class) && (f.getType().isPrimitive() || f.getType().isEnum());}
    public static Map<String,Object> capture(MobEntity mob){Map<String,Object> fields=new TreeMap<>();for(var e:fieldMap(mob).entrySet())if(scalar(e.getValue()))fields.put(e.getKey(),encode(read(e.getValue(),mob)));return Map.of("projection",CombatNativeTickTrial.projection((ServerWorld)mob.world,List.of(mob)),"scalars",fields,"rng",CombatRandomState.capture(mob.getRandom()).projection());}
    static void restoreInitialScalars(MobEntity mob,Map<String,Object> snapshot)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw new IllegalStateException("OBSERVED_MOB_WORKER_REQUIRED");CombatRuntimeGraph graph=new CombatRuntimeGraph((ServerWorld)mob.world,snapshot);Map<String,Object> source=graph.entries(graph.roots.get(mob.getUuid().toString()));for(var e:fieldMap(mob).entrySet())if(scalar(e.getValue())){Field f=e.getValue();if(!source.containsKey(e.getKey()))throw new IllegalStateException("OBSERVED_MOB_INITIAL_FIELD "+e.getKey());f.setAccessible(true);f.set(mob,CombatArrowStepState.scalar(source.get(e.getKey()),f.getType()));}
    }
    public static Map<String,Object> player(ServerPlayerEntity player){return Map.of("base",CombatActorBase.capture(player),"action",CombatActionState.capture(player),"abilities",CombatImpactActorState.primitiveObject(player.abilities),"absorption",player.getAbsorptionAmount());}
    static void restorePlayer(ServerWorld world,ServerPlayerEntity player,Map<String,Object> input)throws Exception{
        Map<String,Object> b=map(input.get("base"));if(!player.getUuid().toString().equals(b.get("uuid")))throw new IllegalStateException("OBSERVED_PLAYER_IDENTITY");CombatActorLoadout.restore(player,map(b.get("loadout")));CombatImpactActorState.restorePrimitiveObject(player.abilities,map(input.get("abilities")));CombatActionState.restore(world,Map.of("actors",List.of(Map.of("uuid",player.getUuid().toString(),"action",input.get("action")))));
        List<?> p=(List<?>)b.get("position"),v=(List<?>)b.get("velocity"),r=(List<?>)b.get("rotation"),box=(List<?>)b.get("box");player.refreshPositionAndAngles(n(p,0),n(p,1),n(p,2),(float)n(r,0),(float)n(r,1));player.setPose(EntityPose.valueOf((String)b.get("pose")));player.headYaw=((Number)b.get("headYaw")).floatValue();player.bodyYaw=((Number)b.get("bodyYaw")).floatValue();player.fallDistance=((Number)b.get("fallDistance")).floatValue();player.setVelocity(n(v,0),n(v,1),n(v,2));player.setBoundingBox(new Box(n(box,0),n(box,1),n(box,2),n(box,3),n(box,4),n(box,5)));player.setOnGround((Boolean)b.get("onGround"));player.age=((Number)b.get("age")).intValue();player.setHealth(((Number)b.get("health")).floatValue());player.setAbsorptionAmount(((Number)input.get("absorption")).floatValue());
    }
    static Map<String,Object> emission(Entity entity,UUID mob){if(!(entity instanceof ArrowEntity))throw new IllegalStateException("OBSERVED_MOB_UNSUPPORTED_SPAWN "+entity.getType());UUID owner=(UUID)read(unique(ProjectileEntity.class,UUID.class),entity);if(!mob.equals(owner))throw new IllegalStateException("OBSERVED_MOB_EMISSION_OWNER");return Map.of("type","minecraft:arrow","owner",owner.toString());}
    static List<Object> emissions(ServerWorld world,Set<UUID> before,UUID mob){List<Object> result=new ArrayList<>();for(Entity e:world.iterateEntities())if(!before.contains(e.getUuid()))result.add(emission(e,mob));return List.copyOf(result);}
    static CombatRandomState.State rng(Map<String,Object> state){return new CombatRandomState.State(((Number)state.get("seed48")).longValue(),(Boolean)state.get("gaussianCached"),Long.parseUnsignedLong((String)state.get("gaussianBits"),16));}
    private static double n(List<?> a,int i){return ((Number)a.get(i)).doubleValue();}
}
