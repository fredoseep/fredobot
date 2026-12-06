package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.attribute.AttributeContainer;
import net.minecraft.entity.attribute.DefaultAttributeContainer;
import net.minecraft.entity.attribute.EntityAttribute;
import net.minecraft.entity.attribute.EntityAttributeInstance;
import net.minecraft.entity.attribute.EntityAttributeModifier;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Identifier;
import net.minecraft.util.registry.Registry;

/** Restores an explicit cache/name/set-membership projection in the worker only. Never evaluates
 * source attribute values/name suppliers, and never writes global default attribute instances. */
public final class CombatAttributeRuntimeState {
    private CombatAttributeRuntimeState(){}
    private static Field instanceField(String name){try{return EntityAttributeInstance.class.getDeclaredField(name);}catch(NoSuchFieldException error){throw fail("INSTANCE_FIELD "+name);}}
    private record Plan(LivingEntity living,AttributeContainer container,Object sourceContainer,Object sourceFallback,Map<String,Object> custom,Map<String,Object> fallback,List<String> tracked){}
    public static Map<String,Object> restore(ServerWorld world,Map<String,Object> snapshot)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");CombatRuntimeGraph graph=new CombatRuntimeGraph(world,snapshot);List<Plan> plans=new ArrayList<>();Map<Integer,DefaultAttributeContainer> defaults=new LinkedHashMap<>();List<Object> expected=new ArrayList<>(),observed=new ArrayList<>();int caches=0,names=0,trackedCount=0;
        for(Object raw:(List<?>)snapshot.get("actors")){
            Map<String,Object> actor=map(raw);Entity entity=world.getEntity(UUID.fromString((String)actor.get("uuid")));if(!(entity instanceof LivingEntity living))continue;if(living instanceof MobEntity mob && !mob.isAiDisabled())throw fail("MOB_AI_MUST_REMAIN_DISABLED");
            Map<String,Object> root=graph.entries(graph.roots.get(living.getUuid().toString()));Object ref=root.get(key(unique(LivingEntity.class,AttributeContainer.class)));Map<String,Object> fields=graph.fields(ref);Object fallbackRef=fields.get(key(unique(AttributeContainer.class,DefaultAttributeContainer.class)));
            Map<String,Object> custom=sourceInstances(graph,fields.get(key(unique(AttributeContainer.class,Map.class)))),fallback=sourceInstances(graph,graph.fields(fallbackRef).get(key(unique(DefaultAttributeContainer.class,Map.class))));
            Map<Integer,String> members=new TreeMap<>();for(var entry:custom.entrySet())members.put(graph.id(entry.getValue()),entry.getKey());List<String> tracked=new ArrayList<>();Set<String> seen=new HashSet<>();
            for(Object item:graph.values(fields.get(key(unique(AttributeContainer.class,Set.class))))){String id=members.get(graph.id(item));if(id==null || !seen.add(id))throw fail("TRACKED_REFERENCE_OUTSIDE_CUSTOM_OR_DUPLICATE");tracked.add(id);}tracked.sort(String::compareTo);
            // Validate every supported source projection before changing a container.
            Map<String,Object> expectedCustom=new TreeMap<>(),expectedFallback=new TreeMap<>();for(var entry:custom.entrySet())expectedCustom.put(entry.getKey(),sourceProjection(graph,entry.getValue()));for(var entry:fallback.entrySet())expectedFallback.put(entry.getKey(),sourceProjection(graph,entry.getValue()));
            expected.add(Map.of("uuid",living.getUuid().toString(),"custom",expectedCustom,"fallback",expectedFallback,"tracked",tracked));plans.add(new Plan(living,living.getAttributes(),ref,fallbackRef,custom,fallback,tracked));
        }
        // Clone defaults once per source node. Keep sharing within this job, not global sharing.
        for(Plan plan:plans)if(!defaults.containsKey(graph.id(plan.sourceFallback))){
            DefaultAttributeContainer.Builder builder=new DefaultAttributeContainer.Builder();
            for(var entry:plan.fallback.entrySet()){
                EntityAttribute attribute=Registry.ATTRIBUTE.getOrEmpty(new Identifier(entry.getKey())).orElseThrow(()->fail("UNKNOWN_ATTRIBUTE"));Map<String,Object> projection=sourceProjection(graph,entry.getValue());
                builder.add(attribute,bits(projection.get("base")));EntityAttributeInstance instance=instances(read(unique(DefaultAttributeContainer.Builder.class,Map.class),builder)).get(entry.getKey());
                for(Object item:(List<?>)projection.get("modifiers")){Map<String,Object> saved=map(item);EntityAttributeModifier modifier=new EntityAttributeModifier(UUID.fromString((String)saved.get("uuid")),ReadOnlyModifierName.require(map(saved.get("name"))),bits(saved.get("amount")),EntityAttributeModifier.Operation.valueOf((String)saved.get("operation")));if(Boolean.TRUE.equals(saved.get("persistent")))instance.addPersistentModifier(modifier);else instance.addTemporaryModifier(modifier);}
            }
            DefaultAttributeContainer clone=builder.build();for(var entry:plan.fallback.entrySet()){EntityAttributeInstance instance=instances(read(unique(DefaultAttributeContainer.class,Map.class),clone)).get(entry.getKey());restoreCache(instance,sourceProjection(graph,entry.getValue()));caches++;names+=instance.getModifiers().size();}
            defaults.put(graph.id(plan.sourceFallback),clone);
        }
        for(Plan plan:plans){
            Field fallbackField=unique(AttributeContainer.class,DefaultAttributeContainer.class);if(!fallbackField.trySetAccessible())throw fail("FALLBACK_ACCESS");fallbackField.set(plan.container,defaults.get(graph.id(plan.sourceFallback)));if(read(fallbackField,plan.container)!=defaults.get(graph.id(plan.sourceFallback)))throw fail("FALLBACK_ALIAS");
            Map<String,EntityAttributeInstance> actual=instances(read(unique(AttributeContainer.class,Map.class),plan.container));if(!actual.keySet().equals(plan.custom.keySet()))throw fail("CUSTOM_KEY_LAYOUT");
            Map<String,Object> customProjection=new TreeMap<>(),fallbackProjection=new TreeMap<>();for(var entry:plan.custom.entrySet()){EntityAttributeInstance instance=actual.get(entry.getKey());restoreCache(instance,sourceProjection(graph,entry.getValue()));customProjection.put(entry.getKey(),nativeProjection(instance));caches++;names+=instance.getModifiers().size();}
            @SuppressWarnings("unchecked") Set<EntityAttributeInstance> tracked=(Set<EntityAttributeInstance>)read(unique(AttributeContainer.class,Set.class),plan.container);tracked.clear();for(String id:plan.tracked)tracked.add(actual.get(id));trackedCount+=tracked.size();
            for(var entry:instances(read(unique(DefaultAttributeContainer.class,Map.class),defaults.get(graph.id(plan.sourceFallback)))).entrySet())fallbackProjection.put(entry.getKey(),nativeProjection(entry.getValue()));
            List<String> trackedIds=tracked.stream().map(instance->Registry.ATTRIBUTE.getId(instance.getAttribute()).toString()).sorted().toList();observed.add(Map.of("uuid",plan.living.getUuid().toString(),"custom",customProjection,"fallback",fallbackProjection,"tracked",trackedIds));
        }
        String expectedHash=CombatSnapshotIO.hash(Map.of("actors",expected)),observedHash=CombatSnapshotIO.hash(Map.of("actors",observed));if(!expectedHash.equals(observedHash))throw fail("PROJECTION_MISMATCH");
        return Map.ofEntries(Map.entry("schema","fredobot-attribute-runtime/1"),Map.entry("livingCount",plans.size()),Map.entry("fallbackClonesCreated",defaults.size()),Map.entry("cacheInstancesRestored",caches),Map.entry("constantModifierNamesRestored",names),Map.entry("trackedMembersRestored",trackedCount),Map.entry("projectionHash",observedHash),Map.entry("cacheProjectionVerified",true),Map.entry("trackedMembershipVerified",true),Map.entry("constantNameProjectionVerified",true),Map.entry("jobLocalFallbackSharingVerified",true),Map.entry("globalDefaultsModified",false),Map.entry("sourceCallbacksExecuted",0),Map.entry("restoredActorTicks",0),Map.entry("trackedIterationOrderRestored",false),Map.entry("fullAttributeRuntimeRestored",false),Map.entry("aiStateRestored",false));
    }
    private static void restoreCache(EntityAttributeInstance instance,Map<String,Object> projection)throws Exception{
        Field dirty=instanceField("dirty"),value=instanceField("value");if(!dirty.trySetAccessible() || !value.trySetAccessible())throw fail("CACHE_ACCESS");value.setDouble(instance,bits(projection.get("value")));if(!(projection.get("dirty") instanceof Boolean flag))throw fail("DIRTY_TYPE");dirty.setBoolean(instance,flag);
    }
    private static Map<String,Object> sourceProjection(CombatRuntimeGraph graph,Object ref){
        Map<String,Object> fields=graph.fields(ref);Map<String,Object> modifiers=new TreeMap<>();Set<Integer> persistent=new HashSet<>();for(Object item:graph.values(fields.get(key(unique(EntityAttributeInstance.class,Set.class)))))persistent.add(graph.id(item));
        for(Object item:graph.values(fields.get(key(instanceField("byId"))))){List<?> pair=(List<?>)item;Object modifierRef=pair.get(1);Map<String,Object> state=graph.fields(modifierRef);String uuid=(String)map(state.get(key(unique(EntityAttributeModifier.class,UUID.class)))).get("uuid");if(!uuid.equals(map(pair.get(0)).get("uuid")))throw fail("MODIFIER_UUID_ALIAS");Map<String,Object> name=ReadOnlyModifierName.fromGraph(graph,state.get(key(unique(EntityAttributeModifier.class,Supplier.class))));ReadOnlyModifierName.require(name);
            Object amount=state.get(key(unique(EntityAttributeModifier.class,double.class)));String operation=(String)map(state.get(key(unique(EntityAttributeModifier.class,EntityAttributeModifier.Operation.class)))).get("name");modifiers.put(uuid,Map.of("uuid",uuid,"name",name,"amount",amount,"operation",operation,"persistent",persistent.remove(graph.id(modifierRef))));
        }
        if(!persistent.isEmpty())throw fail("PERSISTENT_MODIFIER_LAYOUT");
        return Map.of("base",fields.get(key(instanceField("baseValue"))),"dirty",fields.get(key(instanceField("dirty"))),"value",fields.get(key(instanceField("value"))),"modifiers",new ArrayList<>(modifiers.values()));
    }
    private static Map<String,Object> nativeProjection(EntityAttributeInstance instance){
        @SuppressWarnings("unchecked") Set<EntityAttributeModifier> persistent=(Set<EntityAttributeModifier>)read(unique(EntityAttributeInstance.class,Set.class),instance);List<Object> modifiers=new ArrayList<>();
        for(EntityAttributeModifier modifier:instance.getModifiers().stream().sorted((a,b)->a.getId().toString().compareTo(b.getId().toString())).toList())modifiers.add(Map.of("uuid",modifier.getId().toString(),"name",ReadOnlyModifierName.capture(modifier),"amount",encode(modifier.getValue()),"operation",modifier.getOperation().name(),"persistent",persistent.contains(modifier)));
        return Map.of("base",encode(instance.getBaseValue()),"dirty",read(instanceField("dirty"),instance),"value",encode(read(instanceField("value"),instance)),"modifiers",modifiers);
    }
    private static Map<String,Object> sourceInstances(CombatRuntimeGraph graph,Object ref){Map<String,Object> result=new TreeMap<>();for(Object raw:graph.values(ref)){List<?> pair=(List<?>)raw;Map<String,Object> key=map(pair.get(0));if(!"minecraft:attribute".equals(key.get("registry")) || result.put((String)key.get("id"),pair.get(1))!=null)throw fail("ATTRIBUTE_MAP");}if(result.size()>256)throw fail("ATTRIBUTE_LIMIT");return result;}
    private static Map<String,EntityAttributeInstance> instances(Object map){Map<String,EntityAttributeInstance> result=new TreeMap<>();for(var entry:((Map<?,?>)map).entrySet())result.put(Registry.ATTRIBUTE.getId((EntityAttribute)entry.getKey()).toString(),(EntityAttributeInstance)entry.getValue());return result;}
    private static double bits(Object encoded){return Double.longBitsToDouble(Long.parseUnsignedLong((String)map(encoded).get("doubleBits"),16));}
    private static IllegalStateException fail(String reason){return new IllegalStateException("ATTRIBUTE_RUNTIME_"+reason);}
}
