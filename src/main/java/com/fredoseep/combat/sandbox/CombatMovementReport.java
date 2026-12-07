package com.fredoseep.combat.sandbox;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** JDK-only independently recomputable transport evidence; no Minecraft callbacks. */
public final class CombatMovementReport {
    private CombatMovementReport(){}
    public static Map<String,Object> expected(Map<String,Object> journal){
        if(!"fredobot-movement-capture/1".equals(journal.get("schema")) || number(journal,"sourceObserverWrites")!=0 || number(journal,"sourceObserverRngDraws")!=0 || !list(journal.get("issues")).isEmpty())throw new IllegalStateException("MOVEMENT_CAPTURE_INVALID");
        List<?> clients=list(journal.get("clientTravel")),moves=list(journal.get("serverMoves")),packets=list(journal.get("packets")),velocities=list(journal.get("velocityPackets"));if(clients.size()>24 || moves.size()>32 || packets.size()>64 || velocities.size()>1)throw new IllegalStateException("MOVEMENT_CAPTURE_LIMIT");
        List<Object> rows=new ArrayList<>(),links=new ArrayList<>();Map<String,Object> positions=new LinkedHashMap<>();int age=-1;
        for(Object raw:clients){Map<String,Object> sample=map(raw);int next=number(sample,"clientAge");if(next<=age || !"CLIENT_TRAVEL".equals(sample.get("kind")))throw new IllegalStateException("MOVEMENT_CLIENT_ORDER");age=next;rows.add(row(sample));positions.putIfAbsent(position(map(sample.get("after")).get("position")),sample.get("clientAge"));}
        Map<Integer,Map<String,Object>> packetIndex=new LinkedHashMap<>();int sequence=0;
        for(Object raw:packets){Map<String,Object> packet=map(raw);int next=number(packet,"sequence");if(next<=sequence)throw new IllegalStateException("MOVEMENT_PACKET_ORDER");sequence=next;packetIndex.put(next,packet);Object clientAge=positions.get(position(packet.get("position")));if(Boolean.TRUE.equals(packet.get("positionChanged")) && clientAge!=null)links.add(Map.of("packetSequence",next,"clientAge",clientAge,"worldTick",packet.get("worldTick"),"accepted",position(packet.get("position")).equals(position(packet.get("afterPosition")))));}
        for(Object raw:moves){Map<String,Object> sample=map(raw);if(!"SERVER_COLLISION_MOVE".equals(sample.get("kind")) || !packetIndex.containsKey(number(sample,"packetSequence")))throw new IllegalStateException("MOVEMENT_MOVE_PACKET_BINDING");rows.add(row(sample));}
        for(Object raw:velocities){Map<String,Object> v=map(raw);List<?> packed=list(v.get("packed"));if(packed.size()!=3)throw new IllegalStateException("MOVEMENT_VELOCITY_LAYOUT");List<Object> expected=new ArrayList<>();for(Object n:packed)expected.add(((Number)n).intValue()/8000.0);if(!CombatSnapshotIO.hash(Map.of("vec3",expected)).equals(CombatSnapshotIO.hash(map(v.get("applied")))))throw new IllegalStateException("MOVEMENT_VELOCITY_APPLICATION");}
        if((!clients.isEmpty() || !moves.isEmpty()) && !"ARMED".equals(journal.get("status")))throw new IllegalStateException("MOVEMENT_NOT_ARMED");
        return Map.ofEntries(Map.entry("schema","fredobot-movement-report/1"),Map.entry("scope","OBSERVED_DRY_CLIENT_TRAVEL_AND_SERVER_COLLISION_MOVE"),Map.entry("clientTravelCount",clients.size()),Map.entry("serverMoveCount",moves.size()),Map.entry("packetCount",packets.size()),Map.entry("velocityPacketCount",velocities.size()),Map.entry("rows",rows),Map.entry("projectionHash",CombatSnapshotIO.hash(Map.of("rows",rows))),Map.entry("positionLinks",links),Map.entry("positionMatchCount",links.size()),Map.entry("matchedClientFrameCount",links.stream().map(v->map(v).get("clientAge")).distinct().count()),Map.entry("acceptedPositionMatchCount",links.stream().filter(v->Boolean.TRUE.equals(map(v).get("accepted"))).count()),Map.entry("clientTravelCompared",!clients.isEmpty()),Map.entry("serverCollisionMoveCompared",!moves.isEmpty()),Map.entry("velocityPacketApplicationVerified",true),Map.entry("sourceObserverWrites",0),Map.entry("sourceObserverRngDraws",0),Map.entry("resetBeforeEachFrame",true),Map.entry("fullClientTickCompared",false),Map.entry("continuousRolloutCompared",false),Map.entry("movementPacketPolicyReplayed",false),Map.entry("fullWorldTickCompared",false),Map.entry("nativeReplayReady",false));
    }
    public static Map<String,Object> empty(){return Map.of("schema","fredobot-movement-capture/1","status","INACTIVE","clientTravel",List.of(),"serverMoves",List.of(),"packets",List.of(),"velocityPackets",List.of(),"issues",List.of(),"sourceObserverWrites",0,"sourceObserverRngDraws",0);}
    private static Map<String,Object> row(Map<String,Object> sample){return Map.of("kind",sample.get("kind"),"index",sample.get("kind").equals("CLIENT_TRAVEL")?sample.get("clientAge"):sample.get("packetSequence"),"inputHash",CombatSnapshotIO.hash(map(sample.get("input"))),"beforeHash",CombatSnapshotIO.hash(map(map(sample.get("before")).get("motion"))),"afterHash",CombatSnapshotIO.hash(map(sample.get("after"))),"terrainHash",CombatSnapshotIO.hash(map(sample.get("terrain"))));}
    private static String position(Object raw){return CombatSnapshotIO.hash(Map.of("position",list(raw)));}
    private static int number(Map<String,Object> m,String key){return ((Number)m.get(key)).intValue();}
    private static List<?> list(Object v){if(!(v instanceof List<?> list))throw new IllegalStateException("MOVEMENT_LIST");return list;}
    @SuppressWarnings("unchecked")private static Map<String,Object> map(Object v){if(!(v instanceof Map<?,?>))throw new IllegalStateException("MOVEMENT_MAP");return (Map<String,Object>)v;}
}
