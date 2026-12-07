package com.fredoseep.combat.sandbox;

import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;

/** JDK-only validation of a deliberately controlled worker experiment, not source replay. */
public final class CombatCoupledContract {
    private CombatCoupledContract(){}
    public static final int TICKS=100;
    public static final String SCHEDULE="PLAYER_TICK_BASE_TRAVEL_THEN_MOBS_UUID_THEN_PREEXISTING_ARROWS_UUID";
    public static Map<String,Object> spec(){return Map.of("schema","fredobot-coupled-fixture/1","ticks",TICKS,"mobCount",2,"playerMaxHealth",40,"seed",190001L,"bounds",List.of(-24,0,-24,24,10,24),"schedule",SCHEDULE,"input","FIRST_20_TICKS_STRAFE_0_2_THEN_ZERO","arrowFactory","OWNED_SEEDED_PLAIN_ARROW_BEFORE_NATIVE_ENCHANTMENT_AND_AIM");}
    public static void verify(Map<String,Object> r){
        if(!"fredobot-coupled-trial/1".equals(r.get("schema")) || !CombatSnapshotIO.hash(spec()).equals(r.get("specHash")) || !SCHEDULE.equals(r.get("schedule")))throw fail("SPEC");
        if(n(r,"ticks")!=TICKS || n(r,"playerTickCalls")!=TICKS || n(r,"playerBaseTickCalls")!=TICKS || n(r,"playerTravelCalls")!=TICKS || n(r,"mobTickCalls")!=TICKS*2 || n(r,"arrowTickCalls")<1 || n(r,"arrowsLaunched")<2 || n(r,"shootersObserved")!=2 || n(r,"acceptedPlayerHits")<1 || n(r,"interTickStateRestores")!=0 || n(r,"serverWorldTickCalls")!=0)throw fail("COVERAGE");
        if(!(r.get("steps") instanceof List<?> rows) || rows.size()!=TICKS || !CombatSnapshotIO.hash(Map.of("steps",rows)).equals(r.get("traceHash")))throw fail("TRACE");
        Set<String> arrows=new HashSet<>(),shooters=new HashSet<>();int arrowCalls=0,impacts=0,discards=0;
        for(int i=0;i<TICKS;i++){
            Map<String,Object> row=map(rows.get(i));if(n(row,"tick")!=i+1 || !(row.get("mobs") instanceof List<?> mobs) || mobs.size()!=2 || !(row.get("arrows") instanceof List<?> projectiles) || !(row.get("impacts") instanceof List<?> damage))throw fail("STEP_ORDER");
            for(Object raw:mobs)if(n(map(raw),"age")!=i+1)throw fail("MOB_AGE");
            for(Object raw:projectiles){Map<String,Object> arrow=map(raw);arrows.add((String)arrow.get("uuid"));shooters.add((String)arrow.get("owner"));}
            for(Object raw:damage){Map<String,Object> hit=map(raw);if(!(((Number)hit.get("healthAfter")).doubleValue()<((Number)hit.get("healthBefore")).doubleValue() || ((Number)hit.get("absorptionAfter")).doubleValue()<((Number)hit.get("absorptionBefore")).doubleValue()))throw fail("IMPACT_WITHOUT_DAMAGE");if(!arrows.contains(hit.get("arrow")))throw fail("UNOBSERVED_HIT_ARROW");}
            arrowCalls+=n(row,"arrowTickCalls");discards+=n(row,"boundaryDiscards");impacts+=damage.size();
        }
        if(arrows.size()!=n(r,"arrowsLaunched") || shooters.size()!=n(r,"shootersObserved") || impacts!=n(r,"acceptedPlayerHits") || arrowCalls!=n(r,"arrowTickCalls") || discards!=n(r,"boundaryArrowDiscards"))throw fail("TRACE_COUNTERS");
        List<?> moved=(List<?>)map(map(rows.get(19)).get("player")).get("position");double dx=((Number)moved.get(0)).doubleValue()-.5,dz=((Number)moved.get(2)).doubleValue()-.5;if(dx*dx+dz*dz<0.0001)throw fail("PLAYER_INPUT_DID_NOT_MOVE");

        for(String flag:List.of("trialCompleted","continuousStateCarried","nativeAiUsed","nativeArrowCollisionAndDamageUsed","ownedSeededArrowFactory","temporaryTicketsReleased","entityCleanupVerified","clockCleanupVerified"))if(!Boolean.TRUE.equals(r.get(flag)))throw fail("FLAG "+flag);
        for(String flag:List.of("restoredSourceActors","sourceFutureTicksCompared","fullClientTickCompared","fullWorldTickCompared","sourceProjectileRngPredicted","nativeReplayReady"))if(!Boolean.FALSE.equals(r.get(flag)))throw fail("SCOPE "+flag);
        if(n(r,"sourceObserverWrites")!=0 || n(r,"sourceObserverRngDraws")!=0)throw fail("SOURCE_WRITES");
    }
    @SuppressWarnings("unchecked")private static Map<String,Object> map(Object value){if(!(value instanceof Map<?,?>))throw fail("MAP");return (Map<String,Object>)value;}
    private static int n(Map<String,Object> r,String k){if(!(r.get(k) instanceof Number n) || n.doubleValue()!=n.intValue())throw fail("INTEGER "+k);return n.intValue();}
    private static IllegalStateException fail(String reason){return new IllegalStateException("COUPLED_TRIAL_REPORT_"+reason);}
}
