package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.attribute.AttributeContainer;
import net.minecraft.entity.attribute.DefaultAttributeContainer;
import net.minecraft.entity.attribute.EntityAttribute;
import net.minecraft.entity.attribute.EntityAttributeInstance;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.registry.Registry;

/** Capture identity checks only, using constructor-owned child callbacks. No callback invocation
 * or scalar/cache/tracked-set writes on snapshot actors or global default containers. */
public final class CombatAttributeCallbackState {
    private CombatAttributeCallbackState(){}
    private record Slot(String path,Object source,Object callback){}
    public static Map<String,Object> verify(ServerWorld world,Map<String,Object> snapshot){
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");
        CombatRuntimeGraph graph=new CombatRuntimeGraph(world,snapshot);Map<Integer,Object> bindings=new LinkedHashMap<>();List<Slot> slots=new ArrayList<>();List<Object> verified=new ArrayList<>();int livingCount=0,customCount=0,fallbackCount=0;
        for(Object raw:(List<?>)snapshot.get("actors")){
            Map<String,Object> actor=map(raw);Entity entity=world.getEntity(UUID.fromString((String)actor.get("uuid")));if(!(entity instanceof LivingEntity living))continue;
            if(living instanceof MobEntity mob && !mob.isAiDisabled())throw fail("MOB_AI_MUST_REMAIN_DISABLED");livingCount++;
            Map<String,Object> source=graph.entries(graph.roots.get(living.getUuid().toString()));Field attributesField=unique(LivingEntity.class,AttributeContainer.class);Object ref=source.get(key(attributesField));AttributeContainer container=living.getAttributes();bind(bindings,graph.id(ref),container);
            Map<String,Object> fields=graph.fields(ref);Object fallbackRef=fields.get(key(unique(AttributeContainer.class,DefaultAttributeContainer.class)));DefaultAttributeContainer fallback=(DefaultAttributeContainer)read(unique(AttributeContainer.class,DefaultAttributeContainer.class),container);bind(bindings,graph.id(fallbackRef),fallback);
            Map<String,EntityAttributeInstance> custom=instances(read(unique(AttributeContainer.class,Map.class),container));Map<String,Object> sourceCustom=sourceInstances(graph,fields.get(key(unique(AttributeContainer.class,Map.class))));
            Map<String,EntityAttributeInstance> defaults=instances(read(unique(DefaultAttributeContainer.class,Map.class),fallback));Map<String,Object> sourceDefaults=sourceInstances(graph,graph.fields(fallbackRef).get(key(unique(DefaultAttributeContainer.class,Map.class))));
            bindInstances(graph,bindings,sourceCustom,custom);bindInstances(graph,bindings,sourceDefaults,defaults);
            String path=living.getUuid()+"/attributes";
            for(var entry:custom.entrySet()){Object instanceRef=sourceCustom.get(entry.getKey());Object callback=read(unique(EntityAttributeInstance.class,Consumer.class),entry.getValue());Object savedCallback=graph.fields(instanceRef).get(key(unique(EntityAttributeInstance.class,Consumer.class)));slots.add(new Slot(path+"/custom/"+entry.getKey(),savedCallback,callback));customCount++;}
            for(var entry:defaults.entrySet()){
                Object instanceRef=sourceDefaults.get(entry.getKey());Object callback=read(unique(EntityAttributeInstance.class,Consumer.class),entry.getValue());Object savedCallback=graph.fields(instanceRef).get(key(unique(EntityAttributeInstance.class,Consumer.class)));
                bindBuilder(graph,bindings,savedCallback,callback,sourceDefaults,defaults,path+"/fallback/"+entry.getKey(),verified);
                slots.add(new Slot(path+"/fallback/"+entry.getKey(),savedCallback,callback));fallbackCount++;
            }
            verified.add(Map.of("path",path,"customAttributes",new ArrayList<>(custom.keySet()),"fallbackAttributes",new ArrayList<>(defaults.keySet())));
        }
        CombatCallbackCapture captures=new CombatCallbackCapture(world,graph,bindings);for(Slot slot:slots)captures.verify(slot.source,slot.callback,slot.path);Map<String,Object> report=captures.report();
        if(!Boolean.TRUE.equals(report.get("allCaptureSlotsVerified")))throw fail("UNVERIFIED_CALLBACK_CAPTURE");
        return Map.ofEntries(Map.entry("schema","fredobot-attribute-callback/1"),Map.entry("livingCount",livingCount),Map.entry("customCallbacksChecked",customCount),Map.entry("fallbackCallbacksChecked",fallbackCount),Map.entry("callbackCaptureReport",report),Map.entry("layoutHash",CombatSnapshotIO.hash(Map.of("fields",verified))),Map.entry("containerBindingsVerified",true),Map.entry("frozenBuilderBindingsVerified",true),Map.entry("sourceCallbacksExecuted",0),Map.entry("callbacksInvokedByThisStage",0),Map.entry("attributeWritesByThisStage",0),Map.entry("restoredActorTicks",0),Map.entry("modifierNameSuppliersVerified",false),Map.entry("fullAttributeRuntimeRestored",false),Map.entry("aiStateRestored",false));
    }
    private static void bindBuilder(CombatRuntimeGraph graph,Map<Integer,Object> bindings,Object source,Object callback,Map<String,Object> expectedSource,Map<String,EntityAttributeInstance> expectedNative,String path,List<Object> verified){
        Object builder=null;String captureName=null;
        for(Field field:fieldMap(callback).values())if(field.getType()==DefaultAttributeContainer.Builder.class){if(builder!=null)throw fail("BUILDER_CAPTURE_AMBIGUOUS");builder=read(field,callback);captureName=field.getName();}
        if(builder==null)throw fail("BUILDER_CAPTURE_MISSING");Object sourceBuilder=null;
        for(var entry:graph.fields(source).entrySet())if(entry.getKey().endsWith("#"+captureName)){sourceBuilder=entry.getValue();break;}
        if(sourceBuilder==null || !DefaultAttributeContainer.Builder.class.getName().equals(graph.node(sourceBuilder).get("type")))throw fail("BUILDER_SOURCE_TYPE");bind(bindings,graph.id(sourceBuilder),builder);
        Map<String,Object> sourceFields=graph.fields(sourceBuilder);Field frozen=unique(DefaultAttributeContainer.Builder.class,boolean.class);
        if(!Boolean.TRUE.equals(read(frozen,builder)) || !Boolean.TRUE.equals(sourceFields.get(key(frozen))))throw fail("BUILDER_NOT_FROZEN");
        Map<String,Object> sourceInstances=sourceInstances(graph,sourceFields.get(key(unique(DefaultAttributeContainer.Builder.class,Map.class))));Map<String,EntityAttributeInstance> nativeInstances=instances(read(unique(DefaultAttributeContainer.Builder.class,Map.class),builder));
        if(!sourceInstances.keySet().equals(expectedSource.keySet()) || !nativeInstances.keySet().equals(expectedNative.keySet()))throw fail("BUILDER_ATTRIBUTE_LAYOUT");
        for(String attribute:sourceInstances.keySet())if(graph.id(sourceInstances.get(attribute))!=graph.id(expectedSource.get(attribute)) || nativeInstances.get(attribute)!=expectedNative.get(attribute))throw fail("BUILDER_INSTANCE_ALIAS");
        verified.add(Map.of("path",path,"sourceBuilder",graph.id(sourceBuilder),"frozen",true));
    }
    private static void bindInstances(CombatRuntimeGraph graph,Map<Integer,Object> bindings,Map<String,Object> source,Map<String,EntityAttributeInstance> actual){
        if(!source.keySet().equals(actual.keySet()))throw fail("ATTRIBUTE_KEY_LAYOUT");for(String id:source.keySet()){
            Object ref=source.get(id);if(!actual.get(id).getClass().getName().equals(graph.node(ref).get("type")))throw fail("INSTANCE_TYPE");Map<String,Object> type=map(graph.fields(ref).get(key(unique(EntityAttributeInstance.class,EntityAttribute.class))));if(!"minecraft:attribute".equals(type.get("registry")) || !id.equals(type.get("id")))throw fail("INSTANCE_REGISTRY_ALIAS");bind(bindings,graph.id(ref),actual.get(id));
        }
    }
    private static Map<String,Object> sourceInstances(CombatRuntimeGraph graph,Object ref){
        Map<String,Object> result=new TreeMap<>();for(Object raw:graph.values(ref)){if(!(raw instanceof List<?> pair) || pair.size()!=2)throw fail("ATTRIBUTE_MAP_ENTRY");Map<String,Object> attribute=map(pair.get(0));if(!"minecraft:attribute".equals(attribute.get("registry")) || !(attribute.get("id") instanceof String id) || result.put(id,pair.get(1))!=null)throw fail("ATTRIBUTE_REGISTRY_KEY");}if(result.size()>256)throw fail("ATTRIBUTE_LIMIT");return result;
    }
    private static Map<String,EntityAttributeInstance> instances(Object value){
        Map<String,EntityAttributeInstance> result=new TreeMap<>();for(var entry:((Map<?,?>)value).entrySet()){if(!(entry.getKey() instanceof EntityAttribute attribute) || !(entry.getValue() instanceof EntityAttributeInstance instance) || instance.getAttribute()!=attribute)throw fail("NATIVE_ATTRIBUTE_MAP");result.put(Registry.ATTRIBUTE.getId(attribute).toString(),instance);}return result;
    }
    private static void bind(Map<Integer,Object> bindings,int id,Object target){Object prior=bindings.putIfAbsent(id,target);if(prior!=null && prior!=target)throw fail("SOURCE_ALIAS_MISMATCH");}
    /** Disposable fixture containers only; never uses snapshot or registry default instances. */
    public static Map<String,Object> contractProbe(){
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");
        DefaultAttributeContainer.Builder builder=new DefaultAttributeContainer.Builder();builder.add(EntityAttributes.GENERIC_MAX_HEALTH,20).add(EntityAttributes.GENERIC_FOLLOW_RANGE,16);DefaultAttributeContainer defaults=builder.build();AttributeContainer first=new AttributeContainer(defaults),other=new AttributeContainer(defaults);
        EntityAttributeInstance tracked=first.getCustomInstance(EntityAttributes.GENERIC_MAX_HEALTH),untracked=first.getCustomInstance(EntityAttributes.GENERIC_FOLLOW_RANGE);other.getCustomInstance(EntityAttributes.GENERIC_MAX_HEALTH);first.getTracked().clear();other.getTracked().clear();
        callback(tracked).accept(tracked);if(!first.getTracked().contains(tracked) || !other.getTracked().isEmpty())throw fail("CONTRACT_CONTAINER_ISOLATION");
        first.getTracked().clear();callback(untracked).accept(untracked);if(!first.getTracked().isEmpty())throw fail("CONTRACT_UNTRACKED_FILTER");
        tracked.setBaseValue(21);if(!first.getTracked().contains(tracked) || !other.getTracked().isEmpty())throw fail("CONTRACT_NATIVE_UPDATE");
        EntityAttributeInstance frozen=instances(read(unique(DefaultAttributeContainer.class,Map.class),defaults)).get("minecraft:generic.max_health");boolean rejected=false;try{callback(frozen).accept(frozen);}catch(UnsupportedOperationException expected){rejected=true;}if(!rejected)throw fail("CONTRACT_FROZEN_GUARD");
        if(!Boolean.TRUE.equals(read(unique(DefaultAttributeContainer.Builder.class,boolean.class),builder)) || frozen.getBaseValue()!=20)throw fail("CONTRACT_DEFAULT_CHANGED");
        return Map.of("schema","fredobot-attribute-callback-contract/1","fixtureOnly",true,"contractChecks",5,"vanillaContractsVerified",true,"sourceCallbacksExecuted",0,"snapshotCallbacksInvoked",0,"restoredActorTicks",0);
    }
    @SuppressWarnings("unchecked")private static Consumer<EntityAttributeInstance> callback(EntityAttributeInstance instance){return (Consumer<EntityAttributeInstance>)read(unique(EntityAttributeInstance.class,Consumer.class),instance);}
    private static IllegalStateException fail(String reason){return new IllegalStateException("ATTRIBUTE_CALLBACK_"+reason);}
}
