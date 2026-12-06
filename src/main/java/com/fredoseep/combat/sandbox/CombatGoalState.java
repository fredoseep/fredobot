package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;

import net.minecraft.entity.Entity;
import net.minecraft.entity.ai.TargetPredicate;
import net.minecraft.entity.ai.pathing.EntityNavigation;
import net.minecraft.entity.ai.pathing.Path;
import net.minecraft.entity.ai.goal.Goal;
import net.minecraft.entity.ai.goal.GoalSelector;
import net.minecraft.entity.ai.goal.PrioritizedGoal;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Objects;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.Random;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Partial Goal state transfer onto constructor-created native goals. Never ticks or calls
 * Goal.start/stop/canStart, executes a callback, loads snapshot classes, or decodes Random. */
public final class CombatGoalState {
    private final ServerWorld world;
    private final CombatRuntimeGraph graph;
    private final Map<String,Object> roots;
    private final List<Object> verified=new ArrayList<>(),pending=new ArrayList<>();
    private final Set<Goal> nativeGoals=Collections.newSetFromMap(new IdentityHashMap<>());
    private int mobs,selectors,goals,scalarWrites,constants,callbacks,captureBindings,nulls,objectLinks;
    private Map<Integer,Object> objectBindings=Map.of();
    private CombatCallbackCapture callbackCapture;
    private CombatGoalState(ServerWorld world,Map<String,Object> snapshot){
        this.world=world;graph=new CombatRuntimeGraph(world,snapshot);roots=graph.roots;
    }
    public static Map<String,Object> restore(ServerWorld world,Map<String,Object> snapshot)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");return new CombatGoalState(world,snapshot).run(snapshot);
    }
    public static Map<String,Object> restore(ServerWorld world,Map<String,Object> snapshot,Map<Integer,Object> bindings)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");CombatGoalState restore=new CombatGoalState(world,snapshot);restore.objectBindings=bindings;return restore.run(snapshot);
    }
    private Map<String,Object> run(Map<String,Object> snapshot)throws Exception{
        if(!(snapshot.get("actors") instanceof List<?> actors))throw fail("ACTORS_MISSING");List<Plan> plans=new ArrayList<>();Map<Integer,Object> callbackBindings=new LinkedHashMap<>(objectBindings);
        for(Object raw:actors){Map<String,Object> actor=map(raw);Entity entity=world.getEntity(UUID.fromString((String)actor.get("uuid")));if(!(entity instanceof MobEntity mob))continue;
            if(!mob.isAiDisabled())throw fail("MOB_AI_MUST_REMAIN_DISABLED");mobs++;Map<String,Object> source=entries(roots.get(mob.getUuid().toString()));
            for(String role:List.of("@goalSelector","@targetSelector")){
                Object ref=source.get(role);String ownerField=source.entrySet().stream().filter(e->!e.getKey().startsWith("@") && e.getValue().equals(ref)).map(Map.Entry::getKey).findFirst().orElseThrow(()->fail("SELECTOR_ALIAS_MISSING"));
                Object nativeSelector=read(field(mob,ownerField),mob);if(!(nativeSelector instanceof GoalSelector selector))throw fail("SELECTOR_TYPE_MISMATCH");
                callbackBindings.put(id(ref),selector);
                Map<String,Object> fields=fields(ref);Field goalSet=unique(GoalSelector.class,Set.class);List<?> sourceGoals=values(fields.get(key(goalSet)));Map<String,PrioritizedGoal> targets=new TreeMap<>();
                for(PrioritizedGoal goal:goalSet(selector))if(targets.put(goalKey(goal),goal)!=null)throw fail("AMBIGUOUS_NATIVE_GOAL");
                if(sourceGoals.size()!=targets.size())throw fail("GOAL_LAYOUT_SIZE_MISMATCH "+role);
                Map<Integer,PrioritizedGoal> bindings=new LinkedHashMap<>();Set<String> used=new HashSet<>();
                for(Object sourceGoal:sourceGoals){Map<String,Object> wrapper=fields(sourceGoal);Object inner=wrapper.get(key(unique(PrioritizedGoal.class,Goal.class)));Map<String,Object> goalFields=fields(inner);
                    String identity=sourceGoalKey(sourceGoal,inner,goalFields);PrioritizedGoal target=targets.get(identity);
                    if(target==null || !used.add(identity))throw fail("GOAL_LAYOUT_IDENTITY_MISMATCH "+identity);
                    bindings.put(id(sourceGoal),target);callbackBindings.put(id(sourceGoal),target);callbackBindings.put(id(inner),target.getGoal());nativeGoals.add(target.getGoal());plans.add(new Plan(mob.getUuid()+"/"+role+"/"+identity,target,wrapper,target.getGoal(),goalFields,null,null));goals++;
                }
                plans.add(new Plan(mob.getUuid()+"/"+role,selector,fields,null,null,bindings,ref));selectors++;
            }
        }
        callbackCapture=new CombatCallbackCapture(world,graph,callbackBindings);
        for(Plan plan:plans){
            if(plan.inner!=null){apply(plan.target,plan.fields,plan.path+"/wrapper",0);apply(plan.inner,plan.innerFields,plan.path+"/goal",0);}
            else{apply(plan.target,plan.fields,plan.path,0);restoreControlOwners((GoalSelector)plan.target,plan.fields,plan.bindings,plan.path);}
        }
        return Map.ofEntries(Map.entry("schema","fredobot-goal-state/1"),Map.entry("mobCount",mobs),Map.entry("selectorCount",selectors),Map.entry("goalCount",goals),Map.entry("scalarFieldsWritten",scalarWrites),Map.entry("constantFieldsVerified",constants),Map.entry("nullObjectFieldsVerified",nulls),Map.entry("nativeCallbackSlotsRetained",callbacks),Map.entry("nativeCaptureBindingsChecked",captureBindings),Map.entry("nativeObjectBindingsVerified",objectLinks),Map.entry("deferredFields",List.copyOf(pending)),Map.entry("projectionHash",CombatSnapshotIO.hash(Map.of("fields",verified))),Map.entry("goalScalarProjectionVerified",true),Map.entry("selectorGoalOrderVerified",true),Map.entry("selectorControlsVerified",true),Map.entry("callbackCaptureReport",callbackCapture.report()),Map.entry("callbackSemanticsVerified",false),Map.entry("aiStateRestored",false),Map.entry("restoredActorTicks",0));
    }
    private record Plan(String path,Object target,Map<String,Object> fields,Goal inner,Map<String,Object> innerFields,Map<Integer,PrioritizedGoal> bindings,Object ref){}
    private void apply(Object target,Map<String,Object> source,String path,int depth)throws Exception{
        if(depth>4)throw fail("NESTED_FIELD_DEPTH");Map<String,Field> actual=fieldMap(target);if(!actual.keySet().equals(source.keySet()))throw fail("FIELD_LAYOUT_MISMATCH "+path);
        for(var entry:actual.entrySet()){
            Field field=entry.getValue();String slot=path+"/"+entry.getKey();Object encoded=source.get(entry.getKey()),current=read(field,target);Class<?> type=field.getType();
            if(type.isPrimitive() || type==String.class || type.isEnum() || Entity.class.isAssignableFrom(type) || type==Class.class || type==BlockPos.class || type==Vec3d.class){
                Object value=decode(encoded,type);
                if(Modifier.isFinal(field.getModifiers()) || type==Class.class){if(!equalLeaf(current,value))throw fail("FINAL_FIELD_MISMATCH "+slot);constants++;}
                else{field.set(target,value);scalarWrites++;}
                Object observed=encode(read(field,target));if(!CombatSnapshotIO.hash(Map.of("value",encoded)).equals(CombatSnapshotIO.hash(Map.of("value",observed))))throw fail("FIELD_ROUNDTRIP_MISMATCH "+slot);
                verified.add(Map.of("path",slot,"value",observed));continue;
            }
            if(EntityNavigation.class.isAssignableFrom(type) || type==Path.class || type==Random.class || CombatMotionState.isControllerType(type)){
                Object value=encoded instanceof Map<?,?> m && Boolean.TRUE.equals(m.get("null"))?null:objectBindings.get(id(encoded));
                if(value==null && !(encoded instanceof Map<?,?> m && Boolean.TRUE.equals(m.get("null"))) || value!=null && !type.isInstance(value))throw fail("NATIVE_OBJECT_BINDING_MISSING "+slot);
                if(Modifier.isFinal(field.getModifiers())){if(current!=value)throw fail("NATIVE_OBJECT_FINAL_ALIAS_MISMATCH "+slot);}else field.set(target,value);
                if(read(field,target)!=value)throw fail("NATIVE_OBJECT_ALIAS_MISMATCH "+slot);objectLinks++;verified.add(Map.of("path",slot,"value",encoded));continue;
            }
            if(current==null && encoded instanceof Map<?,?> m && Boolean.TRUE.equals(m.get("null"))){verified.add(Map.of("path",slot,"value",Map.of("null",true)));nulls++;continue;}
            if(World.class.isAssignableFrom(type) || MinecraftServer.class.isAssignableFrom(type)){
                String binding=World.class.isAssignableFrom(type)?"WORLD":"SERVER";Object expected=binding.equals("WORLD")?world:world.getServer();if(current!=expected || !(encoded instanceof Map<?,?> m) || !binding.equals(m.get("external")))throw fail("EXTERNAL_BINDING_MISMATCH "+slot);captureBindings++;verified.add(Map.of("path",slot,"binding",binding));continue;
            }
            if(type==Class[].class && current instanceof Class<?>[] array){List<String> names=new ArrayList<>();for(Object raw:values(encoded))names.add((String)map(raw).get("classRef"));if(!names.equals(List.of(array).stream().map(Class::getName).toList()))throw fail("CLASS_ARRAY_TEMPLATE_MISMATCH "+slot);constants++;verified.add(Map.of("path",slot,"classes",names));continue;}
            if(type==EnumSet.class){
                List<?> sourceValues=values(encoded);EnumSet<Goal.Control> restored=EnumSet.noneOf(Goal.Control.class);
                for(Object raw:sourceValues){Map<String,Object> value=map(raw);if(!Goal.Control.class.getName().equals(value.get("enum")))throw fail("CONTROL_ENUM_TYPE");restored.add(Goal.Control.valueOf((String)value.get("name")));}
                if(!(current instanceof EnumSet<?> set))throw fail("CONTROL_SET_MISSING");@SuppressWarnings("unchecked") EnumSet<Goal.Control> controls=(EnumSet<Goal.Control>)set;controls.clear();controls.addAll(restored);
                if(!controls.equals(restored))throw fail("CONTROL_SET_MISMATCH");verified.add(Map.of("path",slot,"controls",controls.stream().map(Enum::name).sorted().toList()));continue;
            }
            if(current instanceof TargetPredicate){if(!node(encoded).get("type").equals(current.getClass().getName()))throw fail("TARGET_PREDICATE_TYPE");apply(current,fields(encoded),slot,depth+1);continue;}
            if(isCallback(current)){
                callbacks++;checkCaptures(current,new IdentityHashMap<>(),0,slot);callbackCapture.verify(encoded,current,slot);defer(slot,"NATIVE_CALLBACK_RETAINED_SEMANTICS_UNVERIFIED");continue;
            }
            // These structures are transferred separately by their native identity mapping.
            if(target instanceof GoalSelector && (type==Set.class || type==Map.class) || target instanceof PrioritizedGoal && type==Goal.class)continue;
            defer(slot,"OBJECT_STATE_NOT_RESTORED "+type.getName());
        }
    }
    private void restoreControlOwners(GoalSelector selector,Map<String,Object> source,Map<Integer,PrioritizedGoal> bindings,String path)throws Exception{
        Set<PrioritizedGoal> order=goalSet(selector);order.clear();order.addAll(bindings.values());List<PrioritizedGoal> observedOrder=new ArrayList<>(order),expectedOrder=new ArrayList<>(bindings.values());
        if(observedOrder.size()!=expectedOrder.size())throw fail("GOAL_ORDER_SIZE");for(int i=0;i<observedOrder.size();i++)if(observedOrder.get(i)!=expectedOrder.get(i))throw fail("GOAL_ORDER_MISMATCH");
        verified.add(Map.of("path",path+"/goalOrder","goals",observedOrder.stream().map(CombatGoalState::goalKey).toList()));
        Field field=unique(GoalSelector.class,Map.class);Map<Goal.Control,PrioritizedGoal> restored=new LinkedHashMap<>();
        for(Object raw:values(source.get(key(field)))){if(!(raw instanceof List<?> pair) || pair.size()!=2)throw fail("CONTROL_OWNER_ENTRY");Map<String,Object> control=map(pair.get(0));if(!Goal.Control.class.getName().equals(control.get("enum")))throw fail("CONTROL_OWNER_TYPE");PrioritizedGoal owner=bindings.get(id(pair.get(1)));if(owner==null)throw fail("CONTROL_OWNER_OUTSIDE_SELECTOR");restored.put(Goal.Control.valueOf((String)control.get("name")),owner);}
        @SuppressWarnings("unchecked") Map<Goal.Control,PrioritizedGoal> owners=(Map<Goal.Control,PrioritizedGoal>)read(field,selector);owners.clear();owners.putAll(restored);
        for(var entry:restored.entrySet())if(owners.get(entry.getKey())!=entry.getValue())throw fail("CONTROL_OWNER_MISMATCH");
        verified.add(Map.of("path",path+"/controlOwners","owners",restored.entrySet().stream().map(e->e.getKey().name()+"="+goalKey(e.getValue())).sorted().toList()));
    }
    private void checkCaptures(Object object,IdentityHashMap<Object,Boolean> seen,int depth,String path)throws Exception{
        if(object==null || seen.put(object,true)!=null)return;if(depth>8){defer(path,"CALLBACK_CAPTURE_DEPTH");return;}
        if(object instanceof Entity entity){if(entity.world!=world || world.getEntity(entity.getUuid())!=entity)throw fail("CALLBACK_ENTITY_OUTSIDE_SHADOW");captureBindings++;return;}
        if(object instanceof World bound){if(bound!=world)throw fail("CALLBACK_WORLD_MISMATCH");captureBindings++;return;}
        if(object instanceof MinecraftServer server){if(server!=world.getServer())throw fail("CALLBACK_SERVER_MISMATCH");captureBindings++;return;}
        if(object instanceof Goal goal){if(!nativeGoals.contains(goal))throw fail("CALLBACK_GOAL_OUTSIDE_LAYOUT");captureBindings++;return;}
        if(isCallback(object)){
            if(object.getClass().getName().startsWith("java.")){
                ReadOnlyPredicateComposition.Description composition=ReadOnlyPredicateComposition.describe(object);
                if(composition==null || !composition.readable()){defer(path,"OPAQUE_JDK_CALLBACK");return;}
                for(Object operand:composition.operands())checkCaptures(operand,seen,depth+1,path+"/"+composition.operation());return;
            }
            for(Field field:fieldMap(object).values())checkCaptures(read(field,object),seen,depth+1,path+"/capture");return;
        }
        if(object instanceof String || object instanceof Number || object instanceof Boolean || object instanceof Enum<?> || object instanceof Class<?>)return;
        defer(path,"CALLBACK_CAPTURE_OBJECT_UNVERIFIED "+object.getClass().getName());
    }
    private String sourceGoalKey(Object wrapper,Object inner,Map<String,Object> fields){
        Object priority=fields(wrapper).get(key(unique(PrioritizedGoal.class,int.class)));Map<String,String> classes=new TreeMap<>();for(var entry:fields.entrySet())if(entry.getValue() instanceof Map<?,?> m && m.get("classRef") instanceof String name)classes.put(entry.getKey(),name);
        return node(inner).get("type")+"|"+priority+"|"+classes;
    }
    private static String goalKey(PrioritizedGoal wrapper){
        Map<String,String> classes=new TreeMap<>();for(var entry:fieldMap(wrapper.getGoal()).entrySet())if(entry.getValue().getType()==Class.class){Object value=read(entry.getValue(),wrapper.getGoal());if(value instanceof Class<?> type)classes.put(entry.getKey(),type.getName());}
        return wrapper.getGoal().getClass().getName()+"|"+wrapper.getPriority()+"|"+classes;
    }
    private Object decode(Object value,Class<?> type){return graph.decode(value,type);}
    private static boolean equalLeaf(Object actual,Object value){if(actual instanceof Class<?> type)return type.getName().equals(value);if(actual instanceof Entity || value instanceof Entity)return actual==value;return Objects.equals(actual,value);}
    private Map<String,Object> node(Object value){return graph.node(value);}
    private int id(Object value){return graph.id(value);}
    private List<?> values(Object value){return graph.values(value);}
    private Map<String,Object> entries(Object value){return graph.entries(value);}
    private Map<String,Object> fields(Object value){return graph.fields(value);}
    @SuppressWarnings("unchecked")private static Set<PrioritizedGoal> goalSet(GoalSelector selector){return (Set<PrioritizedGoal>)read(unique(GoalSelector.class,Set.class),selector);}
    private static boolean isCallback(Object value){return value instanceof Supplier<?> || value instanceof Predicate<?> || value instanceof Consumer<?> || value!=null && value.getClass().isSynthetic();}
    private void defer(String path,String reason){if(pending.size()>=256)throw fail("DEFERRED_FIELD_LIMIT");pending.add(Map.of("path",path,"reason",reason));}
    private static IllegalStateException fail(String reason){return new IllegalStateException("GOAL_STATE_"+reason);}
}
