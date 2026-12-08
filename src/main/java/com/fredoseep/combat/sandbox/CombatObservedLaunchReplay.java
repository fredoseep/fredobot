package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.map;
import static com.fredoseep.combat.sandbox.CombatScriptedComparison.ticks;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.util.math.Vec3d;

/** Diagnostic only: run native combat again with recorded launch inputs at matched launches. */
public final class CombatObservedLaunchReplay {
    private static final double ORIGIN_TOLERANCE=1e-4;
    private CombatObservedLaunchReplay(){}

    private record ShotKey(UUID owner,int ordinal){}
    private record Launch(long tick,Vec3d position,Vec3d velocity,Double baseDamage){}
    private record Pair(ShotKey key,Launch actual,List<Long> actualHits,List<Long> predictedHits,
                        List<Map<String,Object>> actualLosses,List<Map<String,Object>> baselineLosses){}

    static final class Plan {
        private final Map<ShotKey,Launch> launches;
        private final boolean matchDamage;
        private final Map<UUID,Integer> ordinals=new HashMap<>();
        private final Map<ShotKey,String> applied=new HashMap<>();

        private Plan(Map<ShotKey,Launch> launches,boolean matchDamage){
            this.launches=Map.copyOf(launches);
            this.matchDamage=matchDamage;
        }

        int appliedCount(){return applied.size();}

        void atLaunch(ArrowEntity arrow,UUID owner,long tick){
            ShotKey key=new ShotKey(owner,ordinals.merge(owner,1,Integer::sum));
            Launch actual=launches.get(key);
            if(actual==null || actual.tick()!=tick
                    || !(arrow.getPos().squaredDistanceTo(actual.position())<=ORIGIN_TOLERANCE*ORIGIN_TOLERANCE))return;
            arrow.setVelocity(actual.velocity());
            if(matchDamage)arrow.setDamage(actual.baseDamage());
            applied.put(key,arrow.getUuid().toString());
        }
    }

    public static Map<String,Object> compare(Map<String,Object> snapshot,Map<String,Object> baseline)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw new IllegalStateException("OBSERVED_LAUNCH_REPLAY_REQUIRES_WORKER");
        if(!Boolean.TRUE.equals(baseline.get("scriptInputVerified")))return status("SCRIPT_NOT_VERIFIED");
        List<Pair> pairs=new ArrayList<>();
        Map<ShotKey,Launch> inputs=new LinkedHashMap<>();
        int mismatches=0,unpairedHitDifferences=0,unpairedDamageDifferences=0;
        for(Object group:(List<?>)baseline.get("shotsByShooter")){
            var shooter=map(group);
            UUID owner=UUID.fromString((String)shooter.get("shooter"));
            for(Object row:(List<?>)shooter.get("shots")){
                var shot=map(row);
                var actual=map(shot.get("actual"));
                var predicted=map(shot.get("predicted"));
                List<Long> actualHits=ticks(actual),predictedHits=ticks(predicted);
                var actualLosses=losses(shot,"actualDamageLosses");
                var baselineLosses=losses(shot,"baselineDamageLosses");
                boolean hitDiffers=!actualHits.equals(predictedHits);
                boolean amountDiffers="DIFFERS".equals(CombatArrowDamageProbe.amountStatus(actualHits,actualLosses,predictedHits,baselineLosses));
                if(hitDiffers || amountDiffers)mismatches++;
                if(!matchingLaunch(shot,actual,predicted)){
                    if(hitDiffers)unpairedHitDifferences++;
                    if(amountDiffers)unpairedDamageDifferences++;
                    continue;
                }
                ShotKey key=new ShotKey(owner,((Number)shot.get("ordinal")).intValue());
                Launch launch=new Launch(((Number)actual.get("tick")).longValue(),vector(actual.get("position")),vector(actual.get("velocity")),damage(actual.get("baseDamage")));
                inputs.put(key,launch);
                pairs.add(new Pair(key,launch,actualHits,predictedHits,actualLosses,baselineLosses));
            }
        }
        if(mismatches==0)return status("NOT_NEEDED");
        if(mismatches==unpairedHitDifferences+unpairedDamageDifferences)
            return Map.of("status","NO_MATCHING_LAUNCH","diagnosticOnly",true,"observedLaunchVelocityInputs",0,
                    "unpairedHitDifferences",unpairedHitDifferences,"unpairedDamageAmountDifferences",unpairedDamageDifferences);

