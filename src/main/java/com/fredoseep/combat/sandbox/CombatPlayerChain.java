package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.entity.Entity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.world.level.ServerWorldProperties;

/** Native player combat continuation. New packet mode carries kinematics and handler state; client commands remain inputs. */
public final class CombatPlayerChain {
    private CombatPlayerChain(){}
    public static boolean enabled(Map<String,Object> journal){return CombatPlayerChainReport.enabled(journal);}
    static void initialize(ServerWorld world,Map<String,Object> journal)throws Exception{
        requireWorker();Map<String,Object> state=map(journal.get("initialPlayerState"));ServerPlayerEntity player=CombatPlayerCombatState.player(world,state);Map<UUID,Entity> bindings=new HashMap<>();for(Entity e:world.iterateEntities())bindings.put(e.getUuid(),e);CombatImpactActorState.restore(player,state,bindings);CombatActionState.restore(world,Map.of("actors",List.of(Map.of("uuid",player.getUuid().toString(),"action",state.get("action")))));Map<String,Object> damage=CombatDamageState.restore(world,Map.of("actors",List.of(Map.of("uuid",player.getUuid().toString(),"damage",journal.get("initialPlayerDamage")))));if(!Boolean.TRUE.equals(damage.get("allActorDamageProjectionsRestored")))throw new IllegalStateException("PLAYER_CHAIN_INITIAL_DAMAGE");CombatImpactActorState.verify(player,state);
        if(CombatDuplexReport.scheduledFeedback(journal)){
            // Legacy v200 snapshots omitted metadata flags. Start clean rather than keeping synthetic restore dirtiness.
            CombatPlayerTrackingState.initializeMetadata(player,map(journal.getOrDefault("initialPlayerMetadata",Map.of("dirty",false,"dirtyIds",List.of()))));
        }
        if(CombatPlayerChainReport.packetEnabled(journal))CombatPlayerPacketState.initialize(player,map(journal.get("initialHandlerState")));
    }
    static void between(ServerWorld world,Map<String,Object> frame,Map<String,Object> initial,CombatSimulationClock clock,List<MobEntity> mobs,Map<UUID,ArrowEntity> arrows,Set<Long> tickets,CombatArrowTrackingClock tracking,boolean hungerChain,boolean packetChain,CombatDuplexReplay duplex)throws Exception{
        requireWorker();for(Object raw:(List<?>)frame.get("timeline")){Map<String,Object> ref=map(raw);int index=((Number)ref.get("index")).intValue();if("CLIENT".equals(ref.get("kind")) || "SERVER_TRACK".equals(ref.get("kind"))){if(duplex==null)throw new IllegalStateException("DUPLEX_CLIENT_WITHOUT_MODE");if("SERVER_TRACK".equals(ref.get("kind")))tracking.advanceTo(duplex.trackingTick(index));duplex.event(index,(ServerPlayerEntity)world.getEntity(UUID.fromString((String)map(map(frame.get("player")).get("base")).get("uuid"))));}else if("ARROW".equals(ref.get("kind"))){Map<String,Object> single=new LinkedHashMap<>(frame);single.put("projectileCalls",List.of(((List<?>)frame.get("projectileCalls")).get(index)));CombatLinkedProjectiles.calls(world,single,initial,clock,mobs,arrows,tickets,tracking,true,hungerChain,packetChain);}else if("EXHAUSTION".equals(ref.get("kind")))runPlayer(world,map(((List<?>)frame.get("exhaustionCalls")).get(index)),initial,clock,tracking,true,true,packetChain,duplex);else runPlayer(world,map(((List<?>)frame.get("playerCalls")).get(index)),initial,clock,tracking,hungerChain,false,packetChain,duplex);}
    }
    private static void runPlayer(ServerWorld world,Map<String,Object> event,Map<String,Object> initial,CombatSimulationClock clock,CombatArrowTrackingClock tracking,boolean hungerChain,boolean exhaustion,boolean packetChain,CombatDuplexReplay duplex)throws Exception{
        long tick=((Number)event.get("worldTick")).longValue();tracking.advanceTo(tick);((ServerWorldProperties)world.getLevelProperties()).setTime(tick);((ServerWorldProperties)world.getLevelProperties()).setTimeOfDay(((Number)event.get("dayTime")).longValue());clock.observedFrame(tick-((Number)initial.get("worldTick")).longValue(),((Number)event.get("observedNanos")).longValue());Map<String,Object> before=map(event.get("before"));ServerPlayerEntity player=CombatPlayerCombatState.player(world,before);if(packetChain)CombatPlayerPacketState.compare("PLAYER_BEFORE "+event.get("kind"),map(event.get("packetBefore")),player);else CombatPlayerCombatState.applyPosition(player,map(event.get("positionInput")));
        // Legacy captures restore recorded hunger. New captures continue native hunger
        // and replay external addExhaustion command arguments, without state correction.
        if(!hungerChain)CombatImpactActorState.restorePrimitiveObject(player.getHungerManager(),map(before.get("hunger")));CombatPlayerCombatState.compare("PLAYER_BEFORE "+(exhaustion?"EXHAUSTION":event.get("kind")),before,player);CombatRandomState.restore(world.random,CombatObservedMobState.rng(map(event.get("beforeWorldRng"))));
        try(var scope=clock.observedScope((List<?>)event.get("clockReads"))){if(exhaustion)player.addExhaustion((Float)CombatArrowStepState.scalar(event.get("amount"),float.class));else if("WORLD_TICK".equals(event.get("kind")))world.tickEntity(player);else if("LIVING_TICK".equals(event.get("kind")))player.playerTick();else if(packetChain && "NETWORK_TICK".equals(event.get("kind")))player.networkHandler.tick();else if(packetChain && "MOVE_PACKET".equals(event.get("kind")))player.networkHandler.onPlayerMove(duplex!=null && ((Number)event.get("duplexPacketId")).intValue()>0?duplex.take(((Number)event.get("duplexPacketId")).intValue(),map(event.get("packet"))):CombatPlayerPacketState.packet(map(event.get("packet"))));else throw new IllegalStateException("PLAYER_CHAIN_CALL_KIND");}
        if(packetChain)CombatPlayerPacketState.compareHash("PLAYER_AFTER "+event.get("kind"),(String)event.get("packetAfterHash"),player);
        CombatPlayerCombatState.compareHash("PLAYER_AFTER "+(exhaustion?"EXHAUSTION":event.get("kind")),(String)event.get("afterHash"),player);if(!CombatSnapshotIO.hash(map(event.get("afterWorldRng"))).equals(CombatSnapshotIO.hash(CombatRandomState.capture(world.random).projection())))throw new IllegalStateException("PLAYER_CHAIN_WORLD_RNG");
    }
    private static void requireWorker(){if(!Boolean.getBoolean("fredobot.shadow.native"))throw new IllegalStateException("PLAYER_CHAIN_WORKER_REQUIRED");}
}
