package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.map;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Compares an already finished prediction against source observations; never drives the simulation. */
public final class CombatScriptedComparison {
    private static final double POSITION_EPS=1e-4;
    private CombatScriptedComparison(){}

    public static Map<String,Object> compare(Map<String,Object> snapshot,Map<String,Object> prediction){
        Object observed=snapshot.get("observedMobTrace");
        if(!(observed instanceof Map<?,?>) || prediction.isEmpty() || !map(observed).containsKey("scriptStartClientAge"))return Map.of();
        Map<String,Object> journal=CombatMobTraceCodec.expand(map(observed));
        int firstAge=((Number)journal.get("scriptStartClientAge")).intValue();
        long startTick=((Number)map(journal.get("initial")).get("worldTick")).longValue();
        List<Double> script=CombatScriptedTrial.defaultScript();
        if(!CombatSnapshotIO.hash(Map.of("strafe",script)).equals(prediction.get("scriptHash")))throw new IllegalArgumentException("SCRIPTED_COMPARISON_SCRIPT_HASH");

        Map<Integer,Map<String,Object>> client=new TreeMap<>();
        List<?> duplexEvents=(List<?>)map(journal.get("duplex")).get("events");
        for(Object raw:duplexEvents){
            Map<String,Object> event=map(raw);
            if(!"TRAVEL".equals(event.get("kind")))continue;
            int step=((Number)event.get("clientAge")).intValue()-firstAge+1;
            if(step>0 && step<=script.size() && client.putIfAbsent(step,event)!=null)throw new IllegalStateException("SCRIPTED_COMPARISON_DUPLICATE_AGE");
        }
        TreeMap<Long,List<Double>> server=new TreeMap<>();
        Map<Long,Integer> births=new TreeMap<>(),hits=new TreeMap<>();
        List<Map<String,Object>> actualLaunches=new ArrayList<>(),actualHits=new ArrayList<>(),actualFlight=new ArrayList<>();
        Map<Integer,Long> actualMoveArrival=new TreeMap<>();
        Object firstInitialMob=null;
        for(Object raw:(List<?>)journal.get("steps")){
            Map<String,Object> frame=map(raw);
            long tick=((Number)frame.get("worldTick")).longValue();
            server.putIfAbsent(tick,position(map(map(frame.get("playerPacket")).get("motion")).get("position")));
            if(tick==startTick && firstInitialMob==null)firstInitialMob=frame.get("mob");
            births.merge(tick,((List<?>)frame.get("projectileBirths")).size(),Integer::sum);
            for(Object rawBirth:(List<?>)frame.get("projectileBirths")){
                var birth=map(rawBirth);var state=map(birth.get("state"));
                var launch=new LinkedHashMap<>(Map.of("arrow",birth.get("uuid"),"owner",birth.get("owner"),"tick",tick,
                        "position",position(state.get("position")),"velocity",position(map(state.get("motion")).get("velocity"))));
                Double damage=CombatArrowDamageProbe.baseDamage(state);
                if(damage!=null)launch.put("baseDamage",damage);
                actualLaunches.add(Map.copyOf(launch));
            }
            for(Object rawCall:(List<?>)frame.get("playerCalls")){
                var call=map(rawCall);
                if("MOVE_PACKET".equals(call.get("kind")) && call.get("duplexPacketId") instanceof Number id && id.intValue()>0)
                    actualMoveArrival.put(id.intValue(),((Number)call.get("worldTick")).longValue());
            }
            for(Object rawArrow:(List<?>)frame.get("projectileCalls")){
                Map<String,Object> arrow=map(rawArrow),before=map(arrow.get("playerBefore")),after=map(arrow.get("playerAfter"));
                long hitTick=((Number)arrow.get("worldTick")).longValue();
                boolean accepted=f32(after.get("health"))<f32(before.get("health")) || f32(after.get("absorption"))<f32(before.get("absorption"));
                var kinematics=map(arrow.get("before"));
                if(arrow.get("positionInput") instanceof Map<?,?> input){
                    var playerBox=map(input.get("base")).get("box");
                    var velocity=position(map(kinematics.get("motion")).get("velocity"));
                    var sample=new LinkedHashMap<>(CombatArrowClearance.sample(hitTick,
                            position(kinematics.get("position")),velocity,position(playerBox),accepted));
                    if(accepted || ((Number)sample.get("expandedBoxClearance")).doubleValue()==0){
                        var damage=CombatArrowDamageProbe.fromTrace(arrow,kinematics,velocity);
                        if(!damage.isEmpty())sample.put("damageProbe",damage);
                    }
                    actualFlight.add(Map.of("arrow",arrow.get("uuid"),"sample",Map.copyOf(sample),
                            "after",position(map(arrow.get("after")).get("position"))));
                }
                if(accepted){
                    hits.merge(hitTick,1,Integer::sum);
                    actualHits.add(Map.of("arrow",arrow.get("uuid"),"tick",hitTick));
                }
            }
        }
        // The final observed server tick may not have its trailing projectile calls recorded.
        long lastCompleteTick=server.isEmpty()?startTick:server.lastKey()-1;
        Map<String,Object> firstClient=Map.of(),firstServer=Map.of(),firstInput=Map.of(),firstBirth=Map.of(),firstHit=Map.of();
        Map<String,Object> firstTravelVelocity=Map.of();
        int clientPairs=0,serverPairs=0,combatPairs=0,activeInputs=0;
        double maxClient=0,maxServer=0;
        for(int step=1;step<=client.size();step++){
            Map<String,Object> item=client.get(step);
            double expected=script.get(step-1);
            if(item==null){firstInput=Map.of("step",step,"reason","MISSING_CLIENT_AGE");break;}
            List<Double> actual=position(map(item.get("input")).get("vec3"));
            if(actual.get(0)!=expected || actual.get(1)!=0 || actual.get(2)!=0){
                firstInput=Map.of("step",step,"expected",List.of(expected,0.0,0.0),"actual",actual);break;
            }
            if(expected!=0)activeInputs++;
        }
        for(Object raw:(List<?>)prediction.get("trace")){
            Map<String,Object> predicted=map(raw);
            long tick=((Number)predicted.get("tick")).longValue();
            int step=Math.toIntExact(tick-startTick);
            Map<String,Object> actual=client.get(step);
            if(actual!=null){
                List<Double> a=position(map(actual.get("after")).get("position")),p=position(predicted.get("client"));
                double error=distance(a,p);clientPairs++;maxClient=Math.max(maxClient,error);
                if(firstTravelVelocity.isEmpty() && predicted.containsKey("preTravelVelocity")){
                    List<Double> observedVelocity=travelVelocity(actual),predictedVelocity=position(predicted.get("preTravelVelocity"));
                    double velocityError=distance(observedVelocity,predictedVelocity);
                    if(velocityError>POSITION_EPS)firstTravelVelocity=positionDifference(step,tick,predictedVelocity,observedVelocity,velocityError);
                }
                if(firstClient.isEmpty() && error>POSITION_EPS)firstClient=positionDifference(step,tick,p,a,error);
            }
            if(server.containsKey(tick)){
                List<Double> a=server.get(tick),p=position(predicted.get("preMobServer"));
                double error=distance(a,p);serverPairs++;maxServer=Math.max(maxServer,error);
                if(firstServer.isEmpty() && error>POSITION_EPS)firstServer=positionDifference(step,tick,p,a,error);
            }
            if(tick<=lastCompleteTick && server.containsKey(tick)){
                combatPairs++;
                if(firstBirth.isEmpty())firstBirth=countDifference(step,tick,predicted.get("births"),births.getOrDefault(tick,0));
                if(firstHit.isEmpty())firstHit=countDifference(step,tick,predicted.get("hits"),hits.getOrDefault(tick,0));
            }
        }
        Map<String,Object> differences=new LinkedHashMap<>();
        differences.put("clientPosition",firstClient);differences.put("serverPreMobPosition",firstServer);
        differences.put("arrowBirthCount",firstBirth);differences.put("acceptedArrowHitCount",firstHit);
        int firstStep=differences.values().stream().map(CombatRuntimeGraph::map).filter(v->!v.isEmpty())
                .mapToInt(v->((Number)v.get("step")).intValue()).min().orElse(0);
        long comparisonEnd=startTick+Math.min(((Number)prediction.get("steps")).longValue(),lastCompleteTick-startTick);
        Object rawPhase=prediction.get("initialMobTail");
        boolean phaseAligned=rawPhase instanceof Map<?,?> phase && phase.get("tick") instanceof Number t
                && t.longValue()==startTick && phase.get("mobOrder") instanceof List<?> order && order.size()==2
                && order.get(0).equals(firstInitialMob);
        List<Map<String,Object>> predictedLaunches=rows(prediction,"arrowLaunches");
        List<Map<String,Object>> predictedHits=rows(prediction,"arrowHitEvents");
        var predictionFlight=rows(prediction,"arrowFlight");
        List<Object> shotComparison=new ArrayList<>();
        for(Object owner:(List<?>)journal.get("mobs")){
            var actual=arrowsByShooter(owner,actualLaunches,actualHits,comparisonEnd);
            var predicted=arrowsByShooter(owner,predictedLaunches,predictedHits,comparisonEnd);
            List<Object> shots=new ArrayList<>();
            for(int i=0;i<Math.max(actual.size(),predicted.size());i++){
                var a=i<actual.size()?actual.get(i):Map.<String,Object>of();
                var p=i<predicted.size()?predicted.get(i):Map.<String,Object>of();
                var observedFlight=flightFor(a,actualFlight,comparisonEnd);
                var predictedFlight=flightFor(p,predictionFlight,comparisonEnd);
                var actualLosses=CombatArrowDamageProbe.acceptedLosses(observedFlight);
                var predictedLosses=CombatArrowDamageProbe.acceptedLosses(predictedFlight);
                String amountStatus=CombatArrowDamageProbe.amountStatus(ticks(a),actualLosses,ticks(p),predictedLosses);
                Map<String,Object> shot=new LinkedHashMap<>(Map.of("ordinal",i+1,"actual",a,"predicted",p,
                        "actualDamageLosses",actualLosses,"baselineDamageLosses",predictedLosses,"damageAmountStatus",amountStatus));
                if(!a.isEmpty() && !p.isEmpty()){
                    shot.put("predictedMinusActualLaunchTicks",((Number)p.get("tick")).longValue()-((Number)a.get("tick")).longValue());
                    shot.put("launchPositionDistance",distance(position(a.get("position")),position(p.get("position"))));
                    shot.put("launchVelocityDistance",distance(position(a.get("velocity")),position(p.get("velocity"))));
                }
                if(prediction.containsKey("arrowFlight")){
                    if(!observedFlight.isEmpty() || !predictedFlight.isEmpty()){
                        var trajectory=new LinkedHashMap<String,Object>();
                        trajectory.put("actualClosest",closest(observedFlight));
                        trajectory.put("predictedClosest",closest(predictedFlight));
                        if("HIT_TICKS_DIFFER".equals(amountStatus) || "DIFFERS".equals(amountStatus)){
                            trajectory.put("actualTicks",observedFlight);
                            trajectory.put("predictedTicks",predictedFlight);
                        }
                        shot.put("flightComparison",Map.copyOf(trajectory));
                    }
                }
                shots.add(Map.copyOf(shot));
            }
            shotComparison.add(Map.of("shooter",owner,"shots",List.copyOf(shots)));
        }
        return Map.ofEntries(Map.entry("schema","fredobot-scripted-actual-comparison/1"),Map.entry("clientAnchorAge",firstAge),
                Map.entry("initialServerTick",startTick),Map.entry("lastCompleteCombatTick",lastCompleteTick),
                Map.entry("scriptInputVerified",firstInput.isEmpty() && activeInputs==10),Map.entry("activeInputsVerified",activeInputs),
                Map.entry("firstInputMismatch",firstInput),Map.entry("firstDivergence",differences),Map.entry("firstDivergenceStep",firstStep),
                Map.entry("clientPairs",clientPairs),Map.entry("serverPairs",serverPairs),Map.entry("combatPairs",combatPairs),
                Map.entry("positionTolerance",POSITION_EPS),Map.entry("maxClientPositionError",maxClient),Map.entry("maxServerPositionError",maxServer),
                Map.entry("alignClientBy","CLIENT_AGE_OFFSET"),Map.entry("alignServerBy","WORLD_TICK_OFFSET_FIRST_MOB_PRE"),
                Map.entry("initialMobPhaseAligned",phaseAligned),Map.entry("shooterComparisonThroughTick",comparisonEnd),
                Map.entry("shotsByShooter",List.copyOf(shotComparison)),Map.entry("firstPreTravelVelocityDifference",firstTravelVelocity),
                Map.entry("velocityFeedbackComparison",compareVelocityFeedback(duplexEvents,rows(prediction,"velocityFeedback"),firstAge)),
                Map.entry("movePacketPhase",compareMovePhase(duplexEvents,actualMoveArrival,rows(prediction,"moveDelivery"),firstAge)),
                Map.entry("sourceObservationFedIntoPrediction",false));
    }
    static List<Long> ticks(Map<String,Object> shot){
        return ((List<?>)shot.getOrDefault("acceptedHitTicks",List.of())).stream().map(t->((Number)t).longValue()).toList();
    }

