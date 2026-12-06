package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import net.minecraft.entity.Entity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.entity.mob.SkeletonEntity;
import net.minecraft.entity.ai.goal.GoalSelector;
import net.minecraft.entity.ai.goal.PrioritizedGoal;
import net.minecraft.entity.ai.pathing.EntityNavigation;
import net.minecraft.entity.ai.pathing.Path;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.level.ServerWorldProperties;

/** An exploratory native entity tick, not source-world replay equivalence. Only worker-owned
 * skeletons tick, in an explicit order. Other actors are collision/target fixtures, not ticked.
 * Newly emitted arrows are counted by type/owner only; their random initial motion is not
 * asserted equivalent. Unknown terrain and unsupported spawn types remain hard boundaries. */
public final class CombatNativeTickTrial {
    private CombatNativeTickTrial(){}
    public static Map<String,Object> run(ServerWorld world,Map<String,Object> snapshot,CombatSimulationClock clock,List<Entity> actors)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");
        clock.requireOrigin(CombatSimulationClock.capturedOrigin(snapshot));
        List<Entity> sorted=actors.stream().sorted(Comparator.comparing(e->e.getUuid().toString())).toList();List<MobEntity> eligible=new ArrayList<>();Set<UUID> originals=new HashSet<>();
        for(Entity entity:sorted){if(entity.world!=world || world.getEntity(entity.getUuid())!=entity || entity.removed)throw fail("ACTOR_NOT_OWNED_REGISTERED_LIVE");originals.add(entity.getUuid());if(entity instanceof MobEntity mob && !mob.isAiDisabled())throw fail("PRE_TRIAL_AI_MUST_BE_DISABLED");}
        for(Object raw:(List<?>)snapshot.get("actors")){Map<String,Object> actor=map(raw),base=map(actor.get("base"));Entity entity=world.getEntity(UUID.fromString((String)actor.get("uuid")));if(entity instanceof MobEntity mob){if(mob.getClass()!=SkeletonEntity.class)throw fail("ONLY_SKELETON_SUPPORTED");if(!Boolean.TRUE.equals(base.get("sourceAiDisabled")))eligible.add(mob);}}
        eligible.sort(Comparator.comparing(e->e.getUuid().toString()));if(eligible.size()>16)throw fail("ACTOR_LIMIT");
        Set<Long> ownedTickets=new LinkedHashSet<>();String rngBeforeReadiness=rngHash(world,sorted);
        List<Object> steps=new ArrayList<>();long worldBefore=world.getTime(),dayBefore=world.getTimeOfDay();int ticked=0;
        try{
            List<Object> requiredChunks=prepareTickingChunks(world,eligible,ownedTickets);clock.requireOrigin(CombatSimulationClock.capturedOrigin(snapshot));
            String rngBefore=rngHash(world,sorted);if(!rngBefore.equals(rngBeforeReadiness))throw fail("CHUNK_READINESS_CONSUMED_RNG");List<Object> before=projection(world,sorted);
            // Advance the adapter and time property only: no ServerWorld tick, scheduled tick,
            // daylight/weather update, projectile tick, or ServerPlayer tick is implied here.
            clock.advanceTicks(1);((ServerWorldProperties)world.getLevelProperties()).setTime(Math.addExact(worldBefore,1));
            try(CombatSimulationClock.Scope ignored=clock.enter()){
                for(MobEntity mob:eligible){if(!mob.updateNeeded || !world.getChunkManager().shouldTickEntity(mob))throw fail("ENTITY_NOT_TICK_READY "+readiness(world,mob));int age=mob.age;Object navBefore=read(navTickField(),mob.getNavigation());mob.setAiDisabled(false);
                    try{world.tickEntity(mob);}catch(Exception error){throw new IllegalStateException("NATIVE_TICK_TRIAL_ENTITY_FAILED uuid="+mob.getUuid()+" age="+age+" position="+mob.getBlockPos().toShortString()+" cause="+error,error);}finally{mob.setAiDisabled(true);}
                    if(mob.age!=age+1)throw fail("ENTITY_AGE_DID_NOT_ADVANCE_ONCE before="+age+" after="+mob.age+" "+readiness(world,mob));Object navAfter=read(navTickField(),mob.getNavigation());if(((Number)navAfter).longValue()!=((Number)navBefore).longValue()+1)throw fail("NATIVE_NAVIGATION_TICK_DID_NOT_RUN");
                    steps.add(Map.of("uuid",mob.getUuid().toString(),"ageBefore",age,"ageAfter",mob.age,"navigationTickBefore",navBefore,"navigationTickAfter",navAfter));ticked++;
                }
            }
            List<Entity> spawned=new ArrayList<>();for(Entity entity:world.iterateEntities())if(!originals.contains(entity.getUuid()))spawned.add(entity);
            List<Object> emissions=new ArrayList<>();for(Entity entity:spawned){if(entity.getClass()!=ArrowEntity.class)throw fail("SPAWN_TYPE_UNSUPPORTED "+entity.getClass().getName());Map<String,Object> base=CombatActorBase.capture(entity);if(!(base.get("owner") instanceof String owner) || !originals.contains(UUID.fromString(owner)))throw fail("SPAWN_OWNER_OUTSIDE_SNAPSHOT");emissions.add(Map.of("type",base.get("type"),"owner",owner));}emissions.sort(Comparator.comparing(v->(String)map(v).get("owner")));

            for(Entity entity:sorted)if(entity.removed || world.getEntity(entity.getUuid())!=entity)throw fail("ACTOR_REMOVED_DURING_TRIAL");
            List<Object> after=projection(world,sorted);String rngAfter=rngHash(world,sorted);String beforeHash=CombatSnapshotIO.hash(Map.of("actors",before)),afterHash=CombatSnapshotIO.hash(Map.of("actors",after));
            return Map.ofEntries(Map.entry("schema","fredobot-native-tick-trial/1"),Map.entry("scope","SKELETON_ONE_TICK_STATIC_OTHER_ACTORS"),Map.entry("trialCompleted",true),Map.entry("chunkReadinessVerified",true),Map.entry("readyMobCount",eligible.size()),Map.entry("requiredTickingChunks",requiredChunks),Map.entry("temporaryChunkTickets",ownedTickets.size()),Map.entry("temporaryChunkTicketsReleased",true),Map.entry("readinessRngUnchanged",true),Map.entry("readinessWorldTicks",0),Map.entry("readinessEntityTicks",0),Map.entry("entityTickOrder","UUID_ASCENDING"),Map.entry("eligibleMobCount",eligible.size()),Map.entry("mobEntityTicks",ticked),Map.entry("playerEntityTicks",0),Map.entry("projectileEntityTicks",0),Map.entry("serverWorldTicks",0),Map.entry("virtualTicksAdvanced",clock.ticks()),Map.entry("worldTimeBefore",worldBefore),Map.entry("worldTimeAfter",world.getTime()),Map.entry("dayTimeUnchanged",world.getTimeOfDay()==dayBefore),Map.entry("steps",steps),Map.entry("beforeActors",before),Map.entry("afterActors",after),Map.entry("beforeProjectionHash",beforeHash),Map.entry("afterProjectionHash",afterHash),Map.entry("rngBeforeHash",rngBefore),Map.entry("rngAfterHash",rngAfter),Map.entry("rngChanged",!rngBefore.equals(rngAfter)),Map.entry("spawnedEntities",spawned.size()),Map.entry("emissions",emissions),Map.entry("spawnedArrowFullStateVerified",false),Map.entry("spawnedArrowPhysicsTicks",0),Map.entry("allMobAiDisabledAfterTrial",sorted.stream().filter(MobEntity.class::isInstance).allMatch(e->((MobEntity)e).isAiDisabled())),Map.entry("sourceEntityTicks",0),Map.entry("sourceCallbacksExecuted",0),Map.entry("sourceNextTickCompared",false),Map.entry("fullWorldTickReplayed",false),Map.entry("nativeReplayReady",false));
        }finally{
            for(MobEntity mob:eligible)mob.setAiDisabled(true);
            // Includes side effects of a partially failed tick; never leave spawned children in
            // the entity indices. Source actors remain owned by CombatActorIndex for cleanup.
            try{List<Entity> spawned=new ArrayList<>();for(Entity entity:world.iterateEntities())if(!originals.contains(entity.getUuid()))spawned.add(entity);for(Entity entity:spawned)world.removeEntity(entity);}finally{for(long packed:ownedTickets){ChunkPos chunk=new ChunkPos(packed);world.setChunkForced(chunk.x,chunk.z,false);if(world.getForcedChunks().contains(packed))throw fail("TEMPORARY_CHUNK_TICKET_RELEASE_FAILED "+chunk.x+","+chunk.z);}}
        }
    }
    /** Loaded block sections do not imply ENTITY_TICKING tickets. Prepare each actual mob
     * chunk, without advancing world/entity time or taking ownership of pre-existing tickets. */
    private static List<Object> prepareTickingChunks(ServerWorld world,List<MobEntity> mobs,Set<Long> owned){
        Set<Long> required=new LinkedHashSet<>();for(MobEntity mob:mobs){ChunkPos chunk=new ChunkPos(mob.getBlockPos());long packed=chunk.toLong();if(required.add(packed) && !world.getForcedChunks().contains(packed)){owned.add(packed);world.setChunkForced(chunk.x,chunk.z,true);}}
        long deadline=System.nanoTime()+5_000_000_000L;while(mobs.stream().anyMatch(mob->!world.getChunkManager().shouldTickEntity(mob))){if(System.nanoTime()>deadline)throw fail("CHUNK_READINESS_TIMEOUT pending="+mobs.stream().filter(mob->!world.getChunkManager().shouldTickEntity(mob)).map(mob->readiness(world,mob)).toList());world.getChunkManager().executeQueuedTasks();Thread.yield();}
        for(MobEntity mob:mobs){world.checkChunk(mob);if(!mob.updateNeeded || !world.getChunkManager().shouldTickEntity(mob))throw fail("CHUNK_READY_BUT_ENTITY_NOT_REGISTERED "+readiness(world,mob));}
        List<Object> positions=new ArrayList<>();for(long packed:required){ChunkPos chunk=new ChunkPos(packed);positions.add(List.of(chunk.x,chunk.z));}System.err.println("[FredoShadow] native tick chunks ready mobs="+mobs.size()+" chunks="+positions+" temporaryTickets="+owned.size());return positions;
    }
    private static String readiness(ServerWorld world,MobEntity mob){ChunkPos chunk=new ChunkPos(mob.getBlockPos());return "uuid="+mob.getUuid()+" position="+mob.getBlockPos().toShortString()+" chunk="+chunk.x+","+chunk.z+" shouldTick="+world.getChunkManager().shouldTickEntity(mob)+" updateNeeded="+mob.updateNeeded+" age="+mob.age;}
    private static List<Object> projection(ServerWorld world,List<Entity> actors){
        List<Object> out=new ArrayList<>();for(Entity entity:actors){Map<String,Object> row=new LinkedHashMap<>();row.put("base",CombatActorBase.capture(entity));row.put("action",CombatActionState.capture(entity));if(entity instanceof MobEntity mob){
            List<Object> selectors=new ArrayList<>();for(Field field:MobEntity.class.getDeclaredFields())if(field.getType()==GoalSelector.class){GoalSelector selector=(GoalSelector)read(field,mob);List<Object> goals=new ArrayList<>();@SuppressWarnings("unchecked") Set<PrioritizedGoal> wrappers=(Set<PrioritizedGoal>)read(goalSetField(),selector);for(PrioritizedGoal wrapper:wrappers)goals.add(Map.of("priority",wrapper.getPriority(),"running",wrapper.isRunning(),"type",wrapper.getGoal().getClass().getName(),"scalars",scalars(wrapper.getGoal())));selectors.add(Map.of("field",key(field),"scalars",scalars(selector),"goals",goals));}selectors.sort(Comparator.comparing(v->(String)map(v).get("field")));row.put("selectors",selectors);
            EntityNavigation nav=mob.getNavigation();Map<String,Object> navigation=new LinkedHashMap<>();navigation.put("scalars",scalars(nav));Path path=nav.getCurrentPath();if(path==null)navigation.put("path",Map.of("null",true));else{List<Object> nodes=new ArrayList<>();for(int i=0;i<path.getLength();i++){var node=path.getNode(i);nodes.add(List.of(node.x,node.y,node.z));}navigation.put("path",Map.of("nodes",nodes,"index",path.getCurrentNodeIndex(),"reachesTarget",path.reachesTarget()));}row.put("navigation",navigation);row.put("move",scalars(mob.getMoveControl()));row.put("look",scalars(mob.getLookControl()));row.put("jump",scalars(mob.getJumpControl()));}
            out.add(row);
        }return out;
    }
    private static Map<String,Object> scalars(Object object){Map<String,Object> result=new TreeMap<>();for(Field field:fieldMap(object).values())if(!Modifier.isStatic(field.getModifiers()) && (field.getType().isPrimitive() || field.getType().isEnum()))result.put(key(field),encode(read(field,object)));return result;}
    private static String rngHash(ServerWorld world,List<Entity> actors){Map<String,Object> states=new TreeMap<>();states.put("@worldRandom",CombatRandomState.capture(world.random).projection());for(Entity entity:actors){Field rng=unique(Entity.class,Random.class);states.put(entity.getUuid().toString(),CombatRandomState.capture((Random)read(rng,entity)).projection());}return CombatSnapshotIO.hash(states);}
    private static Field goalSetField(){try{return GoalSelector.class.getDeclaredField("goals");}catch(NoSuchFieldException error){throw fail("GOAL_LAYOUT");}}
    private static Field navTickField(){try{return EntityNavigation.class.getDeclaredField("tickCount");}catch(NoSuchFieldException error){throw fail("NAVIGATION_LAYOUT");}}
    private static IllegalStateException fail(String reason){return new IllegalStateException("NATIVE_TICK_TRIAL_"+reason);}
}
