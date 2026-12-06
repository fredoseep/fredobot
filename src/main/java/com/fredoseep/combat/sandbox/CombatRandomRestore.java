package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;

import net.minecraft.entity.Entity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.world.World;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/** Binds constructor-owned generators; no writes to final entity/world references and no
 * consumption of the restored generators. Unknown/unbound Random slots fail explicitly. */
public final class CombatRandomRestore {
    public record Restored(Map<String,Object> report,Map<Integer,Object> bindings,Map<Integer,CombatRandomState.State> states){}
    private final CombatRuntimeGraph graph;
    private final ServerWorld world;
    private final Map<Integer,Object> bindings;
    private final Map<Integer,Random> generators=new LinkedHashMap<>();
    private final IdentityHashMap<Random,Integer> reverse=new IdentityHashMap<>();
    private final List<Object> slots=new ArrayList<>();
    private CombatRandomRestore(ServerWorld world,Map<String,Object> snapshot,Map<Integer,Object> bindings){this.world=world;graph=new CombatRuntimeGraph(world,snapshot);this.bindings=new LinkedHashMap<>(bindings);}
    public static Restored restore(ServerWorld world,Map<String,Object> snapshot,Map<Integer,Object> bindings)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");return new CombatRandomRestore(world,snapshot,bindings).run(snapshot);
    }
    public static void verifyUnconsumed(Restored restored){
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");
        for(var entry:restored.states().entrySet())if(!(restored.bindings().get(entry.getKey()) instanceof Random random) || !entry.getValue().equals(CombatRandomState.capture(random)))throw fail("BOUND_STATE_CHANGED node="+entry.getKey());
    }
    private Restored run(Map<String,Object> snapshot){
        if(!(snapshot.get("actors") instanceof List<?> actors))throw fail("ACTORS_MISSING");
        for(Object raw:actors){Map<String,Object> actor=map(raw);Entity entity=world.getEntity(UUID.fromString((String)actor.get("uuid")));if(entity==null || entity.world!=world)throw fail("ENTITY_NOT_REGISTERED");if(entity instanceof MobEntity mob && !mob.isAiDisabled())throw fail("MOB_AI_MUST_REMAIN_DISABLED");}
        bind(graph.roots.get("@worldRandom"),(Random)read(unique(World.class,Random.class),world),"@worldRandom");
        for(Object raw:actors){Map<String,Object> actor=map(raw);Entity entity=world.getEntity(UUID.fromString((String)actor.get("uuid")));Map<String,Object> fields=graph.entries(graph.roots.get(entity.getUuid().toString()));Field field=unique(Entity.class,Random.class);bind(fields.get(key(field)),(Random)read(field,entity),entity.getUuid()+"/"+key(field));}
        // Only objects already validated/bound by navigation and controller restoration.
        // Goals with an additional private RNG are not guessed from class names or positions.
        for(var entry:List.copyOf(bindings.entrySet())){if(entry.getValue() instanceof Random)continue;Map<String,Object> fields=null;
            for(Field field:fieldMap(entry.getValue()).values())if(field.getType()==Random.class){if(fields==null)fields=graph.fields(Map.of("ref",entry.getKey()));bind(fields.get(key(field)),(Random)read(field,entry.getValue()),"node"+entry.getKey()+"/"+key(field));}
        }
        for(Object raw:graph.nodes){Map<String,Object> node=map(raw);if(node.get("state") instanceof Map<?,?> issue && issue.get("unsupported") instanceof String reason && reason.startsWith("CUSTOM_RANDOM "))throw fail("CUSTOM_RANDOM_NODE_UNSUPPORTED "+node.get("id"));if(Random.class.getName().equals(node.get("type")) && !generators.containsKey(((Number)node.get("id")).intValue()))throw fail("UNBOUND_RANDOM_NODE "+node.get("id"));}
        if(generators.size()>512)throw fail("GENERATOR_LIMIT");List<Object> states=new ArrayList<>(),probes=new ArrayList<>();Map<Integer,CombatRandomState.State> savedStates=new LinkedHashMap<>();int gaussianCaches=0;
        for(var entry:generators.entrySet()){
            var state=CombatRandomState.decode((String)graph.node(Map.of("ref",entry.getKey())).get("randomState"));Random target=entry.getValue();savedStates.put(entry.getKey(),state);CombatRandomState.restore(target,state);String probe=CombatRandomState.probe(state);
            if(!state.equals(CombatRandomState.capture(target)))throw fail("RESTORED_GENERATOR_ADVANCED");if(state.gaussianCached())gaussianCaches++;
            states.add(Map.of("node",entry.getKey(),"state",state.projection()));probes.add(Map.of("node",entry.getKey(),"hash",probe));
        }
        states.sort(Comparator.comparingInt(v->((Number)map(v).get("node")).intValue()));probes.sort(Comparator.comparingInt(v->((Number)map(v).get("node")).intValue()));
        Map<String,Object> report=Map.ofEntries(Map.entry("schema","fredobot-random-report/1"),Map.entry("generatorCount",generators.size()),Map.entry("entityRandomCount",actors.size()),Map.entry("worldRandomCount",1),Map.entry("bindingSlots",List.copyOf(slots)),Map.entry("gaussianCachesRestored",gaussianCaches),Map.entry("projectionHash",CombatSnapshotIO.hash(Map.of("states",states))),Map.entry("probeHash",CombatSnapshotIO.hash(Map.of("probes",probes))),Map.entry("drawsPerProbe",128),Map.entry("seedAndGaussianVerified",true),Map.entry("referenceAliasesVerified",true),Map.entry("randomGraphCoverageVerified",true),Map.entry("sequenceProbeVerified",true),Map.entry("boundGeneratorsUnconsumed",true),Map.entry("javaDeserializationUsed",false),Map.entry("fullRandomStateRestored",false),Map.entry("aiStateRestored",false),Map.entry("restoredActorTicks",0));
        return new Restored(report,Map.copyOf(bindings),Map.copyOf(savedStates));
    }
    private void bind(Object encoded,Random target,String slot){
        int id=graph.id(encoded);if(target==null || target.getClass()!=Random.class || !Random.class.getName().equals(graph.node(encoded).get("type")))throw fail("CUSTOM_OR_MISSING_RANDOM "+slot);
        Random prior=generators.putIfAbsent(id,target);Integer other=reverse.putIfAbsent(target,id);if(prior!=null && prior!=target || other!=null && other!=id)throw fail("CONSTRUCTOR_ALIAS_MISMATCH "+slot);
        Object old=bindings.putIfAbsent(id,target);if(old!=null && old!=target)throw fail("OBJECT_BINDING_MISMATCH");slots.add(Map.of("slot",slot,"node",id));
    }
    private static IllegalStateException fail(String reason){return new IllegalStateException("RANDOM_RESTORE_"+reason);}
}
