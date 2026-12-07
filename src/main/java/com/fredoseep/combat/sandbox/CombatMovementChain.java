package com.fredoseep.combat.sandbox;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** JDK-only source-derived contract for consecutive dry travel calls, not whole client ticks. */
public final class CombatMovementChain {
    private CombatMovementChain(){}
    public static double deadzone(double value){return Math.abs(value)<0.003?0.0:value;}
    public static Map<String,Object> boundary(Map<String,Object> previous){
        List<?> velocity=list(map(previous.get("velocity")).get("vec3"));
        Map<String,Object> result=new TreeMap<>(previous);result.put("velocity",Map.of("vec3",velocity.stream().map(v->deadzone(((Number)v).doubleValue())).toList()));return result;
    }
    public static Map<String,Object> expected(Map<String,Object> journal){
        CombatMovementReport.expected(journal);List<?> frames=list(journal.get("clientTravel"));List<Object> rows=new ArrayList<>();Map<String,Object> previous=null,first=null;int age=-1,clamps=0,terrainInstalls=0;String terrainHash="";
        for(Object raw:frames){Map<String,Object> frame=map(raw),before=map(frame.get("before")),motion=map(before.get("motion"));int current=((Number)frame.get("clientAge")).intValue();String nextTerrainHash=CombatSnapshotIO.hash(map(frame.get("terrain")));if(!nextTerrainHash.equals(terrainHash)){terrainInstalls++;terrainHash=nextTerrainHash;}
            if(first==null)first=frame;else{
                if(current!=age+1 || !first.get("uuid").equals(frame.get("uuid")) || !first.get("dimension").equals(frame.get("dimension")))throw fail("NONCONSECUTIVE_CLIENT_CALLS");
                Map<String,Object> predicted=boundary(previous);
                if(!same(predicted,motion))throw fail("UNMODELED_BETWEEN_TRAVEL_CHANGE age="+current);
                if(!same(previous,predicted))clamps++;
                Map<String,Object> initial=map(first.get("before"));for(String key:List.of("loadout","abilities"))if(!same(map(initial.get(key)),map(before.get(key))))throw fail("CONTEXT_CHANGED "+key+" age="+current);
            }
            if(!Boolean.FALSE.equals(map(before.get("action")).get("usingItem")))throw fail("ITEM_USE_UNSUPPORTED");
            previous=map(frame.get("after"));age=current;rows.add(Map.of("clientAge",current,"beforeHash",CombatSnapshotIO.hash(motion),"afterHash",CombatSnapshotIO.hash(previous),"inputHash",CombatSnapshotIO.hash(map(frame.get("input")))));
        }
        Map<String,Object> terrain=frames.isEmpty()?Map.of():terrain(frames);
        Map<String,Object> report=new LinkedHashMap<>(Map.ofEntries(Map.entry("schema","fredobot-movement-chain-report/1"),Map.entry("scope","CONSECUTIVE_DRY_TRAVEL_WITH_LIVING_VELOCITY_DEADZONE"),Map.entry("clientTravelCount",frames.size()),Map.entry("initialRestoreCount",frames.isEmpty()?0:1),Map.entry("interFrameStateRestores",0),Map.entry("deadzoneTransitions",clamps),Map.entry("rows",rows),Map.entry("projectionHash",CombatSnapshotIO.hash(Map.of("rows",rows))),Map.entry("terrainHash",CombatSnapshotIO.hash(terrain)),Map.entry("terrainPolicy","STATIC_OVERLAP_CHECK_SKIP_IDENTICAL_VIEWS"),Map.entry("terrainViewsInstalled",terrainInstalls),Map.entry("sourceTravelChainCompared",!frames.isEmpty()),Map.entry("continuousMotionCarried",!frames.isEmpty()),Map.entry("recordedInputsReplayed",true),Map.entry("sourceObserverWrites",0),Map.entry("sourceObserverRngDraws",0),Map.entry("fullClientTickCompared",false),Map.entry("fullWorldTickCompared",false),Map.entry("movementPacketPolicyReplayed",false),Map.entry("mobAiCoupled",false),Map.entry("nativeReplayReady",false)));report.putAll(CombatClientPacketPolicy.expected(journal));return Map.copyOf(report);
    }
    /** Audit static observed cells. Unobserved corners of the union are never installed as air. */
    public static Map<String,Object> terrain(List<?> frames){
        Map<List<Integer>,Object> known=new LinkedHashMap<>();int[] union={Integer.MAX_VALUE,Integer.MAX_VALUE,Integer.MAX_VALUE,Integer.MIN_VALUE,Integer.MIN_VALUE,Integer.MIN_VALUE};
        for(Object raw:frames){Map<String,Object> t=map(map(raw).get("terrain"));if(!"Y_Z_X".equals(t.get("cellOrder")))throw fail("TERRAIN_ORDER");List<?> b=list(t.get("bounds")),palette=list(t.get("terrainPalette")),cells=list(t.get("cells"));if(b.size()!=6)throw fail("TERRAIN_BOUNDS");int[] bounds=new int[6];for(int i=0;i<6;i++)bounds[i]=integer(b.get(i));int count=volume(bounds);if(cells.size()!=count || palette.isEmpty() || palette.size()>4096)throw fail("TERRAIN_LAYOUT");for(int i=0;i<3;i++){union[i]=Math.min(union[i],bounds[i]);union[i+3]=Math.max(union[i+3],bounds[i+3]);}volume(union);
            int index=0;for(int y=bounds[1];y<=bounds[4];y++)for(int z=bounds[2];z<=bounds[5];z++)for(int x=bounds[0];x<=bounds[3];x++){int id=integer(cells.get(index++));if(id<0 || id>=palette.size())throw fail("TERRAIN_INDEX");Object state=palette.get(id),old=known.putIfAbsent(List.of(x,y,z),state);if(old!=null && !old.equals(state))throw fail("TERRAIN_CHANGED "+x+","+y+","+z);}
        }
        if(frames.isEmpty())throw fail("NO_TERRAIN");int count=volume(union);List<Object> observations=new ArrayList<>();
        for(int y=union[1];y<=union[4];y++)for(int z=union[2];z<=union[5];z++)for(int x=union[0];x<=union[3];x++){Object state=known.get(List.of(x,y,z));if(state!=null)observations.add(Map.of("position",List.of(x,y,z),"state",state));}
        return Map.of("bounds",List.of(union[0],union[1],union[2],union[3],union[4],union[5]),"observations",observations,"unknownEnvelopeCells",count-known.size(),"unknownPolicy","REJECT_OUTSIDE_CURRENT_OBSERVED_VIEW");
    }

