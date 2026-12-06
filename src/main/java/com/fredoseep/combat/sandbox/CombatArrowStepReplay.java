package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.mob.SkeletonEntity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.Box;

/** Replays an observed ArrowEntity.tick body in its own small dry context, never in the
 * later paused-snapshot world. It is not an entity-damage or full-server-world replay. */
public final class CombatArrowStepReplay {
    private CombatArrowStepReplay(){}
    public static Map<String,Object> verify(Map<String,Object> snapshot)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");Map<String,Object> journal=map(snapshot.getOrDefault("arrowSteps",Map.of("schema","fredobot-arrow-step-capture/1","status","INACTIVE","samples",List.of(),"issues",List.of(),"sourceRngDrawsByObserver",0,"sourceEntityWritesByObserver",0)));if(!"fredobot-arrow-step-capture/1".equals(journal.get("schema")) || ((Number)journal.get("sourceRngDrawsByObserver")).intValue()!=0 || ((Number)journal.get("sourceEntityWritesByObserver")).intValue()!=0 || !(journal.get("samples") instanceof List<?> samples) || samples.size()>4 || !(journal.get("issues") instanceof List<?> issues) || !issues.isEmpty())throw fail("CAPTURE");List<Object> verified=new ArrayList<>();int block=0;
        for(Object raw:samples){Map<String,Object> sample=map(raw);if(!"ARMED".equals(journal.get("status")) || !"fredobot-arrow-step-sample/1".equals(sample.get("schema")))throw fail("SCHEMA");Map<String,Object> before=map(sample.get("before"));if(CombatArrowStepState.inGround(before) || Boolean.TRUE.equals(before.get("noClip")) || ((Number)before.get("pierce")).intValue()!=0)throw fail("BEFORE_PROFILE");CombatShadowTerrain terrain=CombatShadowTerrain.restore(map(sample.get("terrain")));Map<String,Object> context=Map.of("dimension",sample.get("dimension"),"worldTick",sample.get("worldTick"));Map<String,Object> after;
            try(CombatShadowServerWorld world=new CombatShadowServerWorld(context,terrain)){after=world.runObservedArrowStep(sample);}
            String expected=CombatSnapshotIO.hash(map(sample.get("after"))),actual=CombatSnapshotIO.hash(after);if(!expected.equals(actual))throw fail("STATE_MISMATCH owner="+sample.get("owner")+" expected="+expected+" actual="+actual+" diff="+differences(map(sample.get("after")),after));if(CombatArrowStepState.inGround(after))block++;verified.add(Map.of("owner",sample.get("owner"),"worldTick",sample.get("worldTick"),"beforeHash",CombatSnapshotIO.hash(map(sample.get("before"))),"afterHash",actual,"contextHash",CombatSnapshotIO.hash(map(sample.get("terrain")))));
        }
        return Map.ofEntries(Map.entry("schema","fredobot-arrow-step-replay/1"),Map.entry("scope","OBSERVED_DRY_ARROW_TICK_STATIC_OWNER"),Map.entry("sampleCount",samples.size()),Map.entry("ownersObserved",verified.stream().map(v->map(v).get("owner")).distinct().sorted().toList()),Map.entry("freeFlightSamples",samples.size()-block),Map.entry("blockHitSamples",block),Map.entry("projectionHash",CombatSnapshotIO.hash(Map.of("samples",verified))),Map.entry("stateAndRngVerified",true),Map.entry("collisionStateVerified",true),Map.entry("nativeArrowTicks",samples.size()),Map.entry("sourceArrowTickCompared",!samples.isEmpty()),Map.entry("sourceObserverWrites",0),Map.entry("sourceObserverRngDraws",0),Map.entry("entityDamageReplayed",false),Map.entry("sourceWorldNextTickCompared",false),Map.entry("futureShotRngPredicted",false),Map.entry("nativeReplayReady",false));
    }
    static Map<String,Object> runInWorld(ServerWorld world,Map<String,Object> sample)throws Exception{
        Map<String,Object> source=map(sample.get("ownerState"));UUID uuid=UUID.fromString((String)source.get("uuid"));if(!uuid.toString().equals(sample.get("owner")))throw fail("OWNER_ALIAS");SkeletonEntity owner=new SkeletonEntity(EntityType.SKELETON,world);owner.setUuid(uuid);owner.setAiDisabled(true);owner.setPose(EntityPose.valueOf((String)source.get("pose")));List<?> pos=(List<?>)source.get("position"),box=(List<?>)source.get("box");owner.refreshPositionAndAngles(n(pos,0),n(pos,1),n(pos,2),0,0);owner.setBoundingBox(new Box(n(box,0),n(box,1),n(box,2),n(box,3),n(box,4),n(box,5)));owner.setHealth(((Number)source.get("health")).floatValue());if(!world.spawnEntity(owner))throw fail("OWNER_REGISTER");
        try{ArrowEntity arrow=new ArrowEntity(EntityType.ARROW,world);CombatArrowStepState.restore(arrow,owner,map(sample.get("before")));float health=owner.getHealth();var velocity=owner.getVelocity();arrow.tick();if(owner.getHealth()!=health || !velocity.equals(owner.getVelocity()) || owner.age!=0)throw fail("OWNER_CHANGED_ENTITY_INTERACTION_UNSUPPORTED");return CombatArrowStepState.capture(arrow);}finally{world.removeEntity(owner);if(world.getEntity(uuid)!=null)throw fail("OWNER_CLEANUP");}
    }
    static List<String> differences(Object expected,Object actual){List<String> out=new ArrayList<>();diff(expected,actual,"state",out);return out;}
    private static void diff(Object expected,Object actual,String path,List<String> out){if(out.size()>=8)return;if(expected instanceof Map<?,?> a && actual instanceof Map<?,?> b){for(Object key:a.keySet())diff(a.get(key),b.get(key),path+"/"+key,out);return;}if(expected instanceof List<?> a && actual instanceof List<?> b){if(a.size()!=b.size()){out.add(path+" size "+a.size()+" != "+b.size());return;}for(int i=0;i<a.size();i++)diff(a.get(i),b.get(i),path+"/"+i,out);return;}if(!String.valueOf(expected).equals(String.valueOf(actual)))out.add(path+" expected="+expected+" actual="+actual);}
    private static double n(List<?> values,int i){return ((Number)values.get(i)).doubleValue();}
    private static IllegalStateException fail(String reason){return new IllegalStateException("ARROW_STEP_REPLAY_"+reason);}
}
