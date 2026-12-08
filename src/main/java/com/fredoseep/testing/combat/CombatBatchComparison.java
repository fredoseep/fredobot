package com.fredoseep.testing.combat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Aggregates completed comparisons; never supplies inputs to prediction. */
public final class CombatBatchComparison {
    private final Map<String,Integer> missingShots=new TreeMap<>();
    private final Map<String,Integer> hitOutcomes=new TreeMap<>();
    private final Map<String,Integer> replayRounds=new TreeMap<>(), replayShots=new TreeMap<>();
    private int observedLaunchVelocityInputs;
    private final Deltas launchTicks=new Deltas(), firstHitTicks=new Deltas(), firstHitFlightTicks=new Deltas();
    private final Deltas packetTicks=new Deltas(), firstTravelSteps=new Deltas(), deliveryStepsAfterEmission=new Deltas();
    private final Errors launchVelocity=new Errors(), packetVelocity=new Errors(), clientPosition=new Errors(), serverPosition=new Errors();
    private int roundsCompared, roundsWithoutComparison, roundsWithoutPositionDivergence, unmatchedVelocityPackets;

    public void record(Map<String,?> details){
        var comparison=map(details.get("scriptedActualComparison"));
        if(!Boolean.TRUE.equals(comparison.get("scriptInputVerified")) || !Boolean.TRUE.equals(comparison.get("initialMobPhaseAligned"))){
            roundsWithoutComparison++;
            return;
        }
        roundsCompared++;
        if(comparison.get("firstDivergence") instanceof Map<?,?> first
                && first.get("clientPosition") instanceof Map<?,?> client && client.isEmpty()
                && first.get("serverPreMobPosition") instanceof Map<?,?> server && server.isEmpty())
            roundsWithoutPositionDivergence++;
        clientPosition.add(comparison.get("maxClientPositionError"));
        serverPosition.add(comparison.get("maxServerPositionError"));
        for(Object shooter:list(comparison.get("shotsByShooter"))){
            for(Object shot:list(map(shooter).get("shots")))recordShot(map(shot));
        }
        for(Object packet:list(comparison.get("velocityFeedbackComparison")))recordVelocity(map(packet));
        var replay=map(comparison.get("sameLaunchVelocityReplay"));
        if(replay.get("status") instanceof String status){
            increment(replayRounds,status);
            if(replay.get("observedLaunchVelocityInputs") instanceof Number n)observedLaunchVelocityInputs+=n.intValue();
            for(Object shot:list(replay.get("shots")))if(map(shot).get("status") instanceof String outcome)increment(replayShots,outcome);
        }
    }

    private void recordShot(Map<?,?> shot){
        var a=map(shot.get("actual"));var p=map(shot.get("predicted"));
        if(a.isEmpty() || p.isEmpty()){
            if(!a.isEmpty())increment(missingShots,"actualOnly");
            if(!p.isEmpty())increment(missingShots,"predictedOnly");
            return;
        }
        launchVelocity.add(shot.get("launchVelocityDistance"));
        Long launchDelta=launchTicks.add(a.get("tick"),p.get("tick"));
        var observedHits=list(a.get("acceptedHitTicks"));var predictedHits=list(p.get("acceptedHitTicks"));
        if(observedHits.isEmpty() || predictedHits.isEmpty()){
            increment(hitOutcomes,observedHits.isEmpty()?(predictedHits.isEmpty()?"neitherHit":"predictedOnlyHit"):"actualOnlyHit");
            return;
        }
        increment(hitOutcomes,"bothHit");
        Long hitDelta=firstHitTicks.add(observedHits.get(0),predictedHits.get(0));
        if(hitDelta!=null && launchDelta!=null)firstHitFlightTicks.add(hitDelta-launchDelta);
    }

    private void recordVelocity(Map<?,?> packet){
        var a=map(packet.get("actual"));var p=map(packet.get("predicted"));
        if(a.isEmpty() || p.isEmpty()){
            if(a.isEmpty()!=p.isEmpty())unmatchedVelocityPackets++;
            return;
        }
        packetVelocity.add(packet.get("packetVelocityDifference"));
        Long emissionDelta=packetTicks.add(a.get("emittedWorldTick"),p.get("emittedWorldTick"));
        Long movementDelta=firstTravelSteps.add(map(a.get("firstTravel")).get("step"),map(p.get("firstTravel")).get("step"));
        if(emissionDelta!=null && movementDelta!=null)deliveryStepsAfterEmission.add(movementDelta-emissionDelta);
    }

    public Map<String,Object> report(){
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("schema","fredobot-scripted-combat-batch/1");
        result.put("roundsCompared",roundsCompared);
        result.put("roundsWithoutComparison",roundsWithoutComparison);
        result.put("roundsWithoutPositionDivergence",roundsWithoutPositionDivergence);
        result.put("arrowUnpairedCounts",Map.copyOf(missingShots));
        result.put("pairedArrowHitOutcomes",Map.copyOf(hitOutcomes));
        result.put("predictedMinusActualLaunchTicks",launchTicks.report());
        result.put("predictedMinusActualFirstHitTicks",firstHitTicks.report());
        result.put("predictedMinusActualLaunchToFirstHitTicks",firstHitFlightTicks.report());
        result.put("predictedMinusActualVelocityPacketTicks",packetTicks.report());
        result.put("predictedMinusActualVelocityFirstTravelSteps",firstTravelSteps.report());
        result.put("velocityFirstTravelDeltaMinusPacketTickDelta",deliveryStepsAfterEmission.report());
        result.put("unpairedVelocityPackets",unmatchedVelocityPackets);
        result.put("launchVelocityDistance",launchVelocity.report());
        result.put("packetVelocityDistance",packetVelocity.report());
        result.put("roundMaxClientPositionDistance",clientPosition.report());
        result.put("roundMaxServerPositionDistance",serverPosition.report());
        if(!replayRounds.isEmpty())result.put("sameLaunchVelocityReplay",Map.of("roundStatuses",Map.copyOf(replayRounds),
                "shotStatuses",Map.copyOf(replayShots),"observedLaunchVelocityInputs",observedLaunchVelocityInputs));
        return Map.copyOf(result);
    }

    private static Map<?,?> map(Object value){return value instanceof Map<?,?> m?m:Map.of();}
    private static List<?> list(Object value){return value instanceof List<?> l?l:List.of();}
    private static void increment(Map<String,Integer> counts,String key){counts.merge(key,1,Integer::sum);}
    private static final class Deltas{
        private final Map<String,Integer> counts=new TreeMap<>();
        Long add(Object actual,Object predicted){
            if(!(actual instanceof Number a) || !(predicted instanceof Number p))return null;
            long delta=p.longValue()-a.longValue();add(delta);return delta;
        }
        void add(long delta){increment(counts,Long.toString(delta));}
        Map<String,Integer> report(){return Map.copyOf(counts);}
    }
    private static final class Errors{
        private final List<Double> samples=new ArrayList<>();
        void add(Object raw){
            if(raw instanceof Number n && Double.isFinite(n.doubleValue()) && n.doubleValue()>=0)samples.add(n.doubleValue());
        }
        Map<String,Object> report(){
            if(samples.isEmpty())return Map.of("count",0);
            return Map.of("count",samples.size(),"mean",samples.stream().mapToDouble(Double::doubleValue).average().orElseThrow(),
                    "max",samples.stream().mapToDouble(Double::doubleValue).max().orElseThrow());
        }
    }
}