    private static int volume(int[] b){if(b[0]<-30000000 || b[3]>30000000 || b[2]<-30000000 || b[5]>30000000 || b[1]<0 || b[4]>255)throw fail("TERRAIN_RANGE");long volume=1;for(int i=0;i<3;i++){long size=(long)b[i+3]-b[i]+1;if(size<1 || size>65536)throw fail("TERRAIN_RANGE");volume*=size;if(volume>65536)throw fail("TERRAIN_VOLUME");}return (int)volume;}
    private static int integer(Object v){if(!(v instanceof Number n) || n.doubleValue()!=n.intValue())throw fail("INTEGER_REQUIRED");return n.intValue();}
    private static boolean same(Map<String,Object> a,Map<String,Object> b){return CombatSnapshotIO.hash(a).equals(CombatSnapshotIO.hash(b));}
    @SuppressWarnings("unchecked")private static Map<String,Object> map(Object v){if(!(v instanceof Map<?,?>))throw fail("MAP_REQUIRED");return (Map<String,Object>)v;}
    private static List<?> list(Object v){if(!(v instanceof List<?> a))throw fail("LIST_REQUIRED");return a;}
    private static IllegalStateException fail(String reason){return new IllegalStateException("MOVEMENT_CHAIN_"+reason);}
}
