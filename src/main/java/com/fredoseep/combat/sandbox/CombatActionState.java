package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;

import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.data.TrackedData;
import net.minecraft.entity.data.TrackedDataHandlerRegistry;
import net.minecraft.entity.effect.StatusEffect;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.item.ItemStack;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.registry.Registry;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** Detached value projection; source observation never starts/stops item use or applies effects.
 * Worker restoration puts effect instances directly into its own map, retaining the attribute
 * modifiers already restored from the snapshot rather than applying them a second time. */
public final class CombatActionState {
    private CombatActionState(){}
    public static Map<String,Object> capture(Entity entity){
        if(!(entity instanceof LivingEntity living))return Map.of("schema","fredobot-action-state/1","living",false);
        Field active=unique(LivingEntity.class,ItemStack.class);ItemStack stack=(ItemStack)read(active,living);
        String alias=stack.isEmpty()?"EMPTY":stack==living.getMainHandStack()?"MAIN_HAND":stack==living.getOffHandStack()?"OFF_HAND":"DETACHED";
        List<Object> effects=new ArrayList<>();int[] count={0};
        for(StatusEffectInstance effect:living.getActiveStatusEffects().values().stream().sorted(Comparator.comparing(e->effectId(e.getEffectType()))).toList())effects.add(effect(effect,0,count,new IdentityHashMap<>()));
        Map<String,Object> out=new TreeMap<>();out.put("schema","fredobot-action-state/1");out.put("living",true);out.put("activeItem",CombatActorLoadout.stack(stack));out.put("activeItemAlias",alias);
        // ClientPlayerEntity overrides getActiveHand() with a nullable local cache.
        // Project the authoritative tracked hand bit, as LivingEntity does on the server.
        // Keep either hand value even while idle; the worker restores livingFlags exactly.
        int livingFlags=flags(living,LivingEntity.class);
        out.put("usingItem",living.isUsingItem());out.put("activeHand",(livingFlags&2)!=0?Hand.OFF_HAND.name():Hand.MAIN_HAND.name());out.put("preferredHand",living.preferredHand==null?"":living.preferredHand.name());out.put("useTicksLeft",living.getItemUseTimeLeft());
        out.put("entityFlags",flags(living,Entity.class));out.put("livingFlags",livingFlags);
        // Bit zero is NoAI. Source value is diagnostic and must not enable AI on the worker.
        if(living instanceof MobEntity)out.put("mobFlagsWithoutNoAi",flags(living,MobEntity.class)&~1);
        out.put("effects",List.copyOf(effects));return Map.copyOf(out);
    }
    public static Map<String,Object> restore(ServerWorld world,Map<String,Object> snapshot)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");
        if(!(snapshot.get("actors") instanceof List<?> actors))throw fail("ACTORS_MISSING");
        List<Plan> plans=new ArrayList<>();
        for(Object raw:actors){Map<String,Object> actor=map(raw);Entity entity=world.getEntity(UUID.fromString((String)actor.get("uuid")));if(entity==null || entity.world!=world)throw fail("ENTITY_NOT_REGISTERED");
            Map<String,Object> state=map(actor.get("action"));if(!"fredobot-action-state/1".equals(state.get("schema")) || Boolean.TRUE.equals(state.get("living"))!=(entity instanceof LivingEntity))throw fail("SCHEMA_OR_CATEGORY_MISMATCH");
            if(entity instanceof MobEntity mob && !mob.isAiDisabled())throw fail("MOB_AI_MUST_REMAIN_DISABLED");
            if(entity instanceof LivingEntity living)plans.add(new Plan(living,state));
        }
        int activeItems=0,effectCount=0,hiddenEffects=0,flagSlots=0;List<Object> verified=new ArrayList<>();
        for(Plan plan:plans){LivingEntity living=plan.entity;Map<String,Object> state=plan.state;Map<String,Object> loadout=CombatActorLoadout.capture(living);
            List<?> sourceEffects=list(state.get("effects"));if(sourceEffects.size()>128)throw fail("EFFECT_LIMIT");
            Map<StatusEffect,StatusEffectInstance> restoredEffects=new TreeMap<>(Comparator.comparing(CombatActionState::effectId));int[] total={0};
            for(Object raw:sourceEffects){StatusEffectInstance instance=restoreEffect(map(raw),0,total);if(restoredEffects.put(instance.getEffectType(),instance)!=null)throw fail("DUPLICATE_EFFECT");}
            effectCount+=restoredEffects.size();hiddenEffects+=total[0]-restoredEffects.size();
            // No onApplied/onRemoved hooks: numeric modifiers came from CombatActorLoadout.
            living.getActiveStatusEffects().clear();living.getActiveStatusEffects().putAll(restoredEffects);
            String alias=(String)state.get("activeItemAlias");ItemStack active=switch(alias){case "EMPTY"->ItemStack.EMPTY;case "MAIN_HAND"->living.getMainHandStack();case "OFF_HAND"->living.getOffHandStack();case "DETACHED"->CombatActorLoadout.restoreStack(map(state.get("activeItem")));default->throw fail("ACTIVE_ITEM_ALIAS");};
            if(!CombatSnapshotIO.hash(map(state.get("activeItem"))).equals(CombatSnapshotIO.hash(CombatActorLoadout.stack(active))))throw fail("ACTIVE_HAND_STACK_MISMATCH");
            if(Boolean.TRUE.equals(state.get("usingItem")) && active.isEmpty())throw fail("USING_EMPTY_ITEM");
            Field activeField=unique(LivingEntity.class,ItemStack.class);activeField.setAccessible(true);activeField.set(living,active);if(!active.isEmpty())activeItems++;
            String preferred=(String)state.get("preferredHand");living.preferredHand=preferred.isEmpty()?null:Hand.valueOf(preferred);
            setFlags(living,Entity.class,number(state.get("entityFlags")));setFlags(living,LivingEntity.class,number(state.get("livingFlags")));flagSlots+=2;
            if(living instanceof MobEntity mob){int flags=number(state.get("mobFlagsWithoutNoAi"));if((flags&1)!=0)throw fail("NOAI_MASK");setFlags(living,MobEntity.class,flags|1);flagSlots++;if(!mob.isAiDisabled())throw fail("NOAI_CHANGED");}
            if(read(activeField,living)!=active)throw fail("ACTIVE_ITEM_ALIAS_LOST");
            if(!CombatSnapshotIO.hash(loadout).equals(CombatSnapshotIO.hash(CombatActorLoadout.capture(living))))throw fail("ATTRIBUTES_OR_EQUIPMENT_CHANGED");
            Map<String,Object> observed=capture(living);if(!CombatSnapshotIO.hash(state).equals(CombatSnapshotIO.hash(observed)))throw fail("ROUNDTRIP_MISMATCH "+living.getUuid());
            verified.add(Map.of("uuid",living.getUuid().toString(),"action",observed));
        }
        return Map.ofEntries(Map.entry("schema","fredobot-action-report/1"),Map.entry("livingCount",plans.size()),Map.entry("activeItemsRestored",activeItems),Map.entry("effectCount",effectCount),Map.entry("hiddenEffectCount",hiddenEffects),Map.entry("trackedByteFlagSlots",flagSlots),Map.entry("projectionHash",CombatSnapshotIO.hash(Map.of("actors",verified))),Map.entry("itemUseProjectionVerified",true),Map.entry("activeItemAliasesVerified",true),Map.entry("effectProjectionVerified",true),Map.entry("trackedByteFlagsVerified",true),Map.entry("loadoutUnchanged",true),Map.entry("allMobAiDisabled",true),Map.entry("fullActionStateRestored",false),Map.entry("aiStateRestored",false),Map.entry("restoredActorTicks",0));
    }
    private record Plan(LivingEntity entity,Map<String,Object> state){}
    private static Object effect(StatusEffectInstance instance,int depth,int[] total,IdentityHashMap<StatusEffectInstance,Boolean> seen){
        if(depth>32 || ++total[0]>256 || seen.put(instance,true)!=null || instance.getClass()!=StatusEffectInstance.class)throw fail("EFFECT_GRAPH_UNSUPPORTED");
        StatusEffectInstance hidden=(StatusEffectInstance)read(unique(StatusEffectInstance.class,StatusEffectInstance.class),instance);
        Map<String,Object> scalars=new TreeMap<>();for(Field field:fieldMap(instance).values())if(field.getType().isPrimitive())scalars.put(key(field),encode(read(field,instance)));
        return Map.of("runtimeScalars",scalars,"type",effectId(instance.getEffectType()),"duration",instance.getDuration(),"amplifier",instance.getAmplifier(),"ambient",instance.isAmbient(),"particles",instance.shouldShowParticles(),"icon",instance.shouldShowIcon(),"hidden",hidden==null?Map.of("none",true):effect(hidden,depth+1,total,seen));
    }
    private static StatusEffectInstance restoreEffect(Map<String,Object> state,int depth,int[] total)throws Exception{
        if(depth>32 || ++total[0]>256)throw fail("EFFECT_GRAPH_LIMIT");StatusEffect type=Registry.STATUS_EFFECT.getOrEmpty(new Identifier((String)state.get("type"))).orElseThrow(()->fail("UNKNOWN_EFFECT"));
        int duration=integer(state.get("duration")),amplifier=integer(state.get("amplifier"));if(duration<0 || amplifier<0 || amplifier>255)throw fail("EFFECT_RANGE");
        StatusEffectInstance instance=new StatusEffectInstance(type,duration,amplifier,bool(state,"ambient"),bool(state,"particles"),bool(state,"icon"));Map<String,Object> scalars=map(state.get("runtimeScalars"));Map<String,Field> scalarFields=new TreeMap<>();for(var entry:fieldMap(instance).entrySet())if(entry.getValue().getType().isPrimitive())scalarFields.put(entry.getKey(),entry.getValue());if(!scalarFields.keySet().equals(scalars.keySet()))throw fail("EFFECT_SCALAR_LAYOUT");
        for(var entry:scalarFields.entrySet()){Field f=entry.getValue();Object v=scalars.get(entry.getKey());f.setAccessible(true);if(f.getType()==boolean.class){if(!(v instanceof Boolean))throw fail("EFFECT_BOOLEAN");f.set(instance,v);}else if(f.getType()==int.class)f.setInt(instance,integer(v));else throw fail("EFFECT_SCALAR_TYPE");}
        if(instance.getDuration()!=duration || instance.getAmplifier()!=amplifier || instance.isAmbient()!=bool(state,"ambient") || instance.shouldShowParticles()!=bool(state,"particles") || instance.shouldShowIcon()!=bool(state,"icon"))throw fail("EFFECT_DESCRIPTOR_MISMATCH");
        Map<String,Object> hidden=map(state.get("hidden"));
        if(!Boolean.TRUE.equals(hidden.get("none"))){StatusEffectInstance child=restoreEffect(hidden,depth+1,total);if(child.getEffectType()!=type)throw fail("HIDDEN_EFFECT_TYPE");Field field=unique(StatusEffectInstance.class,StatusEffectInstance.class);field.setAccessible(true);if(Modifier.isFinal(field.getModifiers()))throw fail("HIDDEN_EFFECT_FINAL");field.set(instance,child);}return instance;
    }
    @SuppressWarnings("unchecked")private static TrackedData<Byte> byteKey(Class<?> owner){List<TrackedData<?>> matches=new ArrayList<>();for(Field field:owner.getDeclaredFields())if(Modifier.isStatic(field.getModifiers()) && field.getType()==TrackedData.class){Object value=read(field,null);if(value instanceof TrackedData<?> data && data.getType()==TrackedDataHandlerRegistry.BYTE)matches.add(data);}if(matches.size()!=1)throw fail("BYTE_FLAG_LAYOUT "+owner.getName());return (TrackedData<Byte>)matches.get(0);}
    private static int flags(LivingEntity living,Class<?> owner){return Byte.toUnsignedInt(living.getDataTracker().get(byteKey(owner)));}
    private static void setFlags(LivingEntity living,Class<?> owner,int flags){living.getDataTracker().set(byteKey(owner),(byte)flags);}
    private static String effectId(StatusEffect effect){Identifier id=Registry.STATUS_EFFECT.getId(effect);if(id==null)throw fail("UNREGISTERED_EFFECT");return id.toString();}
    private static int integer(Object value){if(!(value instanceof Number n) || n.doubleValue()!=n.intValue())throw fail("INTEGER_REQUIRED");return n.intValue();}
    private static int number(Object value){int n=integer(value);if(n<0 || n>255)throw fail("FLAG_RANGE");return n;}
    private static boolean bool(Map<String,Object> map,String key){if(!(map.get(key) instanceof Boolean value))throw fail("BOOLEAN_REQUIRED");return value;}
    private static List<?> list(Object value){if(!(value instanceof List<?> list))throw fail("LIST_REQUIRED");return list;}
    private static IllegalStateException fail(String reason){return new IllegalStateException("ACTION_STATE_"+reason);}
}
