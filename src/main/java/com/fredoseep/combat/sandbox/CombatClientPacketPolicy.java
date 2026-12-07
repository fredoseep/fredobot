package com.fredoseep.combat.sandbox;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Exact finite vanilla 1.16.1 sendMovementPackets policy for the local camera without a vehicle.
 * Source checks and native travel supply the current motion; no recorded endpoint is applied here. */
public final class CombatClientPacketPolicy {
    private CombatClientPacketPolicy(){}
    public static boolean enabled(Map<String,Object> journal){return "CLIENT_SEND_POLICY/1".equals(journal.get("clientSenderCapture"));}
    public static Map<String,Object> step(Map<String,Object> state,Map<String,Object> input){
        if(!state.keySet().equals(Set.of("lastX","lastBaseY","lastZ","lastYaw","lastPitch","lastOnGround","lastSprinting","lastIsHoldingSneakKey","ticksSinceLastPositionPacketSent")))throw fail("STATE_LAYOUT");
        List<?> position=list(input.get("position")),rotation=list(input.get("rotation"));if(position.size()!=3 || rotation.size()!=2)throw fail("INPUT_LAYOUT");
        double x=d(position.get(0)),y=d(position.get(1)),z=d(position.get(2));float yaw=f(rotation.get(0)),pitch=f(rotation.get(1));boolean ground=(Boolean)input.get("onGround"),sprint=(Boolean)input.get("sprinting"),sneak=(Boolean)input.get("sneaking");
        Map<String,Object> next=new LinkedHashMap<>(state);List<Object> packets=new ArrayList<>();
        if(sprint!=(Boolean)state.get("lastSprinting"))packets.add(Map.of("kind","COMMAND","mode",sprint?"START_SPRINTING":"STOP_SPRINTING"));
        if(sneak!=(Boolean)state.get("lastIsHoldingSneakKey"))packets.add(Map.of("kind","COMMAND","mode",sneak?"PRESS_SHIFT_KEY":"RELEASE_SHIFT_KEY"));
        next.put("lastSprinting",sprint);next.put("lastIsHoldingSneakKey",sneak);
        int ticks=((Number)state.get("ticksSinceLastPositionPacketSent")).intValue()+1;if(ticks<1 || ticks>20)throw fail("COUNTER");
        double dx=x-d(state.get("lastX")),dy=y-d(state.get("lastBaseY")),dz=z-d(state.get("lastZ"));
        boolean moved=dx*dx+dy*dy+dz*dz>9.0E-4 || ticks>=20;
        // The vanilla bytecode uses fsub before widening the yaw/pitch differences.
        boolean looked=(double)(yaw-f(state.get("lastYaw")))!=0.0 || (double)(pitch-f(state.get("lastPitch")))!=0.0;
        if(moved || looked || ground!=(Boolean)state.get("lastOnGround")){
            Map<String,Object> packet=new LinkedHashMap<>();packet.put("kind",moved?(looked?"BOTH":"POSITION"):(looked?"LOOK":"GROUND"));packet.put("onGround",ground);if(moved)packet.put("position",position);if(looked)packet.put("rotation",rotation);packets.add(Map.copyOf(packet));
        }
        if(moved){next.put("lastX",position.get(0));next.put("lastBaseY",position.get(1));next.put("lastZ",position.get(2));ticks=0;}
        if(looked){next.put("lastYaw",rotation.get(0));next.put("lastPitch",rotation.get(1));}
        next.put("ticksSinceLastPositionPacketSent",ticks);next.put("lastOnGround",ground);
        return Map.of("state",Map.copyOf(next),"packets",List.copyOf(packets));
    }
    public static Map<String,Object> input(Map<String,Object> motion,boolean sprint,boolean sneak){Map<String,Object> scalars=map(motion.get("scalars"));return Map.of("position",motion.get("position"),"rotation",List.of(scalars.get("net.minecraft.entity.Entity#yaw"),scalars.get("net.minecraft.entity.Entity#pitch")),"onGround",scalars.get("net.minecraft.entity.Entity#onGround"),"sprinting",sprint,"sneaking",sneak);}
    public static Map<String,Object> expected(Map<String,Object> journal){
        if(journal.containsKey("clientSenderCapture") && !enabled(journal))throw fail("VERSION");boolean on=enabled(journal);List<?> sends=on?list(journal.get("clientSends")):List.of(),travels=list(journal.get("clientTravel"));
        if(on && (sends.size()!=travels.size() || sends.size()>24))throw fail("FRAME_BINDING");
        Map<String,Object> state=null;List<Object> rows=new ArrayList<>(),links=new ArrayList<>();int moves=0,commands=0,idle=0;
        for(int i=0;i<sends.size();i++){
            Map<String,Object> send=map(sends.get(i)),travel=map(travels.get(i));if(!send.get("clientAge").equals(travel.get("clientAge")))throw fail("AGE_BINDING");
            if(state==null)state=map(send.get("before"));else compare("BEFORE age="+send.get("clientAge"),state,map(send.get("before")));
            Map<String,Object> capturedInput=map(send.get("input")),input=input(map(travel.get("after")),(Boolean)capturedInput.get("sprinting"),(Boolean)capturedInput.get("sneaking"));compare("TRAVEL_TO_SEND",input,capturedInput);
            Map<String,Object> result=step(state,input);compare("RESULT age="+send.get("clientAge"),result,Map.of("state",send.get("after"),"packets",send.get("packets")));state=map(result.get("state"));List<?> packets=list(result.get("packets"));if(packets.isEmpty())idle++;for(Object packet:packets)if("COMMAND".equals(map(packet).get("kind")))commands++;else moves++;
            for(Object rawPacket:packets){Map<String,Object> generated=map(rawPacket);if(!generated.containsKey("position"))continue;String coordinateHash=CombatSnapshotIO.hash(Map.of("position",generated.get("position")));for(Object rawServer:list(journal.get("packets"))){Map<String,Object> server=map(rawServer);if(Boolean.TRUE.equals(server.get("positionChanged")) && coordinateHash.equals(CombatSnapshotIO.hash(Map.of("position",server.get("position"))))){links.add(Map.of("clientAge",send.get("clientAge"),"packetSequence",server.get("sequence"),"accepted",coordinateHash.equals(CombatSnapshotIO.hash(Map.of("position",server.get("afterPosition"))))));break;}}}
            rows.add(Map.of("clientAge",send.get("clientAge"),"resultHash",CombatSnapshotIO.hash(result)));
        }
        return Map.ofEntries(Map.entry("clientSendCalls",sends.size()),Map.entry("generatedPositionLinks",links),Map.entry("generatedAcceptedPositionLinks",links.stream().filter(v->Boolean.TRUE.equals(map(v).get("accepted"))).count()),Map.entry("generatedMovementPacketCount",moves),Map.entry("generatedClientCommandCount",commands),Map.entry("clientSendIdleCalls",idle),Map.entry("movementPacketPolicyReplayed",on && !sends.isEmpty()),Map.entry("sourceClientPacketsCompared",on && !sends.isEmpty()),Map.entry("packetCoordinatesFromSimulatedTravel",on && !sends.isEmpty()),Map.entry("initialClientSenderRestoreCount",sends.isEmpty()?0:1),Map.entry("interFrameClientSenderRestores",0),Map.entry("clientPacketPolicyHash",CombatSnapshotIO.hash(Map.of("rows",rows))),Map.entry("clientSenderProfile","LOCAL_CAMERA_NO_VEHICLE"));
    }
    public static void compare(String where,Map<String,Object> expected,Map<String,Object> actual){if(!CombatSnapshotIO.hash(expected).equals(CombatSnapshotIO.hash(actual)))throw fail("MISMATCH "+where+" expected="+expected+" actual="+actual);}
    private static double d(Object raw){Map<String,Object> m=map(raw);double value=Double.longBitsToDouble(Long.parseUnsignedLong((String)m.get("doubleBits"),16));if(!Double.isFinite(value))throw fail("NONFINITE_POSITION");return value;}
    private static float f(Object raw){Map<String,Object> m=map(raw);float value=Float.intBitsToFloat(Integer.parseUnsignedInt((String)m.get("floatBits"),16));if(!Float.isFinite(value))throw fail("NONFINITE_LOOK");return value;}
    @SuppressWarnings("unchecked")private static Map<String,Object> map(Object raw){if(!(raw instanceof Map<?,?>))throw fail("MAP");return (Map<String,Object>)raw;}
    private static List<?> list(Object raw){if(!(raw instanceof List<?> list))throw fail("LIST");return list;}
    private static IllegalStateException fail(String message){return new IllegalStateException("CLIENT_PACKET_POLICY_"+message);}
}