    private static List<Map<String,Object>> flightFor(Map<String,Object> shot,List<Map<String,Object>> flight,long end){
        if(shot.isEmpty())return List.of();
        return flight.stream().filter(r->shot.get("arrow").equals(r.get("arrow")))
                .filter(r->((Number)map(r.get("sample")).get("tick")).longValue()<=end)
                .map(r->{var sample=new LinkedHashMap<>(map(r.get("sample")));sample.put("after",r.get("after"));return Map.copyOf(sample);})
                .sorted(Comparator.comparingLong(r->((Number)r.get("tick")).longValue())).toList();
    }
    private static Map<String,Object> closest(List<Map<String,Object>> steps){
        return steps.stream().min(Comparator.comparingDouble(r->((Number)r.get("expandedBoxClearance")).doubleValue())).orElse(Map.of());
    }
    private static List<Map<String,Object>> compareMovePhase(List<?> events,Map<Integer,Long> arrivals,
                                                           List<Map<String,Object>> predicted,int firstAge){
        Map<Integer,Map<String,Object>> byStep=new TreeMap<>();
        for(var row:predicted)byStep.put(((Number)row.get("step")).intValue(),row);
        List<Map<String,Object>> result=new ArrayList<>();
        for(Object raw:events){
            var event=map(raw);
            if(!"SEND".equals(event.get("kind")))continue;
            int step=((Number)event.get("clientAge")).intValue()-firstAge+1;
            var expected=byStep.get(step);
            var packets=(List<?>)event.get("packets");var ids=(List<?>)event.get("ids");
            for(int i=0;i<packets.size();i++){
                var packet=map(packets.get(i));if(!packet.containsKey("position"))continue;
                Long actualTick=arrivals.get(((Number)ids.get(i)).intValue());
                if(actualTick==null)continue;
                var entry=new LinkedHashMap<String,Object>(Map.of("clientStep",step,"actualTick",actualTick,"actualPosition",position(packet.get("position"))));
                if(expected!=null){
                    long predictedTick=((Number)expected.get("tick")).longValue();
                    var predictedPosition=position(expected.get("position"));
                    entry.put("predictedTick",predictedTick);entry.put("predictedPosition",predictedPosition);
                    boolean samePosition=predictedPosition.equals(entry.get("actualPosition"));
                    entry.put("samePosition",samePosition);
                    if(samePosition)entry.put("predictedMinusActualTick",predictedTick-actualTick);
                }
                result.add(Map.copyOf(entry));
            }
        }
        return List.copyOf(result);
    }
    private static List<Double> travelVelocity(Map<String,Object> travel){
        return position(map(map(travel.get("before")).get("velocity")).get("vec3"));
    }
    private static List<Map<String,Object>> compareVelocityFeedback(List<?> events,List<Map<String,Object>> predicted,int firstAge){
        Map<Integer,Map<String,Object>> observed=new LinkedHashMap<>();
        Map<String,Object> awaitingTravel=null;
        for(Object raw:events){
            var event=map(raw);
            switch((String)event.get("kind")){
                case "TRACKING"->{
                    for(Object rawPacket:(List<?>)event.get("packets")){
                        var packet=map(rawPacket);
                        int id=((Number)packet.get("id")).intValue();
                        observed.put(id,new LinkedHashMap<>(Map.of("id",id,"emittedWorldTick",event.get("worldTick"),
                                "packed",packet.get("packed"),"status","RECEIVE_NOT_OBSERVED")));
                    }
                }
                case "VELOCITY"->{
                    if(!(event.get("serverVelocityId") instanceof Number id))continue;
                    var packet=observed.get(id.intValue());
                    if(packet==null)continue;
                    if(awaitingTravel!=null)awaitingTravel.put("status","SUPERSEDED_BEFORE_TRAVEL");
                    packet.put("status","TRAVEL_NOT_OBSERVED");
                    if(event.get("clientAge") instanceof Number age)packet.put("receivedClientAge",age.intValue());
                    packet.put("appliedVelocity",position(map(map(event.get("after")).get("velocity")).get("vec3")));
                    awaitingTravel=packet;
                }
                case "TRAVEL"->{
                    if(awaitingTravel==null)continue;
                    int age=((Number)event.get("clientAge")).intValue();
                    var velocity=travelVelocity(event);
                    List<Double> packetVelocity=((List<?>)awaitingTravel.get("packed")).stream()
                            .map(v->CombatMovementChain.deadzone(((Number)v).intValue()/8000.0)).toList();
                    awaitingTravel.put("firstTravel",Map.of("step",age-firstAge+1,"clientAge",age,"velocity",velocity,
                            "matchesPacketAfterDeadzone",distance(packetVelocity,velocity)<=1e-8));
                    awaitingTravel.put("status","TRAVEL_OBSERVED");
                    awaitingTravel=null;
                }
                default->{}
            }
        }
        var actual=List.copyOf(observed.values());
        List<Map<String,Object>> result=new ArrayList<>();
        for(int i=0;i<Math.max(actual.size(),predicted.size());i++){
            var a=i<actual.size()?Map.copyOf(actual.get(i)):Map.<String,Object>of();
            var p=i<predicted.size()?predicted.get(i):Map.<String,Object>of();
            Map<String,Object> row=new LinkedHashMap<>(Map.of("ordinal",i+1,"actual",a,"predicted",p));
            if(!a.isEmpty() && !p.isEmpty()){
                List<Double> av=position(a.get("packed")),pv=position(p.get("packed"));
                row.put("packedVelocityMatches",av.equals(pv));
                row.put("packetVelocityDifference",distance(av,pv)/8000.0);
                if(a.get("firstTravel") instanceof Map<?,?> at && p.get("firstTravel") instanceof Map<?,?> pt && !at.isEmpty() && !pt.isEmpty())
                    row.put("predictedMinusActualFirstTravelSteps",((Number)pt.get("step")).intValue()-((Number)at.get("step")).intValue());
            }
            result.add(Map.copyOf(row));
        }
        return List.copyOf(result);
    }

