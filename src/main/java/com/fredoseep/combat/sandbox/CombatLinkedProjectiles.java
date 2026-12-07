package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.world.level.ServerWorldProperties;
import net.minecraft.util.math.ChunkPos;

/** Source launch-state fixtures, then continuous native ticks in the restored mob world.
 * Player/world/clock remain recorded inputs. No future shot RNG prediction claim. */
public final class CombatLinkedProjectiles {
    private CombatLinkedProjectiles(){}
    public static boolean enabled(Map<String,Object> journal){return CombatLinkedProjectileReport.enabled(journal);}
    static void calls(ServerWorld world,Map<String,Object> frame,Map<String,Object> initial,CombatSimulationClock clock,List<MobEntity> mobs,Map<UUID,ArrowEntity> arrows,Set<Long> tickets,CombatArrowTrackingClock tracking,boolean playerChain,boolean hungerChain,boolean packetChain)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");
        for(Object raw:(List<?>)frame.get("projectileCalls")){Map<String,Object> event=map(raw);UUID id=UUID.fromString((String)event.get("uuid"));ArrowEntity arrow=arrows.get(id);if(arrow==null || arrow.removed || world.getEntity(id)!=arrow)throw fail("LIVE_ARROW_MISSING "+id);prepareTickingChunk(world,arrow,tickets);long tick=((Number)event.get("worldTick")).longValue();tracking.advanceTo(tick);((ServerWorldProperties)world.getLevelProperties()).setTime(tick);((ServerWorldProperties)world.getLevelProperties()).setTimeOfDay(((Number)event.get("dayTime")).longValue());clock.observedFrame(tick-((Number)initial.get("worldTick")).longValue(),((Number)event.get("observedNanos")).longValue());
            Map<String,Object> input=map(event.get("playerBefore"));ServerPlayerEntity player=(ServerPlayerEntity)world.getEntity(UUID.fromString((String)input.get("uuid")));if(player==null)throw fail("PLAYER_MISSING");if(playerChain){if(packetChain)CombatPlayerPacketState.compare("ARROW_BEFORE",map(event.get("packetBefore")),player);else CombatPlayerCombatState.applyPosition(player,map(event.get("positionInput")));if(!hungerChain)CombatPlayerCombatState.applyHunger(player,map(event.get("playerCombatBefore")));CombatPlayerCombatState.compare("ARROW_BEFORE",map(event.get("playerCombatBefore")),player);}else{Map<UUID,Entity> bindings=new HashMap<>();for(Entity e:world.iterateEntities())bindings.put(e.getUuid(),e);bindings.putAll(arrows);CombatImpactActorState.restore(player,input,bindings);CombatActionState.restore(world,Map.of("actors",List.of(Map.of("uuid",player.getUuid().toString(),"action",input.get("action")))));Map<String,Object> damage=CombatDamageState.restore(world,Map.of("actors",List.of(Map.of("uuid",player.getUuid().toString(),"damage",event.get("playerDamage")))));if(!Boolean.TRUE.equals(damage.get("allActorDamageProjectionsRestored")))throw fail("PLAYER_DAMAGE_INPUT_UNAVAILABLE");CombatImpactActorState.verify(player,input);}
            CombatRandomState.restore(world.random,CombatObservedMobState.rng(map(event.get("beforeWorldRng"))));compare("ARROW_BEFORE",event,map(event.get("before")),CombatArrowStepState.capture(arrow));if(!world.getChunkManager().shouldTickEntity(arrow))throw fail("ARROW_CHUNK_NOT_TICKING");
            try(var scope=clock.observedScope((List<?>)event.get("clockReads"))){world.tickEntity(arrow);}
            if(packetChain)CombatPlayerPacketState.compareHash("ARROW_AFTER",(String)event.get("packetAfterHash"),player);
            compare("ARROW_AFTER",event,map(event.get("after")),CombatArrowStepState.capture(arrow));if(playerChain)CombatPlayerCombatState.compareHash("ARROW_AFTER",(String)event.get("playerCombatAfterHash"),player);else compareHash("PLAYER_AFTER",event,(String)map(event.get("playerAfter")).get("stateHash"),CombatImpactActorState.capture(player));compare("ARROW_WORLD_RNG",event,map(event.get("afterWorldRng")),CombatRandomState.capture(world.random).projection());
            for(Object item:(List<?>)event.get("mobsAfter")){Map<String,Object> saved=map(item);Entity mob=world.getEntity(UUID.fromString((String)saved.get("uuid")));if(!(mob instanceof MobEntity m) || !mobs.contains(m))throw fail("MOB_BINDING");compareHash("ARROW_MOB_FEEDBACK "+m.getUuid(),event,(String)saved.get("stateHash"),CombatObservedMobState.capture(m));}
            List<?> callbacks=(List<?>)event.get("callbacks");if(callbacks.size()>1)throw fail("MULTIPLE_CALLBACKS_UNSUPPORTED");for(Object item:callbacks){Map<String,Object> callback=map(item);Entity owner=world.getEntity(UUID.fromString((String)callback.get("owner")));if(!(owner instanceof MobEntity m) || !mobs.contains(m) || m.age!=((Number)callback.get("age")).intValue() || m.getLastAttackTime()!=m.age || ((Number)callback.get("worldTick")).longValue()!=tick || !callback.get("target").equals(m.getAttacking()==null?"":m.getAttacking().getUuid().toString()))throw fail("NATIVE_CALLBACK_BINDING");}
            if(arrow.removed)world.removeEntity(arrow);
        }
    }
    static void births(ServerWorld world,Map<String,Object> frame,List<Entity> emitted,Map<UUID,ArrowEntity> arrows,CombatArrowTrackingClock tracking)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");
        List<?> fixtures=(List<?>)frame.get("projectileBirths");if(emitted.size()!=fixtures.size())throw fail("NATIVE_EMISSION_COUNT");for(Entity e:emitted)world.removeEntity(e);
        for(Object raw:fixtures){Map<String,Object> fixture=map(raw);UUID id=UUID.fromString((String)fixture.get("uuid"));Entity owner=world.getEntity(UUID.fromString((String)fixture.get("owner")));if(!(owner instanceof MobEntity) || world.getEntity(id)!=null || arrows.containsKey(id))throw fail("SPAWN_BINDING");ArrowEntity arrow=new ArrowEntity(EntityType.ARROW,world);arrow.setUuid(id);CombatArrowStepState.restore(arrow,owner,map(fixture.get("state")));if(!world.spawnEntity(arrow))throw fail("SPAWN_FAILED");arrows.put(id,arrow);tracking.add(arrow);}
    }
    /** Worker-owned ticket preparation only; do not consume the entity's dirty chunk flag. */
    public static void prepareTickingChunk(ServerWorld world,Entity entity,Set<Long> tickets){
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");ChunkPos chunk=new ChunkPos(entity.getBlockPos());long packed=chunk.toLong();if(!world.getForcedChunks().contains(packed)){tickets.add(packed);world.setChunkForced(chunk.x,chunk.z,true);}long deadline=System.nanoTime()+5_000_000_000L;while(!world.getChunkManager().shouldTickEntity(entity)){if(System.nanoTime()>deadline)throw fail("ARROW_CHUNK_TIMEOUT "+entity.getBlockPos());world.getChunkManager().executeQueuedTasks();Thread.yield();}
    }
    private static void compareHash(String boundary,Map<String,Object> event,String expected,Map<String,Object> actual){if(!expected.equals(CombatSnapshotIO.hash(actual)))throw fail("STATE_MISMATCH boundary="+boundary+" worldTick="+event.get("worldTick")+" arrow="+event.get("uuid")+" expectedHash="+expected+" actualHash="+CombatSnapshotIO.hash(actual));}
    private static void compare(String boundary,Map<String,Object> event,Map<String,Object> expected,Map<String,Object> actual){if(!CombatSnapshotIO.hash(expected).equals(CombatSnapshotIO.hash(actual)))throw fail("STATE_MISMATCH boundary="+boundary+" worldTick="+event.get("worldTick")+" arrow="+event.get("uuid")+" diff="+CombatArrowStepReplay.differences(expected,actual));}
    private static IllegalStateException fail(String reason){return new IllegalStateException("LINKED_PROJECTILE_"+reason);}
}
