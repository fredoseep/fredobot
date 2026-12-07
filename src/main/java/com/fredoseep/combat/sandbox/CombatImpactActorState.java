package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.data.TrackedData;
import net.minecraft.entity.mob.SkeletonEntity;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

/** Finite, nonlethal plain-skeleton/survival-player impact contract. Capture never calls damage,
 * attribute evaluators or entity NBT. Constructor-owned goals/Brain are not replayed. */
public final class CombatImpactActorState {
    private CombatImpactActorState(){}
    private static Map<String,Field> scalars(LivingEntity entity){
        Map<String,Field> result=new TreeMap<>();
        for(Class<?> type=entity.getClass();type!=Object.class;type=type.getSuperclass())
            for(Field field:type.getDeclaredFields())if(!Modifier.isStatic(field.getModifiers()) && !Modifier.isFinal(field.getModifiers()) && !field.getName().equals("entityId") && (field.getType().isPrimitive() || field.getType().isEnum() || Entity.class.isAssignableFrom(field.getType())))result.put(key(field),field);
        return result;
    }
    private static Map<String,TrackedData<?>> tracked(LivingEntity entity){
        Map<String,TrackedData<?>> result=new TreeMap<>();
        for(Class<?> type=entity.getClass();type!=Object.class;type=type.getSuperclass())
            for(Field field:type.getDeclaredFields())if(Modifier.isStatic(field.getModifiers()) && field.getType()==TrackedData.class){
                TrackedData<?> data=(TrackedData<?>)read(field,null);Object value=entity.getDataTracker().get(data);
                if(value instanceof Number || value instanceof Boolean || value instanceof String || value instanceof Enum<?>)result.put(key(field),data);
            }
        return result;
    }
    public static Map<String,Object> capture(LivingEntity entity){
        Map<String,Object> values=new TreeMap<>(),data=new TreeMap<>();
        for(var entry:scalars(entity).entrySet())values.put(entry.getKey(),encode(read(entry.getValue(),entity)));
        for(var entry:tracked(entity).entrySet())data.put(entry.getKey(),encode(entity.getDataTracker().get(entry.getValue())));
        return Map.ofEntries(Map.entry("schema","fredobot-impact-actor/2"),Map.entry("kind",entity instanceof ServerPlayerEntity?"PLAYER":"SKELETON"),Map.entry("health",encode(entity.getHealth())),Map.entry("absorption",encode(entity.getAbsorptionAmount())),Map.entry("action",CombatActionState.capture(entity)),Map.entry("playerExtras",entity instanceof PlayerEntity player?Map.of("abilities",primitiveObject(player.abilities),"hunger",primitiveObject(player.getHungerManager())):Map.of()),Map.entry("uuid",entity.getUuid().toString()),Map.entry("scalars",values),Map.entry("tracked",data),Map.entry("position",List.of(encode(entity.getX()),encode(entity.getY()),encode(entity.getZ()))),Map.entry("box",encode(entity.getBoundingBox())),Map.entry("velocity",encode(entity.getVelocity())),Map.entry("pose",entity.getPose().name()),Map.entry("rng",CombatRandomState.capture(entity.getRandom()).projection()),Map.entry("loadout",CombatActorLoadout.capture(entity)),Map.entry("damage",CombatDamageState.projection(CombatDamageState.capture(entity))));
    }
    static void requireProfile(LivingEntity entity){
        if((entity.getClass()!=SkeletonEntity.class && entity.getClass()!=ServerPlayerEntity.class) || !entity.isAlive() || entity instanceof SkeletonEntity skeleton && !skeleton.isAiDisabled() || entity.getStatusEffects().stream().anyMatch(effect->!(entity instanceof ServerPlayerEntity) || effect.getEffectType()!=StatusEffects.ABSORPTION) || entity.isUsingItem() || entity.isSleeping() || entity.hasVehicle() || !entity.getPassengerList().isEmpty())throw new UnsupportedOperationException("IMPACT_ACTOR_PROFILE");
        if(entity instanceof PlayerEntity player && (player.isCreative() || player.isSpectator() || player.currentScreenHandler!=player.playerScreenHandler || player.fishHook!=null || !player.getShoulderEntityLeft().isEmpty() || !player.getShoulderEntityRight().isEmpty()))throw new UnsupportedOperationException("IMPACT_PLAYER_PROFILE");
        if(!((List<?>)CombatDamageState.capture(entity).get("sources")).isEmpty())throw new UnsupportedOperationException("IMPACT_PRIOR_DAMAGE_HISTORY");
        for(var stack:entity.getItemsEquipped())if(stack.hasEnchantments())throw new UnsupportedOperationException("IMPACT_ENCHANTED_EQUIPMENT");
    }
    static void restore(LivingEntity entity,Map<String,Object> state,Map<UUID,Entity> bindings)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw new IllegalStateException("IMPACT_RESTORE_WORKER_REQUIRED");
        if(!"fredobot-impact-actor/2".equals(state.get("schema")) || !entity.getUuid().toString().equals(state.get("uuid")))throw new IllegalStateException("IMPACT_ACTOR_IDENTITY");
        CombatActorLoadout.restore(entity,map(state.get("loadout")));
        List<?> position=(List<?>)state.get("position"),box=(List<?>)map(state.get("box")).get("box"),velocity=(List<?>)map(state.get("velocity")).get("vec3");
        entity.refreshPositionAndAngles(CombatArrowStepState.f64(position.get(0)),CombatArrowStepState.f64(position.get(1)),CombatArrowStepState.f64(position.get(2)),0,0);entity.setPose(EntityPose.valueOf((String)state.get("pose")));entity.setBoundingBox(new Box(n(box,0),n(box,1),n(box,2),n(box,3),n(box,4),n(box,5)));entity.setVelocity(new Vec3d(n(velocity,0),n(velocity,1),n(velocity,2)));
        Map<String,Object> values=map(state.get("scalars"));if(!values.keySet().equals(scalars(entity).keySet()))throw new IllegalStateException("IMPACT_SCALAR_LAYOUT");
        for(var entry:scalars(entity).entrySet()){Field field=entry.getValue();Object encoded=values.get(entry.getKey()),value;
            if(Entity.class.isAssignableFrom(field.getType())){value=Boolean.TRUE.equals(map(encoded).get("null"))?null:bindings.get(UUID.fromString((String)map(encoded).get("entityRef")));if(value==null && !Boolean.TRUE.equals(map(encoded).get("null")))throw new IllegalStateException("IMPACT_ENTITY_BINDING");}
            else value=CombatArrowStepState.scalar(encoded,field.getType());
            if(!field.trySetAccessible())throw new IllegalStateException("IMPACT_FIELD_ACCESS");field.set(entity,value);
        }
        Map<String,Object> saved=map(state.get("tracked"));Map<String,TrackedData<?>> keys=tracked(entity);if(!saved.keySet().equals(keys.keySet()))throw new IllegalStateException("IMPACT_TRACKED_LAYOUT");
        for(var entry:keys.entrySet())setTracked(entity,entry.getValue(),saved.get(entry.getKey()));
        Map<String,Object> rng=map(state.get("rng"));CombatRandomState.restore(entity.getRandom(),new CombatRandomState.State(((Number)rng.get("seed48")).longValue(),(Boolean)rng.get("gaussianCached"),Long.parseUnsignedLong((String)rng.get("gaussianBits"),16)));
        if(entity instanceof PlayerEntity player){Map<String,Object> extras=map(state.get("playerExtras"));restorePrimitiveObject(player.abilities,map(extras.get("abilities")));restorePrimitiveObject(player.getHungerManager(),map(extras.get("hunger")));}
    }
    static void verify(LivingEntity entity,Map<String,Object> state){
        if(!CombatSnapshotIO.hash(state).equals(CombatSnapshotIO.hash(capture(entity))))throw new IllegalStateException("IMPACT_ACTOR_RESTORE_MISMATCH "+entity.getUuid()+" diff="+CombatArrowStepReplay.differences(state,capture(entity)));
    }
    static Map<String,Object> primitiveObject(Object object){Map<String,Object> fields=new TreeMap<>();for(Field field:fieldMap(object).values())if(field.getType().isPrimitive() && !Modifier.isFinal(field.getModifiers()))fields.put(key(field),encode(read(field,object)));return fields;}
    static void restorePrimitiveObject(Object target,Map<String,Object> values)throws Exception{if(!primitiveObject(target).keySet().equals(values.keySet()))throw new IllegalStateException("IMPACT_PLAYER_EXTRA_LAYOUT");for(Field field:fieldMap(target).values())if(values.containsKey(key(field))){if(!field.trySetAccessible())throw new IllegalStateException("IMPACT_PLAYER_EXTRA_ACCESS");field.set(target,CombatArrowStepState.scalar(values.get(key(field)),field.getType()));}}
    @SuppressWarnings({"unchecked","rawtypes"})private static void setTracked(LivingEntity entity,TrackedData<?> data,Object value){Object current=entity.getDataTracker().get(data);Class<?> type=current instanceof Enum<?> e?e.getDeclaringClass():current.getClass();Object decoded;if(type==Float.class)decoded=CombatArrowStepState.scalar(value,float.class);else if(type==Double.class)decoded=CombatArrowStepState.scalar(value,double.class);else if(type==Byte.class)decoded=((Number)value).byteValue();else if(type==Integer.class)decoded=((Number)value).intValue();else if(type.isEnum())decoded=CombatArrowStepState.scalar(value,type);else decoded=value;entity.getDataTracker().set((TrackedData)data,decoded);}
    private static double n(List<?> values,int i){return ((Number)values.get(i)).doubleValue();}
}