    private static List<Map<String,Object>> rows(Map<String,Object> report,String key){
        return ((List<?>)report.getOrDefault(key,List.of())).stream().map(CombatRuntimeGraph::map).toList();
    }
    private static List<Map<String,Object>> arrowsByShooter(Object owner,List<Map<String,Object>> launches,
                                                             List<Map<String,Object>> hits,long through){
        return launches.stream().filter(row->owner.equals(row.get("owner")) && ((Number)row.get("tick")).longValue()<=through)
                .map(row->{
                    var shot=new LinkedHashMap<>(row);
                    shot.remove("owner");
                    shot.put("acceptedHitTicks",hits.stream().filter(hit->row.get("arrow").equals(hit.get("arrow")))
                            .map(hit->((Number)hit.get("tick")).longValue()).filter(tick->tick<=through).sorted().toList());
                    return Map.copyOf(shot);
                }).toList();
    }
    private static Map<String,Object> countDifference(int step,long tick,Object prediction,int actual){
        int predicted=((Number)prediction).intValue();
        return actual==predicted?Map.of():Map.of("step",step,"tick",tick,"predicted",predicted,"actual",actual);
    }
    private static Map<String,Object> positionDifference(int step,long tick,List<Double> predicted,List<Double> actual,double delta){
        return Map.of("step",step,"tick",tick,"predicted",predicted,"actual",actual,"distance",delta);
    }
    private static List<Double> position(Object raw){
        List<?> v=(List<?>)raw;
        return v.stream().map(o->o instanceof Number n?n.doubleValue():CombatArrowStepState.f64(o)).toList();
    }
    private static double distance(List<Double> a,List<Double> b){
        return Math.hypot(Math.hypot(a.get(0)-b.get(0),a.get(1)-b.get(1)),a.get(2)-b.get(2));
    }
    private static float f32(Object value){
        return (float)CombatArrowStepState.scalar(value,float.class);
    }
}
