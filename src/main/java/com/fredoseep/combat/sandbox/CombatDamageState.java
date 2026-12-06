package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.entity.damage.DamageRecord;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.damage.DamageTracker;
import net.minecraft.entity.damage.EntityDamageSource;
import net.minecraft.entity.damage.ProjectileDamageSource;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.registry.Registry;

/** Read-only historical damage projection. No damage(), tracker.update(), NBT or callbacks.
 * Unresolved history references are described, never added to the live actor set or erased. */
public final class CombatDamageState {
    private CombatDamageState(){}
    public static Map<String,Object> capture(Entity entity){
        if(!(entity instanceof LivingEntity living))return Map.of("living",false);
        Capture capture=new Capture(living);DamageTracker tracker=(DamageTracker)read(unique(LivingEntity.class,DamageTracker.class),living);
        Map<String,Object> trackerFields=new TreeMap<>();List<Object> records=new ArrayList<>();
        for(Field field:fieldMap(tracker).values()){
            Object value=read(field,tracker);
            if(field.getType()==List.class){for(Object raw:(List<?>)value){if(!(raw instanceof DamageRecord record))throw fail("RECORD_TYPE");if(records.size()>=256)throw fail("RECORD_LIMIT");Map<String,Object> fields=new TreeMap<>();
                for(Field recordField:fieldMap(record).values()){Object item=read(recordField,record);fields.put(key(recordField),item instanceof DamageSource source?capture.source(source):scalar(item));}records.add(fields);}}
            else if(field.getType()==LivingEntity.class){if(value!=living)throw fail("TRACKER_OWNER");}
            else trackerFields.put(key(field),scalar(value));
        }
        Object last=capture.source((DamageSource)read(unique(LivingEntity.class,DamageSource.class),living));
        return Map.of("living",true,"schema","fredobot-damage-state/1","lastSource",last,"tracker",trackerFields,"records",records,"sources",capture.sources,"dependencies",new ArrayList<>(capture.dependencies.values()));
    }
    private static final class Capture {
        final LivingEntity owner;final IdentityHashMap<DamageSource,Integer> ids=new IdentityHashMap<>();
        final List<Object> sources=new ArrayList<>();final Map<String,Object> dependencies=new TreeMap<>();
        Capture(LivingEntity owner){this.owner=owner;}
        Object source(DamageSource source){
            if(source==null)return Map.of("null",true);Integer prior=ids.get(source);if(prior!=null)return Map.of("source",prior);
            if(sources.size()>=256)throw fail("SOURCE_LIMIT");int id=sources.size();ids.put(source,id);sources.add(Map.of());Map<String,Object> fields=new TreeMap<>();
            for(Field field:fieldMap(source).values()){
                Object value=read(field,source);
                if(value instanceof Entity target){
                    String uuid=target.getUuid().toString();boolean live=target.world instanceof ServerWorld world && world.getEntity(target.getUuid())==target;
                    Map<String,Object> dependency=new TreeMap<>(Map.of("uuid",uuid,"type",Registry.ENTITY_TYPE.getId(target.getType()).toString(),"removed",target.removed,"registeredInSourceWorld",live,"sameWorld",target.world==owner.world,"position",List.of(target.getX(),target.getY(),target.getZ())));
                    if(CombatHistoricalArrow.eligible(target))dependency.put("historicalArrow",CombatHistoricalArrow.capture(target));dependencies.put(uuid,dependency);
                    fields.put(key(field),Map.of("entityRef",uuid));
                }else fields.put(key(field),scalar(value));
            }
            String singleton="";for(Field field:DamageSource.class.getDeclaredFields())if(Modifier.isStatic(field.getModifiers()) && field.getType()==DamageSource.class && read(field,null)==source){singleton=field.getName();break;}
            sources.set(id,Map.of("id",id,"type",source.getClass().getName(),"fields",fields,"singleton",singleton));return Map.of("source",id);
        }
    }
    public static Map<String,Object> restore(ServerWorld world,Map<String,Object> snapshot)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");
        List<Object> projections=new ArrayList<>(),pending=new ArrayList<>();int livingCount=0,restored=0,sourceCount=0,recordCount=0;Map<String,ArrowEntity> history=new TreeMap<>();Map<String,Object> historyDescriptors=new TreeMap<>();
        for(Object raw:list(snapshot.get("actors"))){Map<String,Object> actor=map(raw);Entity entity=world.getEntity(UUID.fromString((String)actor.get("uuid")));Map<String,Object> saved=map(actor.get("damage"));
            if(!(entity instanceof LivingEntity living)){if(!Boolean.FALSE.equals(saved.get("living")))throw fail("LIVING_LAYOUT");continue;}livingCount++;if(living instanceof MobEntity mob && !mob.isAiDisabled())throw fail("MOB_AI_MUST_REMAIN_DISABLED");
            if(!Boolean.TRUE.equals(saved.get("living")))throw fail("LIVING_DESCRIPTOR");List<?> sources=list(saved.get("sources"));List<String> reasons=new ArrayList<>();
            Map<String,Map<String,Object>> dependencies=new TreeMap<>();Map<String,Object> plannedHistory=new TreeMap<>();
            for(Object item:list(saved.get("dependencies"))){Map<String,Object> dependency=map(item);String uuid=(String)dependency.get("uuid");if(dependencies.put(uuid,dependency)!=null)throw fail("DUPLICATE_DEPENDENCY");}
            for(Object item:sources){Map<String,Object> source=map(item);String type=(String)source.get("type");if(!supported(type))reasons.add("UNSUPPORTED_DAMAGE_SOURCE "+type);
                for(Object value:map(source.get("fields")).values())if(value instanceof Map<?,?> m && m.get("entityRef") instanceof String id){
                    Map<String,Object> dependency=dependencies.get(id);if(dependency==null)throw fail("DEPENDENCY_MISSING "+id);
                    if(!Boolean.TRUE.equals(dependency.get("sameWorld"))){reasons.add("HISTORICAL_ENTITY_OTHER_WORLD "+id);continue;}
                    boolean detached=!Boolean.TRUE.equals(dependency.get("registeredInSourceWorld"));
                    if(detached && Boolean.TRUE.equals(dependency.get("removed")) && "minecraft:arrow".equals(dependency.get("type")) && dependency.get("historicalArrow") instanceof Map<?,?>){
                        if(world.getEntity(UUID.fromString(id))!=null){reasons.add("HISTORICAL_UUID_COLLIDES_WITH_ACTOR "+id);continue;}
                        Map<String,Object> descriptor=map(dependency.get("historicalArrow"));if(!id.equals(descriptor.get("uuid")) || !same(dependency.get("position"),descriptor.get("position")))throw fail("HISTORY_DESCRIPTOR_IDENTITY");plannedHistory.put(id,descriptor);
                    }else{if(world.getEntity(UUID.fromString(id))==null)reasons.add("HISTORICAL_ENTITY_UNAVAILABLE "+id);if(detached)reasons.add("HISTORICAL_ENTITY_DETACHED "+id);}
                }
            }
            if(!reasons.isEmpty()){pending.add(Map.of("uuid",actor.get("uuid"),"reasons",reasons.stream().distinct().sorted().toList(),"dependencies",saved.get("dependencies"),"policy","DEFER_ENTIRE_ACTOR_DAMAGE_STATE"));continue;}
            Map<String,Entity> historyBindings=new TreeMap<>();
            for(var entry:plannedHistory.entrySet()){
                String uuid=entry.getKey();Map<String,Object> descriptor=map(entry.getValue());
                if(history.containsKey(uuid)){if(!same(historyDescriptors.get(uuid),descriptor))throw fail("HISTORY_UUID_DESCRIPTOR_CONFLICT");}
                else{if(history.size()>=256)throw fail("HISTORY_LIMIT");history.put(uuid,CombatHistoricalArrow.restore(world,descriptor,historyId(world,history)));historyDescriptors.put(uuid,descriptor);}
                historyBindings.put(uuid,history.get(uuid));
            }
            List<DamageSource> rebound=new ArrayList<>();
            for(int i=0;i<sources.size();i++){Map<String,Object> source=map(sources.get(i));if(!(source.get("id") instanceof Number n) || n.intValue()!=i)throw fail("SOURCE_ID");rebound.add(restoreSource(world,source,historyBindings));}
            List<DamageRecord> records=new ArrayList<>();for(Object item:list(saved.get("records"))){Map<String,Object> fields=map(item);DamageRecord record=new DamageRecord(resolve(value(fields,"damageSource"),rebound),number(value(fields,"entityAge")).intValue(),floating(value(fields,"entityHealth")),floating(value(fields,"damage")),nullableString(value(fields,"fallDeathSuffix")),floating(value(fields,"fallDistance")));verifyFields(record,fields,rebound);records.add(record);}
            DamageSource last=resolve(saved.get("lastSource"),rebound);DamageTracker tracker=(DamageTracker)read(unique(LivingEntity.class,DamageTracker.class),living);Map<String,Object> trackerFields=map(saved.get("tracker"));
            for(Field field:fieldMap(tracker).values())if(field.getType()!=List.class && field.getType()!=LivingEntity.class){if(!trackerFields.containsKey(key(field)))throw fail("TRACKER_FIELD_MISSING");setScalar(field,tracker,trackerFields.get(key(field)));}
            @SuppressWarnings("unchecked") List<DamageRecord> existing=(List<DamageRecord>)read(unique(DamageTracker.class,List.class),tracker);existing.clear();existing.addAll(records);
            Field lastField=unique(LivingEntity.class,DamageSource.class);if(!lastField.trySetAccessible())throw fail("LAST_SOURCE_ACCESS");lastField.set(living,last);
            Map<String,Object> observed=capture(living);if(!CombatSnapshotIO.hash(projection(saved)).equals(CombatSnapshotIO.hash(projection(observed))))throw fail("ROUNDTRIP_MISMATCH");
            projections.add(Map.of("uuid",actor.get("uuid"),"damage",projection(observed)));restored++;sourceCount+=sources.size();recordCount+=records.size();
        }
        for(ArrowEntity arrow:history.values())CombatHistoricalArrow.verifyDetached(world,arrow);
        return Map.ofEntries(Map.entry("schema","fredobot-damage-report/2"),Map.entry("livingCount",livingCount),Map.entry("actorsRestored",restored),Map.entry("sourceCount",sourceCount),Map.entry("recordCount",recordCount),Map.entry("pending",pending),Map.entry("projectionHash",CombatSnapshotIO.hash(Map.of("actors",projections))),Map.entry("supportedProjectionVerified",true),Map.entry("allActorDamageProjectionsRestored",pending.isEmpty()),Map.entry("historyEntityClonesCreated",history.size()),Map.entry("historicalArrowProjections",new ArrayList<>(historyDescriptors.values())),Map.entry("historicalArrowsUnregistered",true),Map.entry("historicalArrowTicks",0),Map.entry("historicalArrowProjectionVerified",true),Map.entry("fullHistoricalEntityStateRestored",false),Map.entry("sourceCallbacksExecuted",0),Map.entry("damageHooksInvoked",0),Map.entry("restoredActorTicks",0),Map.entry("aiStateRestored",false));
    }
    private static DamageSource restoreSource(ServerWorld world,Map<String,Object> saved,Map<String,Entity> historyBindings)throws Exception{
        String type=(String)saved.get("type");Map<String,Object> fields=map(saved.get("fields"));String name=(String)value(fields,"name");DamageSource source;
        if(saved.get("singleton") instanceof String singleton && !singleton.isEmpty()){Field field=DamageSource.class.getDeclaredField(singleton);if(!Modifier.isStatic(field.getModifiers()) || field.getType()!=DamageSource.class)throw fail("SINGLETON_FIELD");source=(DamageSource)read(field,null);if(!source.getClass().getName().equals(type))throw fail("SINGLETON_TYPE");verifyFields(source,fields,List.of());return source;}
        if(type.equals(DamageSource.class.getName())){Constructor<DamageSource> constructor=DamageSource.class.getDeclaredConstructor(String.class);if(!constructor.trySetAccessible())throw fail("CONSTRUCTOR_ACCESS");source=constructor.newInstance(name);}
        else{Entity direct=entity(world,value(fields,"source"),historyBindings);source=type.equals(EntityDamageSource.class.getName())?new EntityDamageSource(name,direct):new ProjectileDamageSource(name,direct,entity(world,value(fields,"attacker"),historyBindings));}
        if(!fieldMap(source).keySet().equals(fields.keySet()))throw fail("SOURCE_FIELD_LAYOUT");
        for(Field field:fieldMap(source).values())if(!Entity.class.isAssignableFrom(field.getType()))setScalar(field,source,fields.get(key(field)));
        verifyFields(source,fields,List.of());return source;
    }
    private static void verifyFields(Object object,Map<String,Object> fields,List<DamageSource> sources){
        if(!fieldMap(object).keySet().equals(fields.keySet()))throw fail("FIELD_LAYOUT");
        for(Field field:fieldMap(object).values()){Object current=read(field,object),expected=fields.get(key(field));if(current instanceof DamageSource){if(current!=resolve(expected,sources))throw fail("SOURCE_ALIAS");}else if(!same(scalar(current),expected))throw fail("FIELD_ROUNDTRIP "+key(field));}
    }
    private static void setScalar(Field field,Object target,Object encoded)throws Exception{
        Object decoded;if(encoded instanceof Map<?,?> m && Boolean.TRUE.equals(m.get("null")))decoded=null;else if(field.getType()==float.class)decoded=floating(encoded);else if(field.getType()==int.class)decoded=number(encoded).intValue();else if(field.getType()==long.class)decoded=number(encoded).longValue();else decoded=encoded;
        if(Modifier.isFinal(field.getModifiers())){if(!same(scalar(read(field,target)),encoded))throw fail("FINAL_FIELD_MISMATCH "+key(field));return;}
        if(!field.trySetAccessible())throw fail("FIELD_ACCESS");field.set(target,decoded);
    }
    public static Map<String,Object> projection(Map<String,Object> saved){Map<String,Object> result=new TreeMap<>(saved);result.remove("dependencies");return result;}
    private static Entity entity(ServerWorld world,Object encoded,Map<String,Entity> historyBindings){if(encoded instanceof Map<?,?> m && Boolean.TRUE.equals(m.get("null")))return null;String uuid=(String)map(encoded).get("entityRef");Entity entity=historyBindings.get(uuid);if(entity==null)entity=world.getEntity(UUID.fromString(uuid));if(entity==null)throw fail("ENTITY_MISSING");return entity;}
    private static int historyId(ServerWorld world,Map<String,ArrowEntity> history){
        for(int offset=0;offset<1024;offset++){int candidate=Integer.MIN_VALUE+offset;if(world.getEntityById(candidate)!=null)continue;boolean used=false;for(ArrowEntity arrow:history.values())if(arrow.getEntityId()==candidate){used=true;break;}if(!used)return candidate;}throw fail("HISTORY_ID_LIMIT");
    }
    private static boolean supported(String type){return type.equals(DamageSource.class.getName()) || type.equals(EntityDamageSource.class.getName()) || type.equals(ProjectileDamageSource.class.getName());}
    private static Object value(Map<String,Object> fields,String name){return fields.entrySet().stream().filter(e->e.getKey().endsWith("#"+name)).findFirst().orElseThrow(()->fail("FIELD_MISSING "+name)).getValue();}
    private static DamageSource resolve(Object encoded,List<DamageSource> sources){if(encoded instanceof Map<?,?> m && Boolean.TRUE.equals(m.get("null")))return null;int id=number(map(encoded).get("source")).intValue();if(id<0 || id>=sources.size())throw fail("SOURCE_REF");return sources.get(id);}
    private static Number number(Object value){if(!(value instanceof Number n))throw fail("NUMBER");return n;}
    private static float floating(Object value){return Float.intBitsToFloat(Integer.parseUnsignedInt((String)map(value).get("floatBits"),16));}
    private static String nullableString(Object value){if(value instanceof Map<?,?> m && Boolean.TRUE.equals(m.get("null")))return null;if(!(value instanceof String s))throw fail("STRING");return s;}
    private static List<?> list(Object value){if(!(value instanceof List<?> list) || list.size()>256)throw fail("LIST_LIMIT");return list;}
    private static Object scalar(Object value){if(value==null || value instanceof String || value instanceof Number || value instanceof Boolean || value instanceof Entity)return encode(value);throw fail("UNSUPPORTED_FIELD "+value.getClass().getName());}
    private static boolean same(Object a,Object b){return CombatSnapshotIO.hash(Map.of("value",a)).equals(CombatSnapshotIO.hash(Map.of("value",b)));}
    private static IllegalStateException fail(String reason){return new IllegalStateException("DAMAGE_STATE_"+reason);}
}
