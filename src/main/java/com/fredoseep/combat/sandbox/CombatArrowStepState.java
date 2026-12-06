package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.block.BlockState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.data.TrackedData;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.entity.projectile.PersistentProjectileEntity;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.sound.SoundEvent;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.registry.Registry;

/** Explicit one-tick plain-arrow projection. Source reads only; restore is worker-only.
 * Runtime entity IDs are not replay state; the owner cache is normalized to a binding. */
public final class CombatArrowStepState {
    private CombatArrowStepState(){}
    static Map<String,Field> scalars(){Map<String,Field> fields=new TreeMap<>();for(Class<?> type:List.of(Entity.class,ProjectileEntity.class,PersistentProjectileEntity.class,ArrowEntity.class))for(Field field:type.getDeclaredFields())if(!Modifier.isStatic(field.getModifiers()) && !Modifier.isFinal(field.getModifiers()) && (field.getType().isPrimitive() || field.getType().isEnum()) && !field.getName().equals("entityId"))fields.put(key(field),field);return fields;}
    public static Map<String,Object> capture(ArrowEntity arrow){
        Map<String,Object> values=new TreeMap<>();for(var entry:scalars().entrySet()){Object value=read(entry.getValue(),arrow);if(entry.getValue().getName().equals("ownerEntityId") && ((Number)value).intValue()>=0)value="BOUND_OWNER";values.put(entry.getKey(),encode(value));}
        BlockState block=(BlockState)read(unique(PersistentProjectileEntity.class,BlockState.class),arrow);SoundEvent sound=(SoundEvent)read(unique(PersistentProjectileEntity.class,SoundEvent.class),arrow);
        return Map.ofEntries(Map.entry("schema","fredobot-arrow-step-state/1"),Map.entry("scalars",values),Map.entry("position",List.of(encode(arrow.getX()),encode(arrow.getY()),encode(arrow.getZ()))),Map.entry("box",encode(arrow.getBoundingBox())),Map.entry("motion",CombatArrowLaunchCapture.kinematics(arrow)),Map.entry("pose",arrow.getPose().name()),Map.entry("entityFlags",flags(arrow)),Map.entry("air",arrow.getAir()),Map.entry("noGravity",arrow.hasNoGravity()),Map.entry("critical",arrow.isCritical()),Map.entry("noClip",arrow.isNoClip()),Map.entry("pierce",arrow.getPierceLevel()),Map.entry("color",arrow.getColor()),Map.entry("inBlock",block==null?Map.of("null",true):CombatShadowTerrain.describe(block)),Map.entry("sound",Registry.SOUND_EVENT.getId(sound).toString()),Map.entry("rng",CombatArrowLaunchCapture.random(arrow).projection()));
    }
    public static void restore(ArrowEntity arrow,Entity owner,Map<String,Object> state)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");if(!"fredobot-arrow-step-state/1".equals(state.get("schema")))throw fail("SCHEMA");Map<String,Object> values=map(state.get("scalars"));if(!values.keySet().equals(scalars().keySet()))throw fail("SCALAR_LAYOUT");
        List<?> position=(List<?>)state.get("position");arrow.refreshPositionAndAngles(f64(position.get(0)),f64(position.get(1)),f64(position.get(2)),0,0);arrow.setOwner(owner);arrow.setPose(EntityPose.valueOf((String)state.get("pose")));List<?> box=(List<?>)map(state.get("box")).get("box");arrow.setBoundingBox(new Box(number(box,0),number(box,1),number(box,2),number(box,3),number(box,4),number(box,5)));
        for(var entry:scalars().entrySet()){Field field=entry.getValue();Object value=values.get(entry.getKey());if("BOUND_OWNER".equals(value) && field.getName().equals("ownerEntityId"))value=owner.getEntityId();else value=scalar(value,field.getType());write(field,arrow,value);}
        Map<String,Object> motion=map(state.get("motion"));List<?> velocity=(List<?>)motion.get("velocity");arrow.setVelocity(new Vec3d(f64(velocity.get(0)),f64(velocity.get(1)),f64(velocity.get(2))));arrow.getDataTracker().set(byteKey(),((Number)state.get("entityFlags")).byteValue());arrow.setAir(((Number)state.get("air")).intValue());arrow.setNoGravity((Boolean)state.get("noGravity"));arrow.setCritical((Boolean)state.get("critical"));arrow.setNoClip((Boolean)state.get("noClip"));arrow.setPierceLevel(((Number)state.get("pierce")).byteValue());arrow.getDataTracker().set(colorKey(),((Number)state.get("color")).intValue());
        Map<String,Object> block=map(state.get("inBlock"));BlockState restored=Boolean.TRUE.equals(block.get("null"))?null:CombatShadowTerrain.restore(Map.of("bounds",List.of(0,0,0,0,0,0),"cellOrder","Y_Z_X","terrainPalette",List.of(block),"cells",List.of(0))).getBlockState(new BlockPos(0,0,0));write(unique(PersistentProjectileEntity.class,BlockState.class),arrow,restored);write(unique(PersistentProjectileEntity.class,SoundEvent.class),arrow,Registry.SOUND_EVENT.getOrEmpty(new Identifier((String)state.get("sound"))).orElseThrow(()->fail("SOUND")));Map<String,Object> rng=map(state.get("rng"));CombatRandomState.restore(CombatArrowLaunchCapture.generator(arrow),new CombatRandomState.State(((Number)rng.get("seed48")).longValue(),(Boolean)rng.get("gaussianCached"),Long.parseUnsignedLong((String)rng.get("gaussianBits"),16)));
        if(!CombatSnapshotIO.hash(state).equals(CombatSnapshotIO.hash(capture(arrow))))throw fail("RESTORE_PROJECTION");
    }
    static boolean inGround(Map<String,Object> state){return Boolean.TRUE.equals(map(state.get("scalars")).get(PersistentProjectileEntity.class.getName()+"#inGround"));}
    static Object scalar(Object value,Class<?> type){if(!type.isPrimitive() && value instanceof Map<?,?> encoded && Boolean.TRUE.equals(encoded.get("null")))return null;if(type==double.class)return f64(value);if(type==float.class)return Float.intBitsToFloat(Integer.parseUnsignedInt((String)map(value).get("floatBits"),16));if(type==boolean.class)return value;if(type.isEnum()){@SuppressWarnings({"unchecked","rawtypes"}) Object out=Enum.valueOf((Class)type,(String)map(value).get("name"));return out;}Number n=(Number)value;if(type==int.class)return n.intValue();if(type==long.class)return n.longValue();if(type==short.class)return n.shortValue();if(type==byte.class)return n.byteValue();throw fail("SCALAR");}
    static double f64(Object value){return Double.longBitsToDouble(Long.parseUnsignedLong((String)map(value).get("doubleBits"),16));}
    private static double number(List<?> values,int i){return ((Number)values.get(i)).doubleValue();}
    static int flags(ArrowEntity arrow){return Byte.toUnsignedInt(arrow.getDataTracker().get(byteKey()));}
    @SuppressWarnings("unchecked")private static TrackedData<Byte> byteKey(){try{Field field=Entity.class.getDeclaredField("FLAGS");return (TrackedData<Byte>)read(field,null);}catch(NoSuchFieldException error){throw fail("FLAGS_LAYOUT");}}
    @SuppressWarnings("unchecked")private static TrackedData<Integer> colorKey(){try{Field field=ArrowEntity.class.getDeclaredField("COLOR");return (TrackedData<Integer>)read(field,null);}catch(NoSuchFieldException error){throw fail("COLOR_LAYOUT");}}
    private static void write(Field field,Object target,Object value)throws Exception{if(!field.trySetAccessible())throw fail("ACCESS");field.set(target,value);}
    private static IllegalStateException fail(String reason){return new IllegalStateException("ARROW_STEP_STATE_"+reason);}
}
