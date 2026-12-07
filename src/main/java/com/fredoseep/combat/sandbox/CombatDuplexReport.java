package com.fredoseep.combat.sandbox;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Detached ordering/transport contract for one shared battle observation window. */
public final class CombatDuplexReport {
    private CombatDuplexReport(){}
    public static boolean enabled(Map<String,Object> journal){return "NATIVE_PLAYER_DUPLEX_CHAIN/1".equals(journal.get("playerCapture"));}
    public static Map<String,Object> canonical(Map<String,Object> input){boolean p=(Boolean)input.get("positionChanged"),l=(Boolean)input.get("lookChanged");Map<String,Object> packet=new LinkedHashMap<>();packet.put("kind",p?(l?"BOTH":"POSITION"):(l?"LOOK":"GROUND"));packet.put("onGround",input.get("onGround"));if(p)packet.put("position",List.of(input.get("x"),input.get("y"),input.get("z")));if(l)packet.put("rotation",List.of(input.get("yaw"),input.get("pitch")));return Map.copyOf(packet);}
    public static Map<String,Object> expected(Map<String,Object> journal){
        boolean on=enabled(journal);int travels=0,sends=0,feedback=0,bound=0,prefix=0,ci=0;List<Object> rows=new ArrayList<>();Map<Integer,Map<String,Object>> generated=new HashMap<>();Set<Integer> used=new HashSet<>();Map<String,Object> motion=null,sender=null;boolean firstTravel=true,started=false;int lastAge=-1;
        if(on){Map<String,Object> duplex=map(journal.get("duplex"));List<?> events=list(duplex.get("events")),views=list(duplex.get("terrainViews"));if(events.isEmpty() || events.size()>160 || views.isEmpty() || views.size()>48)throw fail("LIMIT_OR_EMPTY");motion=map(map(duplex.get("initial")).get("motion"));
            for(Object rawFrame:list(journal.get("steps"))){Map<String,Object> frame=map(rawFrame);for(Object rawRef:list(frame.get("timeline"))){Map<String,Object> ref=map(rawRef);int index=((Number)ref.get("index")).intValue();
                if("CLIENT".equals(ref.get("kind"))){if(index!=ci++ || index<0 || index>=events.size())throw fail("CLIENT_ORDER");Map<String,Object> event=map(events.get(index));String kind=(String)event.get("kind");
                    if("TRAVEL".equals(kind)){int age=((Number)event.get("clientAge")).intValue();if(lastAge!=-1 && age!=lastAge+1)throw fail("CLIENT_AGE_ORDER");lastAge=age;int view=((Number)event.get("terrainIndex")).intValue();if(view<0 || view>=views.size())throw fail("TERRAIN_INDEX");if(!firstTravel)motion=CombatMovementChain.boundary(motion);firstTravel=false;compare("CLIENT_TRAVEL_BEFORE",motion,map(event.get("before")));motion=map(event.get("after"));travels++;}
                    else if("SEND".equals(kind)){if(((Number)event.get("clientAge")).intValue()!=lastAge)throw fail("SEND_AGE_BINDING");if(sender==null)sender=map(event.get("before"));else compare("CLIENT_SEND_BEFORE",sender,map(event.get("before")));Map<String,Object> input=map(event.get("input"));compare("CLIENT_SEND_INPUT",CombatClientPacketPolicy.input(motion,(Boolean)input.get("sprinting"),(Boolean)input.get("sneaking")),input);Map<String,Object> result=CombatClientPacketPolicy.step(sender,input);compare("CLIENT_SEND_RESULT",result,Map.of("state",event.get("after"),"packets",event.get("packets")));sender=map(result.get("state"));List<?> packets=list(result.get("packets")),ids=list(event.get("ids"));if(packets.size()!=ids.size())throw fail("PACKET_IDS");for(int i=0;i<ids.size();i++){int id=((Number)ids.get(i)).intValue();Map<String,Object> packet=map(packets.get(i));if(id<1 || id>128 || "COMMAND".equals(packet.get("kind")) || generated.putIfAbsent(id,packet)!=null)throw fail("PACKET_ID_OR_COMMAND");}sends++;}
                    else if("VELOCITY".equals(kind)){List<?> packed=list(event.get("packed"));if(packed.size()!=3)throw fail("VELOCITY_LAYOUT");Map<String,Object> next=new LinkedHashMap<>(motion);next.put("velocity",Map.of("vec3",packed.stream().map(v->((Number)v).intValue()/8000.0).toList()));compare("CLIENT_VELOCITY",next,map(event.get("after")));motion=next;feedback++;}
                    else throw fail("CLIENT_KIND");rows.add(Map.of("index",index,"event",event));
                }else if("PLAYER".equals(ref.get("kind"))){Map<String,Object> event=map(list(frame.get("playerCalls")).get(index));if("MOVE_PACKET".equals(event.get("kind"))){int id=((Number)event.get("duplexPacketId")).intValue();if(id==0){if(started)throw fail("UNBOUND_AFTER_BINDING");prefix++;}else{started=true;Map<String,Object> packet=generated.get(id);if(packet==null || !used.add(id))throw fail("PACKET_NOT_GENERATED_OR_REUSED");compare("SERVER_GENERATED_PACKET",packet,canonical(map(event.get("packet"))));bound++;}}}
            }}if(ci!=events.size())throw fail("UNUSED_CLIENT_EVENTS");
        }
        return Map.ofEntries(Map.entry("sameWindowDuplexCompared",on),Map.entry("duplexClientTravelCalls",travels),Map.entry("duplexClientSendCalls",sends),Map.entry("duplexClientVelocityFeedbackCalls",feedback),Map.entry("serverPacketsFromGeneratedClient",bound),Map.entry("recordedBoundaryMovePackets",prefix),Map.entry("allServerMoveCoordinatesGenerated",on && prefix==0 && bound>0),Map.entry("interCallDuplexClientMotionRestores",0),Map.entry("interCallDuplexSenderRestores",0),Map.entry("recordedVelocityFeedbackInputs",on),Map.entry("velocityFeedbackPredictedFromServer",false),Map.entry("duplexTraceHash",CombatSnapshotIO.hash(Map.of("rows",rows))));
    }
    private static void compare(String where,Map<String,Object> a,Map<String,Object> b){if(!CombatSnapshotIO.hash(a).equals(CombatSnapshotIO.hash(b)))throw fail("MISMATCH "+where);}
    @SuppressWarnings("unchecked")private static Map<String,Object> map(Object raw){if(!(raw instanceof Map<?,?>))throw fail("MAP");return (Map<String,Object>)raw;}
    private static List<?> list(Object raw){if(!(raw instanceof List<?> list))throw fail("LIST");return list;}
    private static IllegalStateException fail(String message){return new IllegalStateException("DUPLEX_"+message);}
}
