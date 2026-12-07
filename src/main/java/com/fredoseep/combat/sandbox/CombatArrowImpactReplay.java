package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.world.GameMode;
import net.minecraft.entity.mob.SkeletonEntity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.entity.projectile.PersistentProjectileEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.math.Vec3d;

/** Replays native onEntityHit, including LivingEntity.damage and knockback. It does
 * not claim that collision selection, subsequent AI or an entire server tick was replayed. */
public final class CombatArrowImpactReplay {
    private CombatArrowImpactReplay(){}
    public static Map<String,Object> verify(Map<String,Object> snapshot)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");
        Map<String,Object> journal=map(snapshot.getOrDefault("arrowImpacts",Map.of("schema","fredobot-arrow-impact-capture/1","status","INACTIVE","samples",List.of(),"issues",List.of(),"sourceObserverWrites",0,"sourceObserverRngDraws",0)));
        if(!"fredobot-arrow-impact-capture/1".equals(journal.get("schema")) || ((Number)journal.get("sourceObserverWrites")).intValue()!=0 || ((Number)journal.get("sourceObserverRngDraws")).intValue()!=0 || !(journal.get("samples") instanceof List<?> samples) || samples.size()>8 || !(journal.get("issues") instanceof List<?> issues) || !issues.isEmpty())throw fail("CAPTURE");
        List<Object> verified=new ArrayList<>(),continuations=new ArrayList<>();
        for(Object raw:samples){Map<String,Object> sample=map(raw);if(!"fredobot-arrow-impact-sample/1".equals(sample.get("schema")) || !"ARMED".equals(journal.get("status")))throw fail("NOT_ARMED");
            System.err.println("[FredoShadow] replaying observed arrow impact case="+sample.get("case"));CombatShadowTerrain terrain=CombatShadowTerrain.restore(map(sample.get("terrain")));Map<String,Object> after;
            try(CombatShadowServerWorld world=new CombatShadowServerWorld(Map.of("dimension",sample.get("dimension"),"worldTick",sample.get("worldTick")),terrain)){Map<String,Object> result=world.runObservedArrowImpact(sample);after=map(result.get("after"));if(result.get("continuation") instanceof Map<?,?> trace)continuations.add(trace);}
            String actual=CombatSnapshotIO.hash(after),expected=CombatSnapshotIO.hash(map(sample.get("after")));if(!actual.equals(expected))throw fail("STATE_MISMATCH case="+sample.get("case")+" diff="+CombatArrowStepReplay.differences(map(sample.get("after")),after));
            verified.add(CombatImpactOutcome.row(sample));
            System.err.println("[FredoShadow] impact verified case="+sample.get("case")+" outcome="+map(verified.get(verified.size()-1)).get("outcome"));
        }
        if(verified.stream().map(v->map(v).get("case")).distinct().count()!=verified.size())throw fail("DUPLICATE_CASE");
        return Map.ofEntries(Map.entry("schema","fredobot-arrow-impact-replay/2"),Map.entry("scope","OBSERVED_NONLETHAL_SKELETON_AND_PLAYER_IMPACT_METHOD"),Map.entry("continuations",continuations),Map.entry("continuationCount",continuations.size()),Map.entry("sourceFutureTicksCompared",false),Map.entry("sampleCount",samples.size()),Map.entry("cases",verified.stream().map(v->map(v).get("case")).sorted().toList()),Map.entry("projectionHash",CombatSnapshotIO.hash(Map.of("samples",verified))),Map.entry("samples",verified),Map.entry("nativeImpactCalls",samples.size()),Map.entry("stateAndRngVerified",true),Map.entry("damageAndKnockbackVerified",true),Map.entry("sourceObserverWrites",0),Map.entry("sourceObserverRngDraws",0),Map.entry("sourceImpactCompared",!samples.isEmpty()),Map.entry("trajectoryCollisionSelectionReplayed",false),Map.entry("fullActorStateRestored",false),Map.entry("sourceSubsequentActorTicksCompared",false),Map.entry("fullWorldTickCompared",false),Map.entry("nativeReplayReady",false));
    }
    static Map<String,Object> runInWorld(ServerWorld world,Map<String,Object> sample)throws Exception{
        Map<String,Object> before=map(sample.get("before"));SkeletonEntity owner=new SkeletonEntity(EntityType.SKELETON,world);LivingEntity target="PLAYER".equals(map(before.get("target")).get("kind"))?CombatShadowPlayer.create(world,UUID.fromString((String)sample.get("target")),GameMode.SURVIVAL):new SkeletonEntity(EntityType.SKELETON,world);ArrowEntity arrow=new ArrowEntity(EntityType.ARROW,world);
        owner.setUuid(UUID.fromString((String)sample.get("owner")));target.setUuid(UUID.fromString((String)sample.get("target")));arrow.setUuid(UUID.fromString((String)sample.get("projectile")));if(owner.getUuid().equals(target.getUuid()) || owner.getUuid().equals(arrow.getUuid()) || target.getUuid().equals(arrow.getUuid()))throw fail("UUID_ALIAS");
        Map<UUID,Entity> bindings=new LinkedHashMap<>();for(Entity actor:List.of(owner,target,arrow))bindings.put(actor.getUuid(),actor);
        CombatShadowPlayer.Registration playerRegistration=null;
        try{
            owner.setAiDisabled(true);if(target instanceof SkeletonEntity skeleton)skeleton.setAiDisabled(true);CombatImpactActorState.restore(owner,map(before.get("owner")),bindings);CombatImpactActorState.restore(target,map(before.get("target")),bindings);CombatImpactActorState.requireProfile(owner);CombatImpactActorState.requireProfile(target);
            if(!world.spawnEntity(owner))throw fail("OWNER_REGISTER");if(target instanceof ServerPlayerEntity player)playerRegistration=CombatShadowPlayer.register(world,player);else if(!world.spawnEntity(target))throw fail("TARGET_REGISTER");
            CombatActionState.restore(world,Map.of("actors",List.of(Map.of("uuid",owner.getUuid().toString(),"action",map(before.get("owner")).get("action")),Map.of("uuid",target.getUuid().toString(),"action",map(before.get("target")).get("action")))));
            CombatImpactActorState.verify(owner,map(before.get("owner")));CombatImpactActorState.verify(target,map(before.get("target")));CombatArrowStepState.restore(arrow,owner,map(before.get("arrow")));if(!world.spawnEntity(arrow))throw fail("ARROW_REGISTER");
            if(!CombatSnapshotIO.hash(before).equals(CombatSnapshotIO.hash(CombatArrowImpactCapture.states(arrow,owner,target))))throw fail("RESTORE_BOUNDARY");
            List<?> point=(List<?>)map(sample.get("hit")).get("vec3");invoke(arrow,new EntityHitResult(target,new Vec3d(n(point,0),n(point,1),n(point,2))));
            if(!target.isAlive())throw fail("LETHAL_UNSUPPORTED");Map<String,Object> after=CombatArrowImpactCapture.states(arrow,owner,target);
            // Compare the real observed hit BEFORE running an exploratory future schedule.
            if(!CombatSnapshotIO.hash(after).equals(CombatSnapshotIO.hash(map(sample.get("after")))))throw fail("STATE_MISMATCH case="+sample.get("case")+" diff="+CombatArrowStepReplay.differences(map(sample.get("after")),after));
            Map<String,Object> continuation=target instanceof ServerPlayerEntity player?CombatPlayerContinuation.run(world,owner,player,sample,after):Map.of();
            return continuation.isEmpty()?Map.of("after",after):Map.of("after",after,"continuation",continuation);
        }finally{try{if(playerRegistration!=null)playerRegistration.close();}finally{for(Entity actor:List.of(arrow,target,owner))if(!(actor instanceof ServerPlayerEntity))world.removeEntity(actor);}for(UUID id:bindings.keySet())if(world.getEntity(id)!=null)throw fail("CLEANUP");}
    }
    public static void invoke(ArrowEntity arrow,EntityHitResult hit)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");Method method=PersistentProjectileEntity.class.getDeclaredMethod("onEntityHit",EntityHitResult.class);if(!method.trySetAccessible())throw fail("METHOD_ACCESS");method.invoke(arrow,hit);
    }
    private static double n(List<?> list,int i){return ((Number)list.get(i)).doubleValue();}
    private static IllegalStateException fail(String reason){return new IllegalStateException("ARROW_IMPACT_REPLAY_"+reason);}
}
