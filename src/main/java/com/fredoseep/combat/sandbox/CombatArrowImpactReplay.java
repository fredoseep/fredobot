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
        List<Object> verified=new ArrayList<>();
        for(Object raw:samples){Map<String,Object> sample=map(raw);if(!"fredobot-arrow-impact-sample/1".equals(sample.get("schema")) || !"ARMED".equals(journal.get("status")))throw fail("NOT_ARMED");
            System.err.println("[FredoShadow] replaying observed arrow impact case="+sample.get("case"));CombatShadowTerrain terrain=CombatShadowTerrain.restore(map(sample.get("terrain")));Map<String,Object> after;
            try(CombatShadowServerWorld world=new CombatShadowServerWorld(Map.of("dimension",sample.get("dimension"),"worldTick",sample.get("worldTick")),terrain)){after=world.runObservedArrowImpact(sample);}
            String actual=CombatSnapshotIO.hash(after),expected=CombatSnapshotIO.hash(map(sample.get("after")));if(!actual.equals(expected))throw fail("STATE_MISMATCH case="+sample.get("case")+" diff="+CombatArrowStepReplay.differences(map(sample.get("after")),after));
            verified.add(CombatImpactOutcome.row(sample));
            System.err.println("[FredoShadow] impact verified case="+sample.get("case")+" outcome="+map(verified.get(verified.size()-1)).get("outcome"));
        }
        if(verified.stream().map(v->map(v).get("case")).distinct().count()!=verified.size())throw fail("DUPLICATE_CASE");
        return Map.ofEntries(Map.entry("schema","fredobot-arrow-impact-replay/1"),Map.entry("scope","OBSERVED_NONLETHAL_SKELETON_IMPACT_METHOD"),Map.entry("sampleCount",samples.size()),Map.entry("cases",verified.stream().map(v->map(v).get("case")).sorted().toList()),Map.entry("projectionHash",CombatSnapshotIO.hash(Map.of("samples",verified))),Map.entry("samples",verified),Map.entry("nativeImpactCalls",samples.size()),Map.entry("stateAndRngVerified",true),Map.entry("damageAndKnockbackVerified",true),Map.entry("sourceObserverWrites",0),Map.entry("sourceObserverRngDraws",0),Map.entry("sourceImpactCompared",!samples.isEmpty()),Map.entry("trajectoryCollisionSelectionReplayed",false),Map.entry("fullActorStateRestored",false),Map.entry("subsequentActorTicksReplayed",false),Map.entry("fullWorldTickCompared",false),Map.entry("nativeReplayReady",false));
    }
    static Map<String,Object> runInWorld(ServerWorld world,Map<String,Object> sample)throws Exception{
        Map<String,Object> before=map(sample.get("before"));SkeletonEntity owner=new SkeletonEntity(EntityType.SKELETON,world),target=new SkeletonEntity(EntityType.SKELETON,world);ArrowEntity arrow=new ArrowEntity(EntityType.ARROW,world);
        owner.setUuid(UUID.fromString((String)sample.get("owner")));target.setUuid(UUID.fromString((String)sample.get("target")));arrow.setUuid(UUID.fromString((String)sample.get("projectile")));if(owner.getUuid().equals(target.getUuid()) || owner.getUuid().equals(arrow.getUuid()) || target.getUuid().equals(arrow.getUuid()))throw fail("UUID_ALIAS");
        Map<UUID,Entity> bindings=new LinkedHashMap<>();for(Entity actor:List.of(owner,target,arrow))bindings.put(actor.getUuid(),actor);
        try{
            owner.setAiDisabled(true);target.setAiDisabled(true);CombatImpactActorState.restore(owner,map(before.get("owner")),bindings);CombatImpactActorState.restore(target,map(before.get("target")),bindings);CombatImpactActorState.requireProfile(owner);CombatImpactActorState.requireProfile(target);
            if(!world.spawnEntity(owner) || !world.spawnEntity(target))throw fail("ACTOR_REGISTER");CombatArrowStepState.restore(arrow,owner,map(before.get("arrow")));if(!world.spawnEntity(arrow))throw fail("ARROW_REGISTER");
            if(!CombatSnapshotIO.hash(before).equals(CombatSnapshotIO.hash(CombatArrowImpactCapture.states(arrow,owner,target))))throw fail("RESTORE_BOUNDARY");
            List<?> point=(List<?>)map(sample.get("hit")).get("vec3");invoke(arrow,new EntityHitResult(target,new Vec3d(n(point,0),n(point,1),n(point,2))));
            if(!target.isAlive())throw fail("LETHAL_UNSUPPORTED");return CombatArrowImpactCapture.states(arrow,owner,target);
        }finally{for(Entity actor:List.of(arrow,target,owner))world.removeEntity(actor);for(UUID id:bindings.keySet())if(world.getEntity(id)!=null)throw fail("CLEANUP");}
    }
    public static void invoke(ArrowEntity arrow,EntityHitResult hit)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");Method method=PersistentProjectileEntity.class.getDeclaredMethod("onEntityHit",EntityHitResult.class);if(!method.trySetAccessible())throw fail("METHOD_ACCESS");method.invoke(arrow,hit);
    }
    private static double n(List<?> list,int i){return ((Number)list.get(i)).doubleValue();}
    private static IllegalStateException fail(String reason){return new IllegalStateException("ARROW_IMPACT_REPLAY_"+reason);}
}
