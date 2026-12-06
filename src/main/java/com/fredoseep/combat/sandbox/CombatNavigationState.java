package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ai.pathing.EntityNavigation;
import net.minecraft.entity.ai.pathing.Path;
import net.minecraft.entity.ai.pathing.PathNode;
import net.minecraft.entity.ai.pathing.TargetPathNode;
import net.minecraft.entity.ai.pathing.PathNodeType;
import net.minecraft.entity.ai.pathing.PathNodeMaker;
import net.minecraft.entity.ai.pathing.PathNodeNavigator;
import net.minecraft.entity.ai.pathing.PathMinHeap;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3i;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.math.Box;
import net.minecraft.world.World;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.Objects;
import java.util.UUID;

/** Whitelisted navigation/path projection transfer. No path search, navigation tick or
 * movement setter. Absolute timestamps are retained and interpreted by the source-epoch virtual clock; full cache implementation state is not cloned. */
public final class CombatNavigationState {
    public record Restored(Map<String,Object> report,Map<Integer,Object> bindings){}
    private final CombatRuntimeGraph graph;
    private final ServerWorld world;
    private final Map<Integer,Object> bound=new LinkedHashMap<>();
    private final IdentityHashMap<Object,Integer> reverse=new IdentityHashMap<>();
    private final Set<Integer> working=new HashSet<>(),done=new HashSet<>();
    private final List<Object> verified=new ArrayList<>(),deferred=new ArrayList<>();
    private int navigationCount,nodeMakers,pathfinders,paths,pathNodes,scalars,maps,arrays,links;
    private static final int[] PROBE={1234567,765432,2345678};
    private static final List<Field> NODE_COORDS=coordinateFields(new PathNode(PROBE[0],PROBE[1],PROBE[2]));
    private static final List<Field> VECTOR_COORDS=coordinateFields(new Vec3i(PROBE[0],PROBE[1],PROBE[2]));
    private CombatNavigationState(ServerWorld world,Map<String,Object> snapshot){this.world=world;graph=new CombatRuntimeGraph(world,snapshot);}
    public static Restored restore(ServerWorld world,Map<String,Object> snapshot,CombatSimulationClock clock)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");if(clock==null)throw fail("CLOCK_REQUIRED");clock.requireOrigin(CombatSimulationClock.capturedOrigin(snapshot));return new CombatNavigationState(world,snapshot).run(snapshot);
    }
    private Restored run(Map<String,Object> snapshot)throws Exception{
        if(!(snapshot.get("actors") instanceof List<?> actors))throw fail("ACTORS_MISSING");List<Object> roots=new ArrayList<>();
        // Bind fixed constructor objects first, including the fixed successor array. This avoids
        // splitting aliases when a path/debug array also references pathfinder scratch objects.
        for(Object raw:actors){Map<String,Object> actor=map(raw);Entity entity=world.getEntity(UUID.fromString((String)actor.get("uuid")));if(!(entity instanceof MobEntity mob))continue;
            if(!mob.isAiDisabled())throw fail("MOB_AI_MUST_REMAIN_DISABLED");Map<String,Object> fields=graph.entries(graph.roots.get(mob.getUuid().toString()));
            Object ref=fields.get(key(unique(MobEntity.class,EntityNavigation.class)));EntityNavigation navigation=mob.getNavigation();bind(ref,navigation);roots.add(ref);navigationCount++;
            Map<String,Object> nav=graph.fields(ref);Object makerRef=nav.get(key(unique(EntityNavigation.class,PathNodeMaker.class)));bind(makerRef,navigation.getNodeMaker());nodeMakers++;
            Field finderField=unique(EntityNavigation.class,PathNodeNavigator.class);Object finderRef=nav.get(key(finderField));Object finder=read(finderField,navigation);bind(finderRef,finder);pathfinders++;
            Map<String,Object> finderFields=graph.fields(finderRef);Field heap=unique(PathNodeNavigator.class,PathMinHeap.class);bind(finderFields.get(key(heap)),read(heap,finder));
            seedFixed(makerRef,navigation.getNodeMaker());seedFixed(finderRef,finder);
        }
        for(Object root:roots)materialize(root,EntityNavigation.class,null,0);
        // A Goal may retain a different/stale Path even when navigation.currentPath is null.
        for(Object raw:graph.nodes){Map<String,Object> node=map(raw);if(Path.class.getName().equals(node.get("type")))materialize(Map.of("ref",node.get("id")),Path.class,null,0);}
        Map<String,Object> report=Map.ofEntries(Map.entry("schema","fredobot-navigation-state/1"),Map.entry("navigationCount",navigationCount),Map.entry("nodeMakerBindings",nodeMakers),Map.entry("pathfinderBindings",pathfinders),Map.entry("pathObjectsRestored",paths),Map.entry("pathNodesRestored",pathNodes),Map.entry("scalarFieldsWritten",scalars),Map.entry("cacheMapsRestored",maps),Map.entry("nodeArraysRestored",arrays),Map.entry("referenceFieldsVerified",links),Map.entry("projectionHash",CombatSnapshotIO.hash(Map.of("fields",verified))),Map.entry("navigationScalarProjectionVerified",true),Map.entry("pathProjectionVerified",true),Map.entry("referenceAliasesVerified",true),Map.entry("searchCacheProjectionVerified",deferred.isEmpty()),Map.entry("deferredFields",List.copyOf(deferred)),Map.entry("clockRebased",true),Map.entry("clockPolicy","SOURCE_EPOCH_VIRTUAL_TICKS"),Map.entry("fullPathfinderRuntimeRestored",false),Map.entry("aiStateRestored",false),Map.entry("restoredActorTicks",0));
        return new Restored(report,Map.copyOf(bound));
    }
    private void seedFixed(Object ref,Object target){
        Map<String,Object> source=graph.fields(ref);
        for(Field field:fieldMap(target).values())if(Modifier.isFinal(field.getModifiers()) && (Map.class.isAssignableFrom(field.getType()) || field.getType()==PathNode[].class)){
            Object encoded=source.get(key(field)),value=read(field,target);if(value!=null && !isNull(encoded))bind(encoded,value);
        }
    }
    private void bind(Object ref,Object target){
        int id=graph.id(ref);Object prior=bound.putIfAbsent(id,target);if(prior!=null && prior!=target)throw fail("SOURCE_ALIAS_TEMPLATE_MISMATCH");Integer other=reverse.putIfAbsent(target,id);if(other!=null && other!=id)throw fail("NATIVE_ALIAS_TEMPLATE_MISMATCH");
    }
    private Object materialize(Object encoded,Class<?> expected,Object current,int depth)throws Exception{
        if(depth>128)throw fail("OBJECT_DEPTH_LIMIT");if(isNull(encoded))return null;
        if(!(encoded instanceof Map<?,?> descriptor) || !descriptor.containsKey("ref")){
            if(expected==Vec3i.class && descriptorIs(encoded,"blockPos"))return graph.decode(encoded,BlockPos.class);
            return graph.decode(encoded,expected);
        }
        int id=graph.id(encoded);Object target=bound.get(id);
        if(target==null){target=allocate(encoded,expected,current,depth+1);bind(encoded,target);}
        if(expected!=Object.class && !expected.isInstance(target))throw fail("REFERENCE_TYPE_MISMATCH");
        if(done.contains(id) || !working.add(id))return target;
        try{
            if(target instanceof Map<?,?> value)populateMap(encoded,value,depth+1);
            else if(target instanceof List<?> value)populateList(encoded,value,depth+1);
            else if(target instanceof Set<?> value)populateSet(encoded,value,depth+1);
            else if(target.getClass().isArray())populateArray(encoded,target,depth+1);
            else applyObject(encoded,target,depth+1);
            done.add(id);
        }finally{working.remove(id);}
        return target;
    }
    private Object allocate(Object ref,Class<?> expected,Object current,int depth)throws Exception{
        Map<String,Object> node=graph.node(ref);String type=(String)node.get("type");
        if(type.equals(PathNode.class.getName()) || type.equals(TargetPathNode.class.getName())){
            Map<String,Object> fields=graph.fields(ref);int x=integer(fields.get(key(NODE_COORDS.get(0)))),y=integer(fields.get(key(NODE_COORDS.get(1)))),z=integer(fields.get(key(NODE_COORDS.get(2))));pathNodes++;
            return type.equals(PathNode.class.getName())?new PathNode(x,y,z):new TargetPathNode(x,y,z);
        }
        if(type.equals(Vec3i.class.getName())){Map<String,Object> fields=graph.fields(ref);return new Vec3i(integer(fields.get(key(VECTOR_COORDS.get(0)))),integer(fields.get(key(VECTOR_COORDS.get(1)))),integer(fields.get(key(VECTOR_COORDS.get(2)))));}
        if(type.equals(Path.class.getName())){
            Map<String,Object> fields=graph.fields(ref);@SuppressWarnings("unchecked") List<PathNode> nodes=(List<PathNode>)materialize(fields.get(key(unique(Path.class,List.class))),List.class,null,depth+1);
            BlockPos target=(BlockPos)graph.decode(fields.get(key(unique(Path.class,BlockPos.class))),BlockPos.class);boolean reaches=(Boolean)graph.decode(fields.get(key(unique(Path.class,boolean.class))),boolean.class);paths++;return new Path(nodes,target,reaches);
        }
        if(expected.isArray() && (type.equals(PathNode[].class.getName()) || type.equals(TargetPathNode[].class.getName()))){int length=graph.values(ref).size();arrays++;return type.equals(PathNode[].class.getName())?new PathNode[length]:new TargetPathNode[length];}
        if(Map.class.isAssignableFrom(expected)){if(current instanceof Map<?,?>)return current;return new LinkedHashMap<>();}
        if(List.class.isAssignableFrom(expected))return new ArrayList<>();if(Set.class.isAssignableFrom(expected))return new LinkedHashSet<>();
        throw fail("OBJECT_FACTORY_NOT_ALLOWED "+type);
    }
    private void applyObject(Object ref,Object target,int depth)throws Exception{
        if(!target.getClass().getName().equals(graph.node(ref).get("type")))throw fail("OBJECT_TYPE_MISMATCH");Map<String,Object> source=graph.fields(ref);Map<String,Field> fields=fieldMap(target);
        if(!source.keySet().equals(fields.keySet()))throw fail("FIELD_LAYOUT_MISMATCH");
        for(var entry:fields.entrySet()){
            Field field=entry.getValue();Class<?> type=field.getType();Object value=source.get(entry.getKey()),current=read(field,target),restored;
            if(World.class.isAssignableFrom(type)){
                if(current!=world || !descriptorIs(value,"external") || !"WORLD".equals(map(value).get("external")))throw fail("WORLD_BINDING_MISMATCH");verified.add(row(ref,field,value));links++;continue;
            }
            if(!known(type) && !isNull(value)){
                if(deferred.size()>=128)throw fail("DEFERRED_LIMIT");deferred.add(Map.of("node",graph.id(ref),"field",entry.getKey(),"reason","OBJECT_NOT_RESTORED "+type.getName()));continue;
            }
            restored=materialize(value,type,current,depth+1);
            if(Modifier.isFinal(field.getModifiers())){
                boolean equal=value instanceof Map<?,?> m && m.containsKey("ref")?current==restored:Objects.equals(current,restored);
                if(!equal)throw fail("FINAL_FIELD_MISMATCH "+entry.getKey());
            }else{field.set(target,restored);if(type.isPrimitive() || type.isEnum() || type==String.class)scalars++;}
            Object observed=encoded(read(field,target));if(!same(value,observed))throw fail("FIELD_ROUNDTRIP_MISMATCH "+entry.getKey());verified.add(row(ref,field,observed));if(value instanceof Map<?,?> m && m.containsKey("ref"))links++;
        }
    }
    private static boolean known(Class<?> type){return type.isPrimitive() || type==String.class || type.isEnum() || Entity.class.isAssignableFrom(type) || type==BlockPos.class || type==Vec3d.class || type==Vec3i.class || type==Box.class || type==Path.class || PathNode.class.isAssignableFrom(type) || type==PathNodeMaker.class || type==PathNodeNavigator.class || type==PathMinHeap.class || Map.class.isAssignableFrom(type) || List.class.isAssignableFrom(type) || Set.class.isAssignableFrom(type) || type==PathNode[].class;}
    @SuppressWarnings("unchecked")private void populateMap(Object ref,Map<?,?> raw,int depth)throws Exception{
        Map<Object,Object> map=(Map<Object,Object>)raw;map.clear();List<?> entries=graph.values(ref);
        for(Object entry:entries){if(!(entry instanceof List<?> pair) || pair.size()!=2)throw fail("CACHE_MAP_ENTRY");Object key=atom(pair.get(0),depth+1),value=atom(pair.get(1),depth+1);if(raw instanceof Int2ObjectMap<?>){if(!(key instanceof Number number) || number.longValue()!=number.intValue())throw fail("INT_CACHE_KEY");key=number.intValue();}else if(raw instanceof Long2ObjectMap<?>){if(!(key instanceof Number number))throw fail("LONG_CACHE_KEY");key=number.longValue();}if(map.containsKey(key))throw fail("DUPLICATE_CACHE_KEY");map.put(key,value);if(!same(pair.get(1),encoded(map.get(key))))throw fail("CACHE_MAP_VALUE_MISMATCH");}
        if(map.size()!=entries.size())throw fail("CACHE_MAP_SIZE_MISMATCH");maps++;verified.add(Map.of("node",graph.id(ref),"entries",entries));
    }
    @SuppressWarnings("unchecked")private void populateList(Object ref,List<?> raw,int depth)throws Exception{List<Object> list=(List<Object>)raw;list.clear();List<?> entries=graph.values(ref);for(Object entry:entries)list.add(atom(entry,depth+1));for(int i=0;i<entries.size();i++)if(!same(entries.get(i),encoded(list.get(i))))throw fail("LIST_VALUE_MISMATCH");verified.add(Map.of("node",graph.id(ref),"entries",entries));}
    @SuppressWarnings("unchecked")private void populateSet(Object ref,Set<?> raw,int depth)throws Exception{Set<Object> set=(Set<Object>)raw;set.clear();List<?> entries=graph.values(ref);for(Object entry:entries)set.add(atom(entry,depth+1));if(set.size()!=entries.size())throw fail("SET_SIZE_MISMATCH");int i=0;for(Object value:set)if(!same(entries.get(i++),encoded(value)))throw fail("SET_ORDER_MISMATCH");verified.add(Map.of("node",graph.id(ref),"entries",entries));}
    private void populateArray(Object ref,Object array,int depth)throws Exception{List<?> entries=graph.values(ref);if(entries.size()!=Array.getLength(array))throw fail("FIXED_ARRAY_LENGTH");for(int i=0;i<entries.size();i++)Array.set(array,i,materialize(entries.get(i),PathNode.class,null,depth+1));for(int i=0;i<entries.size();i++)if(!same(entries.get(i),encoded(Array.get(array,i))))throw fail("ARRAY_VALUE_MISMATCH");verified.add(Map.of("node",graph.id(ref),"entries",entries));}
    private Object atom(Object value,int depth)throws Exception{
        if(value instanceof Map<?,?> m){
            if(m.containsKey("ref"))return materialize(value,Object.class,null,depth+1);if(isNull(value))return null;
            if(m.containsKey("enum")){if(!PathNodeType.class.getName().equals(m.get("enum")))throw fail("CACHE_ENUM_TYPE");return graph.decode(value,PathNodeType.class);}
            if(m.containsKey("box"))return graph.decode(value,Box.class);if(m.containsKey("blockPos"))return graph.decode(value,BlockPos.class);if(m.containsKey("vec3"))return graph.decode(value,Vec3d.class);
            if(m.containsKey("floatBits"))return graph.decode(value,float.class);if(m.containsKey("doubleBits"))return graph.decode(value,double.class);if(m.containsKey("entityRef"))return graph.decode(value,Entity.class);
            throw fail("CACHE_VALUE_NOT_ALLOWED");
        }
        if(value instanceof Number || value instanceof String || value instanceof Boolean)return value;throw fail("CACHE_SCALAR_NOT_ALLOWED");
    }
    private Object encoded(Object value){Integer id=reverse.get(value);if(id!=null)return Map.of("ref",id);if(value instanceof Entity entity && (entity.world!=world || world.getEntity(entity.getUuid())!=entity))throw fail("ENTITY_OUTSIDE_SHADOW");return encode(value);}
    private static boolean same(Object expected,Object actual){return CombatSnapshotIO.hash(Map.of("value",expected)).equals(CombatSnapshotIO.hash(Map.of("value",actual)));}
    private Map<String,Object> row(Object ref,Field field,Object value){return Map.of("node",graph.id(ref),"field",key(field),"value",value);}
    private static boolean isNull(Object value){return value instanceof Map<?,?> m && Boolean.TRUE.equals(m.get("null"));}
    private static boolean descriptorIs(Object value,String key){return value instanceof Map<?,?> m && m.containsKey(key);}
    private static int integer(Object value){if(!(value instanceof Number n) || n.doubleValue()!=n.intValue())throw fail("INTEGER_REQUIRED");return n.intValue();}
    private static List<Field> coordinateFields(Object probe){List<Field> result=new ArrayList<>();for(int value:PROBE){List<Field> matches=fieldMap(probe).values().stream().filter(f->f.getType()==int.class && Objects.equals(read(f,probe),value)).toList();if(matches.size()!=1)throw fail("COORDINATE_LAYOUT");result.add(matches.get(0));}return List.copyOf(result);}
    private static IllegalStateException fail(String reason){return new IllegalStateException("NAVIGATION_STATE_"+reason);}
}
