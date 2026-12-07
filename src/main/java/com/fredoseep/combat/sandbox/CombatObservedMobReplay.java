package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.entity.Entity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.mob.SkeletonEntity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.world.level.ServerWorldProperties;
import net.minecraft.util.math.ChunkPos;

/** Continuous selected-mob calls, with observed external inputs. No full-world replay claim. */
public final class CombatObservedMobReplay {
    private CombatObservedMobReplay(){}
    public static Map<String,Object> verify(Map<String,Object> snapshot)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw new IllegalStateException("OBSERVED_MOB_WORKER_REQUIRED");Map<String,Object> journal=CombatMobTraceCodec.expand(map(snapshot.getOrDefault("observedMobTrace",CombatObservedMobReport.empty()))),report=CombatObservedMobReport.expected(journal);if(((List<?>)journal.get("steps")).isEmpty())return report;
        Map<String,Object> initial=map(journal.get("initial"));if(!Boolean.TRUE.equals(map(initial.get("runtime")).get("completeRead")))throw new IllegalStateException("OBSERVED_MOB_INITIAL_INCOMPLETE");
        try(CombatShadowServerWorld world=new CombatShadowServerWorld(initial,CombatShadowTerrain.restore(initial))){prepare(world,initial);world.runObservedMobTrace(journal);}
        System.err.println("[FredoObservedMob] verified mobCalls="+report.get("nativeMobTickCalls")+" arrowCalls="+report.get("nativeArrowTickCalls")+" playerWorldCalls="+report.get("nativePlayerWorldTickCalls")+" playerLivingCalls="+report.get("nativePlayerLivingTickCalls")+" playerCombatRestores="+report.get("interCallPlayerCombatRestores")+" sourceBirthInputs="+report.get("sourceArrowBirthFixtures")+" recordedOwnerCallbacksApplied="+report.get("recordedOwnerCallbacksApplied")+" interCallMobRestores=0 interCallArrowRestores=0; recorded player/world RNG/clock inputs, not complete future replay");return report;
    }
    public static void prepare(CombatShadowServerWorld world,Map<String,Object> initial)throws Exception{
        world.restoreClockState(initial);world.restoreActorBases(initial);world.restoreNavigationState(initial);world.restoreMotionState(initial);world.restoreRandomState(initial);world.restoreGoalState(initial);world.restoreActionState(initial);world.restoreDamageState(initial);world.restoreAttributeRuntime(initial);world.verifyAttributeCallbacks(initial);world.restoreBrainState(initial);world.verifyRandomState();
    }
    static void runInWorld(ServerWorld world,Map<String,Object> journal,CombatSimulationClock clock,List<Entity> actors)throws Exception{
        boolean packetChain=CombatPlayerChainReport.packetEnabled(journal);boolean hungerChain=CombatPlayerChainReport.hungerEnabled(journal);boolean playerChain=CombatPlayerChain.enabled(journal);boolean linked=CombatLinkedProjectiles.enabled(journal);Map<UUID,ArrowEntity> arrows=new HashMap<>();Map<String,Object> initial=map(journal.get("initial"));CombatArrowTrackingClock tracking=new CombatArrowTrackingClock(world,((Number)initial.get("worldTick")).longValue());List<MobEntity> mobs=new ArrayList<>();for(Object id:(List<?>)journal.get("mobs")){Entity entity=world.getEntity(UUID.fromString((String)id));if(entity==null || entity.getClass()!=SkeletonEntity.class)throw new IllegalStateException("OBSERVED_MOB_TYPE");mobs.add((MobEntity)entity);}
        Set<UUID> originals=new HashSet<>();for(Entity e:actors)originals.add(e.getUuid());Set<Long> tickets=new HashSet<>();Set<UUID> ticked=new HashSet<>();
        try(CombatDuplexReplay duplex=CombatDuplexReport.enabled(journal)?new CombatDuplexReplay(journal):null){
            if(playerChain)CombatPlayerChain.initialize(world,journal);
            CombatNativeTickTrial.prepareTickingChunks(world,mobs,tickets);for(MobEntity mob:mobs){CombatObservedMobState.restoreInitialScalars(mob,initial);mob.setAiDisabled(false);}
            for(Object raw:(List<?>)journal.get("steps")){Map<String,Object> frame=map(raw);if(playerChain)CombatPlayerChain.between(world,frame,initial,clock,mobs,arrows,tickets,tracking,hungerChain,packetChain,duplex);else if(linked)CombatLinkedProjectiles.calls(world,frame,initial,clock,mobs,arrows,tickets,tracking,false,false,false);if(linked)tracking.advanceTo(((Number)frame.get("worldTick")).longValue());MobEntity mob=(MobEntity)world.getEntity(UUID.fromString((String)frame.get("mob")));Map<String,Object> playerInput=map(frame.get("player"));ServerPlayerEntity player=(ServerPlayerEntity)world.getEntity(UUID.fromString((String)map(playerInput.get("base")).get("uuid")));if(playerChain){if(packetChain)CombatPlayerPacketState.compare("MOB_BOUNDARY",map(frame.get("playerPacket")),player);else CombatPlayerCombatState.applyPosition(player,playerInput);if(!hungerChain)CombatPlayerCombatState.applyHunger(player,map(frame.get("playerCombat")));CombatPlayerCombatState.compare("MOB_BOUNDARY",map(frame.get("playerCombat")),player);}else CombatObservedMobState.restorePlayer(world,player,playerInput);CombatRandomState.restore(world.random,CombatObservedMobState.rng(map(frame.get("beforeWorldRng"))));
                long tick=((Number)frame.get("worldTick")).longValue();((ServerWorldProperties)world.getLevelProperties()).setTime(tick);((ServerWorldProperties)world.getLevelProperties()).setTimeOfDay(((Number)frame.get("dayTime")).longValue());clock.observedFrame(tick-((Number)initial.get("worldTick")).longValue(),((Number)frame.get("observedNanos")).longValue());
                if(!linked)for(Object rawEvent:(List<?>)frame.getOrDefault("externalAttacks",List.of())){Map<String,Object> event=map(rawEvent);Entity ownerEntity=world.getEntity(UUID.fromString((String)event.get("owner")));if(!(ownerEntity instanceof MobEntity owner) || !mobs.contains(owner) || owner.age!=((Number)event.get("age")).intValue() || ((Number)event.get("worldTick")).longValue()>tick)throw new IllegalStateException("OBSERVED_MOB_EXTERNAL_ATTACK_ORDER sequence="+frame.get("sequence"));String targetId=(String)event.get("target");Entity target=targetId.isEmpty()?null:world.getEntity(UUID.fromString(targetId));if(!targetId.isEmpty() && target==null)throw new IllegalStateException("OBSERVED_MOB_EXTERNAL_ATTACK_TARGET_MISSING");owner.onAttacking(target);}
                // ServerWorld.tick calls checkDespawn before the next tickEntity. The initial
                // snapshot is already at tickEntity HEAD, so only subsequent calls need it.
                if(!ticked.add(mob.getUuid()))mob.checkDespawn();
                compare("BEFORE",frame,map(frame.get("before")),CombatObservedMobState.capture(mob));try(var scope=clock.observedScope((List<?>)frame.get("clockReads"))){world.tickEntity(mob);}compare("AFTER",frame,map(frame.get("after")),CombatObservedMobState.capture(mob));if(packetChain)CombatPlayerPacketState.compareHash("MOB_AFTER",(String)frame.get("playerPacketAfterHash"),player);compare("WORLD_RNG",frame,map(frame.get("afterWorldRng")),CombatRandomState.capture(world.random).projection());
                if(frame.containsKey("emissions"))compare("EMISSIONS",frame,Map.of("emissions",frame.get("emissions")),Map.of("emissions",CombatObservedMobState.emissions(world,known(originals,arrows),mob.getUuid())));
                List<Entity> spawned=new ArrayList<>();for(Entity e:world.iterateEntities())if(!originals.contains(e.getUuid()) && !arrows.containsKey(e.getUuid()))spawned.add(e);for(Entity e:spawned){if(!(e instanceof ArrowEntity))throw new IllegalStateException("OBSERVED_MOB_UNSUPPORTED_SPAWN "+e.getType());if(!linked)world.removeEntity(e);}if(linked)CombatLinkedProjectiles.births(world,frame,spawned,arrows,tracking);if(((Number)frame.get("sequence")).intValue()%20==0)System.err.println("[FredoObservedMob] replay calls="+frame.get("sequence")+"/"+((List<?>)journal.get("steps")).size());
            }
        }finally{if(linked)System.err.println("[FredoObservedMob] native arrow tracking calls="+tracking.calls()+" schedule=PRE_ENTITY_TICK packets=DISCARDED");for(ArrowEntity arrow:arrows.values())if(world.getEntity(arrow.getUuid())==arrow)world.removeEntity(arrow);for(MobEntity mob:mobs)mob.setAiDisabled(true);for(long packed:tickets){var chunk=new ChunkPos(packed);world.setChunkForced(chunk.x,chunk.z,false);}}
    }
    private static Set<UUID> known(Set<UUID> originals,Map<UUID,ArrowEntity> arrows){Set<UUID> result=new HashSet<>(originals);result.addAll(arrows.keySet());return result;}
    private static void compare(String boundary,Map<String,Object> frame,Map<String,Object> expected,Map<String,Object> actual){if(!CombatSnapshotIO.hash(expected).equals(CombatSnapshotIO.hash(actual)))throw new IllegalStateException("OBSERVED_MOB_STATE_MISMATCH boundary="+boundary+" sequence="+frame.get("sequence")+" worldTick="+frame.get("worldTick")+" mob="+frame.get("mob")+" diff="+CombatArrowStepReplay.differences(expected,actual));}
}
