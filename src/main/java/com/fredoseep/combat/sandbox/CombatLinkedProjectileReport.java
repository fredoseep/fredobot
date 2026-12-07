package com.fredoseep.combat.sandbox;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Bounded detached journal contract. No Minecraft classes or simulation side effects. */
public final class CombatLinkedProjectileReport {
    private CombatLinkedProjectileReport(){}
    public static boolean enabled(Map<String,Object> journal){return "SPAWN_STATE_AND_CONTINUOUS_TICK/1".equals(journal.get("projectileCapture"));}
    public static Map<String,Object> expected(Map<String,Object> journal){
        boolean linked=enabled(journal);if(journal.containsKey("projectileCapture") && !linked)throw fail("CAPTURE_VERSION");
        int calls=0,births=0,feedback=0,hits=0;List<Object> rows=new ArrayList<>();Map<String,Long> lastTick=new HashMap<>();Set<String> ended=new HashSet<>();
        if(linked)for(Object raw:(List<?>)journal.get("steps")){Map<String,Object> frame=map(raw);long tick=((Number)frame.get("worldTick")).longValue();List<?> events=(List<?>)frame.get("projectileCalls"),spawns=(List<?>)frame.get("projectileBirths");if(events.size()>8 || spawns.size()>8)throw fail("FRAME_LIMIT");List<Object> callbacks=new ArrayList<>();
            for(Object item:events){Map<String,Object> event=map(item);String id=(String)event.get("uuid");long t=((Number)event.get("worldTick")).longValue();Long previous=lastTick.get(id);if(previous==null || ended.contains(id) || t!=previous+1 || t>tick)throw fail("CALL_ORDER "+id);lastTick.put(id,t);calls++;callbacks.addAll((List<?>)event.get("callbacks"));if(removed(map(event.get("after"))))ended.add(id);if(!map(event.get("playerBefore")).get("health").equals(map(event.get("playerAfter")).get("health")) || !map(event.get("playerBefore")).get("absorption").equals(map(event.get("playerAfter")).get("absorption")))hits++;}
            if(!CombatSnapshotIO.hash(Map.of("events",callbacks)).equals(CombatSnapshotIO.hash(Map.of("events",frame.get("externalAttacks")))))throw fail("EXTERNAL_FEEDBACK_NOT_FROM_ARROW_CALLS");feedback+=callbacks.size();
            if(spawns.size()!=((List<?>)frame.get("emissions")).size())throw fail("BIRTH_EMISSION_COUNT");for(Object item:spawns){Map<String,Object> birth=map(item);String id=(String)birth.get("uuid");UUID.fromString(id);if(!frame.get("mob").equals(birth.get("owner")) || lastTick.putIfAbsent(id,tick)!=null)throw fail("BIRTH_IDENTITY");births++;}
            rows.add(Map.of("sequence",frame.get("sequence"),"calls",events,"births",spawns));if(calls>128 || births>8)throw fail("TOTAL_LIMIT");
        }
        return Map.ofEntries(Map.entry("arrowTrackingSchedule",linked?"VANILLA_PRE_ENTITY_TICK":"INACTIVE"),Map.entry("arrowTrackingPacketsDiscarded",true),Map.entry("arrowTrackingScalarPatches",0),Map.entry("linkedProjectilesCompared",linked),Map.entry("nativeArrowTickCalls",calls),Map.entry("sourceArrowBirthFixtures",births),Map.entry("nativeOwnerFeedbackCalls",feedback),Map.entry("arrowPlayerDamageCalls",hits),Map.entry("interCallArrowStateRestores",0),Map.entry("recordedOwnerCallbacksApplied",!linked),Map.entry("sourceArrowLaunchStateInput",linked),Map.entry("projectileFutureStateCompared",linked && calls>0),Map.entry("futureShotRngPredicted",false),Map.entry("linkedProjectileTraceHash",CombatSnapshotIO.hash(Map.of("rows",rows))));
    }
    static boolean removed(Map<String,Object> state){return Boolean.TRUE.equals(map(state.get("scalars")).get("net.minecraft.entity.Entity#removed"));}
    @SuppressWarnings("unchecked")private static Map<String,Object> map(Object value){if(!(value instanceof Map<?,?>))throw fail("MAP");return (Map<String,Object>)value;}
    private static IllegalStateException fail(String reason){return new IllegalStateException("LINKED_PROJECTILE_"+reason);}
}