        var checkpoint=map(snapshot.get("observedMobTrace"));
        var velocityPlan=new Plan(inputs,false);
        var result=CombatScriptedTrial.replayObservedLaunchInputs(checkpoint,velocityPlan);
        var velocity=report(baseline,pairs,unpairedHitDifferences,unpairedDamageDifferences,velocityPlan,result);
        if(!((List<?>)velocity.get("shots")).stream().map(CombatRuntimeGraph::map)
                .anyMatch(s->"STILL_DIFFERS".equals(s.get("status")) || "DIFFERS".equals(s.get("damageAmountStatus"))))
            return velocity;
        var combined=new LinkedHashMap<>(velocity);
        Map<String,Object> damageReplay;
        if(inputs.values().stream().anyMatch(launch->launch.baseDamage()==null)){
            damageReplay=Map.of("status","MISSING_BASE_DAMAGE","diagnosticOnly",true);
        }else{
            try{
                var damagePlan=new Plan(inputs,true);
                var damageResult=CombatScriptedTrial.replayObservedLaunchInputs(checkpoint,damagePlan);
                damageReplay=report(baseline,pairs,unpairedHitDifferences,unpairedDamageDifferences,damagePlan,damageResult);
            }catch(InterruptedException interrupted){
                throw interrupted;
            }catch(Exception e){
                System.err.println("[FredoShadow] DAMAGE_REPLAY_ERROR "+e);
                damageReplay=Map.of("status","REPLAY_ERROR","diagnosticOnly",true,"errorType",e.getClass().getSimpleName());
            }
        }
        combined.put("sameLaunchVelocityAndDamageReplay",damageReplay);
        return Map.copyOf(combined);
    }

    private static Map<String,Object> report(Map<String,Object> baseline,List<Pair> pairs,int unpairedHitDifferences,int unpairedDamageDifferences,
                                             Plan plan,Map<String,Object> result){
        long baselineThrough=((Number)baseline.get("shooterComparisonThroughTick")).longValue();
        long replayThrough=((Number)baseline.get("initialServerTick")).longValue()+((Number)result.get("steps")).longValue();
        long through=Math.min(baselineThrough,replayThrough);
        List<Map<String,Object>> events=((List<?>)result.get("arrowHitEvents")).stream().map(CombatRuntimeGraph::map).toList();
        var flight=((List<?>)result.get("arrowFlight")).stream().map(CombatRuntimeGraph::map).toList();
        List<Object> rows=new ArrayList<>();
        for(Pair pair:pairs){
            Map<String,Object> row=new LinkedHashMap<>(Map.of("shooter",pair.key().owner().toString(),"ordinal",pair.key().ordinal(),
                    "launchTick",pair.actual().tick(),"baselineHitTicks",pair.predictedHits(),"actualHitTicks",pair.actualHits(),
                    "actualDamageLosses",pair.actualLosses(),"baselineDamageLosses",pair.baselineLosses()));
            String arrow=plan.applied.get(pair.key());
            if(arrow==null){
                row.put("status","LAUNCH_NOT_REPLAYED");
            }else{
                List<Long> replayHits=events.stream().filter(hit->arrow.equals(hit.get("arrow")))
                        .map(hit->((Number)hit.get("tick")).longValue()).filter(tick->tick<=through).sorted().toList();
                row.put("replayHitTicks",replayHits);
                var samples=flight.stream().filter(step->arrow.equals(step.get("arrow"))).map(step->map(step.get("sample")))
                        .filter(sample->((Number)sample.get("tick")).longValue()<=through).toList();
                samples.stream().min(Comparator.comparingDouble(sample->((Number)sample.get("expandedBoxClearance")).doubleValue()))
                        .ifPresent(sample->row.put("replayClosest",Map.of("tick",sample.get("tick"),
                                "expandedBoxClearance",sample.get("expandedBoxClearance"))));
                var probes=samples.stream().filter(sample->sample.containsKey("damageProbe"))
                        .map(sample->Map.of("tick",sample.get("tick"),"acceptedDamage",sample.get("acceptedDamage"),
                                "inputs",sample.get("damageProbe"))).toList();
                if(!probes.isEmpty())row.put("replayDamageProbes",probes);
                var replayLosses=CombatArrowDamageProbe.acceptedLosses(samples);
                row.put("replayDamageLosses",replayLosses);
                row.put("damageAmountStatus",through<baselineThrough?"SHORTER_WINDOW":
                        CombatArrowDamageProbe.amountStatus(pair.actualHits(),pair.actualLosses(),replayHits,replayLosses));
                row.put("status",through<baselineThrough?"SHORTER_WINDOW":!replayHits.equals(pair.actualHits())?"STILL_DIFFERS":
                        pair.actualHits().equals(pair.predictedHits())?"ALREADY_MATCHED":"MATCHED_AFTER_OVERRIDE");
            }
            rows.add(Map.copyOf(row));
        }
        return Map.of("status","COMPARED","diagnosticOnly",true,"observedLaunchVelocityInputs",plan.appliedCount(),
                "observedLaunchBaseDamageInputs",plan.matchDamage?plan.appliedCount():0,"baselineThroughTick",baselineThrough,"comparedThroughTick",through,"unpairedHitDifferences",unpairedHitDifferences,
                "unpairedDamageAmountDifferences",unpairedDamageDifferences,
                "shots",List.copyOf(rows));
    }

    private static boolean matchingLaunch(Map<String,Object> shot,Map<String,Object> actual,Map<String,Object> predicted){
        return !actual.isEmpty() && !predicted.isEmpty()
                && ((Number)shot.get("predictedMinusActualLaunchTicks")).longValue()==0
                && ((Number)shot.get("launchPositionDistance")).doubleValue()<=ORIGIN_TOLERANCE;
    }
    private static Map<String,Object> status(String value){return Map.of("status",value,"diagnosticOnly",true,"observedLaunchVelocityInputs",0);}
    private static List<Map<String,Object>> losses(Map<String,Object> shot,String key){
        return ((List<?>)shot.getOrDefault(key,List.of())).stream().map(CombatRuntimeGraph::map).toList();
    }
    private static Double damage(Object raw){
        if(!(raw instanceof Number n) || !Double.isFinite(n.doubleValue()) || n.doubleValue()<0)return null;
        return n.doubleValue();
    }
    private static Vec3d vector(Object raw){
        var v=(List<?>)raw;
        double x=((Number)v.get(0)).doubleValue(),y=((Number)v.get(1)).doubleValue(),z=((Number)v.get(2)).doubleValue();
        if(!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z))throw new IllegalArgumentException("INVALID_RECORDED_LAUNCH_VECTOR");
        return new Vec3d(x,y,z);
    }
}
