package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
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
import net.minecraft.entity.ai.brain.Activity;
import net.minecraft.entity.ai.brain.Brain;
import net.minecraft.entity.ai.brain.Schedule;
import net.minecraft.entity.ai.brain.ScheduleRule;
import net.minecraft.entity.ai.brain.ScheduleRuleEntry;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Identifier;
import net.minecraft.util.registry.Registry;

/** Worker-only empty-profile Brain projection. Does not run sensors, tasks, codecs or actor AI.
 * Memory-driven mobs are explicitly unsupported rather than silently restored as empty brains. */
public final class CombatBrainState {
    private CombatBrainState(){}
    private static final List<String> EMPTY_MAPS=List.of("memories","sensors","tasks","requiredActivityMemories","forgettingActivityMemories");
    private static final Set<String> BRAIN_FIELDS=Set.of("memories","sensors","tasks","requiredActivityMemories","forgettingActivityMemories","coreActivities","possibleActivities","defaultActivity","activityStartTime","schedule","codecSupplier");
    private static final Set<String> CODEC_TYPES=Set.of("org.apache.commons.lang3.mutable.MutableObject","com.mojang.serialization.MapCodec$MapCodecCodec","com.mojang.serialization.MapCodec$1","com.mojang.serialization.codecs.FieldEncoder","com.mojang.serialization.codecs.FieldDecoder","net.minecraft.entity.ai.brain.Brain$1");
    private record Plan(LivingEntity actor,Brain<?> brain,Map<String,Object> fields,Map<String,Object> projection,Schedule schedule){}
    public static Map<String,Object> restore(ServerWorld world,Map<String,Object> snapshot)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");
        CombatRuntimeGraph graph=new CombatRuntimeGraph(world,snapshot);List<Plan> plans=new ArrayList<>();List<Object> expected=new ArrayList<>(),observed=new ArrayList<>();Map<Integer,Schedule> schedules=new LinkedHashMap<>();Map<Integer,ScheduleRule> rules=new LinkedHashMap<>();Map<Integer,ScheduleRuleEntry> entries=new LinkedHashMap<>();Map<Integer,Object> bindings=new HashMap<>();List<Object[]> callbacks=new ArrayList<>();int[] descriptors={0};
        // Validate all actors and build isolated schedules before writing any snapshot actor.
        for(Object raw:(List<?>)snapshot.get("actors")){
            Entity entity=world.getEntity(UUID.fromString((String)map(raw).get("uuid")));if(!(entity instanceof LivingEntity living))continue;
            if(living instanceof MobEntity mob && !mob.isAiDisabled())throw fail("MOB_AI_MUST_REMAIN_DISABLED");
            Object ref=graph.entries(graph.roots.get(living.getUuid().toString())).get(key(unique(LivingEntity.class,Brain.class)));requireType(graph,ref,Brain.class);Map<String,Object> saved=shortFields(graph,ref);if(!saved.keySet().equals(BRAIN_FIELDS))throw fail("FIELD_LAYOUT");
            Brain<?> brain=(Brain<?>)read(unique(LivingEntity.class,Brain.class),living);
            for(String name:EMPTY_MAPS)if(!graph.values(saved.get(name)).isEmpty() || !((Map<?,?>)read(brainField(name),brain)).isEmpty())throw fail("NONEMPTY_PROFILE_UNSUPPORTED "+name);
            Map<String,Object> projection=sourceProjection(graph,saved);Object scheduleRef=saved.get("schedule");Schedule schedule=cloneSchedule(graph,scheduleRef,schedules,rules,entries);
            Map<Integer,Object> codecBindings=new HashMap<>();matchCodec(graph,saved.get("codecSupplier"),read(brainField("codecSupplier"),brain),codecBindings,new IdentityHashMap<>(),descriptors,0);for(var binding:codecBindings.entrySet()){Object prior=bindings.putIfAbsent(binding.getKey(),binding.getValue());if(prior!=null && prior!=binding.getValue())throw fail("CROSS_ACTOR_CODEC_ALIAS_UNSUPPORTED");}
            callbacks.add(new Object[]{saved.get("codecSupplier"),read(brainField("codecSupplier"),brain),living.getUuid().toString()});expected.add(Map.of("uuid",living.getUuid().toString(),"state",projection));plans.add(new Plan(living,brain,saved,projection,schedule));
        }
        CombatCallbackCapture captures=new CombatCallbackCapture(world,graph,bindings);for(Object[] callback:callbacks)captures.verify(callback[0],callback[1],callback[2]+"/Brain/codecSupplier");Map<String,Object> captureReport=captures.report();if(!Boolean.TRUE.equals(captureReport.get("allCaptureSlotsVerified")))throw fail("CODEC_CAPTURE_PENDING");
        for(Plan plan:plans){
            write(brainField("schedule"),plan.brain,plan.schedule);write(brainField("defaultActivity"),plan.brain,activity(plan.fields.get("defaultActivity")));write(brainField("activityStartTime"),plan.brain,((Number)plan.fields.get("activityStartTime")).longValue());
            for(String name:List.of("coreActivities","possibleActivities")){@SuppressWarnings("unchecked") Set<Activity> set=(Set<Activity>)read(brainField(name),plan.brain);set.clear();for(Object item:graph.values(plan.fields.get(name)))set.add(activity(item));}
            observed.add(Map.of("uuid",plan.actor.getUuid().toString(),"state",nativeProjection(plan.brain)));
        }
        String hash=CombatSnapshotIO.hash(Map.of("actors",expected));if(!hash.equals(CombatSnapshotIO.hash(Map.of("actors",observed))))throw fail("PROJECTION_MISMATCH");
        return Map.ofEntries(Map.entry("schema","fredobot-brain-state/1"),Map.entry("supportedProfile","EMPTY_MEMORY_SENSOR_TASK_PROFILE"),Map.entry("livingCount",plans.size()),Map.entry("scheduleClones",schedules.size()),Map.entry("scheduleRuleClones",rules.size()),Map.entry("projectionHash",hash),Map.entry("emptyProfileVerified",true),Map.entry("activityProjectionVerified",true),Map.entry("scheduleProjectionVerified",true),Map.entry("codecCaptureProjectionVerified",true),Map.entry("callbackCaptureReport",captureReport),Map.entry("diagnosticCodecNamesExcluded",descriptors[0]),Map.entry("codecDiagnosticNamesRestored",false),Map.entry("codecSupplierSemanticsVerified",false),Map.entry("globalSchedulesModified",false),Map.entry("sourceCallbacksExecuted",0),Map.entry("snapshotCodecCalls",0),Map.entry("restoredActorTicks",0),Map.entry("fullBrainStateRestored",false),Map.entry("aiStateRestored",false));
    }
    private static Map<String,Object> sourceProjection(CombatRuntimeGraph graph,Map<String,Object> fields){
        Map<String,Object> result=new TreeMap<>();for(String name:List.of("coreActivities","possibleActivities")){List<String> activities=new ArrayList<>();for(Object item:graph.values(fields.get(name))){String id=Registry.ACTIVITY.getId(activity(item)).toString();if(activities.contains(id))throw fail("DUPLICATE_ACTIVITY");activities.add(id);}activities.sort(String::compareTo);result.put(name,activities);}
        result.put("defaultActivity",Registry.ACTIVITY.getId(activity(fields.get("defaultActivity"))).toString());if(!(fields.get("activityStartTime") instanceof Number n))throw fail("ACTIVITY_CLOCK");result.put("activityStartTime",n.longValue());result.put("schedule",sourceSchedule(graph,fields.get("schedule")));return result;
    }
    private static Object sourceSchedule(CombatRuntimeGraph graph,Object ref){
        requireType(graph,ref,Schedule.class);Map<String,Object> fields=shortFields(graph,ref);if(!fields.keySet().equals(Set.of("scheduleRules")))throw fail("SCHEDULE_FIELDS");Map<String,Object> result=new TreeMap<>();
        for(Object raw:graph.values(fields.get("scheduleRules"))){List<?> pair=(List<?>)raw;String id=Registry.ACTIVITY.getId(activity(pair.get(0))).toString();requireType(graph,pair.get(1),ScheduleRule.class);Map<String,Object> rule=shortFields(graph,pair.get(1));if(!rule.keySet().equals(Set.of("entries","prioritizedEntryIndex")))throw fail("RULE_FIELDS");List<Object> entries=new ArrayList<>();int previous=-1;
            for(Object item:graph.values(rule.get("entries"))){requireType(graph,item,ScheduleRuleEntry.class);Map<String,Object> entry=shortFields(graph,item);if(!entry.keySet().equals(Set.of("startTime","priority")))throw fail("ENTRY_FIELDS");int start=((Number)entry.get("startTime")).intValue();float priority=(float)graph.decode(entry.get("priority"),float.class);if(start<0 || start<=previous || !Float.isFinite(priority))throw fail("ENTRY_VALUE");previous=start;entries.add(Map.of("startTime",start,"priority",entry.get("priority")));}
            int index=((Number)rule.get("prioritizedEntryIndex")).intValue();if(index<0 || index>=Math.max(1,entries.size()))throw fail("RULE_CURSOR");if(result.put(id,Map.of("entries",entries,"prioritizedEntryIndex",index))!=null)throw fail("DUPLICATE_RULE");
        }return result;
    }
    private static Schedule cloneSchedule(CombatRuntimeGraph graph,Object ref,Map<Integer,Schedule> schedules,Map<Integer,ScheduleRule> rules,Map<Integer,ScheduleRuleEntry> entries)throws Exception{
        int id=graph.id(ref);if(schedules.containsKey(id))return schedules.get(id);Schedule clone=new Schedule();@SuppressWarnings("unchecked") Map<Activity,ScheduleRule> target=(Map<Activity,ScheduleRule>)read(unique(Schedule.class,Map.class),clone);
        for(Object raw:graph.values(shortFields(graph,ref).get("scheduleRules"))){List<?> pair=(List<?>)raw;int ruleId=graph.id(pair.get(1));ScheduleRule rule=rules.get(ruleId);if(rule==null){rule=new ScheduleRule();Map<String,Object> saved=shortFields(graph,pair.get(1));@SuppressWarnings("unchecked") List<ScheduleRuleEntry> list=(List<ScheduleRuleEntry>)read(unique(ScheduleRule.class,List.class),rule);for(Object item:graph.values(saved.get("entries"))){int entryId=graph.id(item);ScheduleRuleEntry entry=entries.get(entryId);if(entry==null){Map<String,Object> state=shortFields(graph,item);entry=new ScheduleRuleEntry(((Number)state.get("startTime")).intValue(),(float)graph.decode(state.get("priority"),float.class));entries.put(entryId,entry);}list.add(entry);}write(unique(ScheduleRule.class,int.class),rule,((Number)saved.get("prioritizedEntryIndex")).intValue());rules.put(ruleId,rule);}target.put(activity(pair.get(0)),rule);}
        schedules.put(id,clone);return clone;
    }
    private static Map<String,Object> nativeProjection(Brain<?> brain){
        Map<String,Object> result=new TreeMap<>();for(String name:List.of("coreActivities","possibleActivities")){List<String> ids=new ArrayList<>();for(Object item:(Set<?>)read(brainField(name),brain))ids.add(Registry.ACTIVITY.getId((Activity)item).toString());ids.sort(String::compareTo);result.put(name,ids);}result.put("defaultActivity",Registry.ACTIVITY.getId((Activity)read(brainField("defaultActivity"),brain)).toString());result.put("activityStartTime",read(brainField("activityStartTime"),brain));
        Map<String,Object> schedule=new TreeMap<>();for(var pair:((Map<?,?>)read(unique(Schedule.class,Map.class),read(brainField("schedule"),brain))).entrySet()){ScheduleRule rule=(ScheduleRule)pair.getValue();List<Object> entries=new ArrayList<>();for(Object raw:(List<?>)read(unique(ScheduleRule.class,List.class),rule)){ScheduleRuleEntry entry=(ScheduleRuleEntry)raw;entries.add(Map.of("startTime",entry.getStartTime(),"priority",encode(entry.getPriority())));}schedule.put(Registry.ACTIVITY.getId((Activity)pair.getKey()).toString(),Map.of("entries",entries,"prioritizedEntryIndex",read(unique(ScheduleRule.class,int.class),rule)));}result.put("schedule",schedule);return result;
    }
    /** Match only the known empty-profile vanilla codec object graph, preserving cycles and aliases.
     * No Supplier.get/codec encoding is called. Descriptive identity strings have no execution role. */
    private static void matchCodec(CombatRuntimeGraph graph,Object ref,Object nativeValue,Map<Integer,Object> bindings,IdentityHashMap<Object,Integer> reverse,int[] descriptors,int depth){
        if(depth>32 || bindings.size()>128)throw fail("CODEC_LIMIT");int id=graph.id(ref);Object prior=bindings.putIfAbsent(id,nativeValue);if(prior!=null){if(prior!=nativeValue)throw fail("CODEC_ALIAS");return;}Integer other=reverse.put(nativeValue,id);if(other!=null && other!=id)throw fail("CODEC_REVERSE_ALIAS");Map<String,Object> node=graph.node(ref);
        if(nativeValue instanceof Supplier<?>){if(!CombatSnapshotIO.hash(map(node.get("callbackIdentity"))).equals(CombatSnapshotIO.hash(ReadOnlyStateGraph.callbackIdentity(nativeValue))) || !"net.minecraft.entity.ai.brain.Brain$1".equals(map(node.get("callbackIdentity")).get("nestHost")))throw fail("CODEC_SUPPLIER_IDENTITY");}
        else{if(!nativeValue.getClass().getName().equals(node.get("type")))throw fail("CODEC_TYPE");if(nativeValue instanceof Map<?,?> values){if(!values.isEmpty() || !graph.values(ref).isEmpty())throw fail("CODEC_CACHE_NONEMPTY");return;}if(nativeValue instanceof List<?> values){if(!values.isEmpty() || !graph.values(ref).isEmpty())throw fail("CODEC_PROFILE_NONEMPTY");return;}if(!CODEC_TYPES.contains(nativeValue.getClass().getName()))throw fail("CODEC_CLASS_UNSUPPORTED");}
        Map<String,Object> saved=shortFields(graph,ref);Map<String,Field> actual=new TreeMap<>();for(Field field:fieldMap(nativeValue).values())if(actual.put(field.getName(),field)!=null)throw fail("CODEC_DUPLICATE_FIELD");if(!saved.keySet().equals(actual.keySet()))throw fail("CODEC_FIELDS");
        for(var entry:actual.entrySet()){Object value=read(entry.getValue(),nativeValue),encoded=saved.get(entry.getKey());if(entry.getValue().getDeclaringClass().getName().equals("com.mojang.serialization.MapCodec$1") && entry.getKey().equals("val$name")){String pattern="Field\\[memories: net\\.minecraft\\.entity\\.ai\\.brain\\.Brain\\$1@[0-9a-f]+\\]";if(!(encoded instanceof String name) || !name.matches(pattern) || !(value instanceof String name2) || !name2.matches(pattern))throw fail("CODEC_DIAGNOSTIC_NAME");descriptors[0]++;continue;}if(encoded instanceof Map<?,?> map && map.containsKey("ref"))matchCodec(graph,encoded,value,bindings,reverse,descriptors,depth+1);else if(!CombatSnapshotIO.hash(Map.of("v",encoded)).equals(CombatSnapshotIO.hash(Map.of("v",encode(value)))))throw fail("CODEC_SCALAR");}
    }
    private static Activity activity(Object encoded){Map<String,Object> leaf=map(encoded);if(!"minecraft:activity".equals(leaf.get("registry")) || !(leaf.get("id") instanceof String id))throw fail("ACTIVITY_REGISTRY");return Registry.ACTIVITY.getOrEmpty(new Identifier(id)).orElseThrow(()->fail("ACTIVITY_UNKNOWN"));}
    private static Map<String,Object> shortFields(CombatRuntimeGraph graph,Object ref){Map<String,Object> result=new TreeMap<>();for(var entry:graph.fields(ref).entrySet()){String name=entry.getKey().substring(entry.getKey().lastIndexOf('#')+1);if(result.put(name,entry.getValue())!=null)throw fail("DUPLICATE_FIELD");}return result;}
    private static void requireType(CombatRuntimeGraph graph,Object ref,Class<?> type){if(!type.getName().equals(graph.node(ref).get("type")))throw fail("OBJECT_TYPE");}
    private static Field brainField(String name){try{return Brain.class.getDeclaredField(name);}catch(NoSuchFieldException error){throw fail("NATIVE_LAYOUT");}}
    private static void write(Field field,Object target,Object value)throws Exception{if(!field.trySetAccessible())throw fail("FIELD_ACCESS");field.set(target,value);}
    private static IllegalStateException fail(String reason){return new IllegalStateException("BRAIN_STATE_"+reason);}
}
