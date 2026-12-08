package com.fredoseep.combat.sandbox;

import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

/** Detached bounded mixed-call schedule contract. */
public final class CombatPlayerChainReport {
    private CombatPlayerChainReport(){}
    public static boolean packetEnabled(Map<String,Object> journal){return CombatDuplexReport.enabled(journal) || "NATIVE_PLAYER_PACKET_CHAIN/1".equals(journal.get("playerCapture"));}
    public static boolean hungerEnabled(Map<String,Object> journal){return packetEnabled(journal) || "NATIVE_PLAYER_HUNGER_CHAIN/1".equals(journal.get("playerCapture"));}
    public static boolean enabled(Map<String,Object> journal){return hungerEnabled(journal) || "NATIVE_PLAYER_COMBAT_CHAIN/1".equals(journal.get("playerCapture"));}
    public static Map<String,Object> expected(Map<String,Object> journal){
        boolean on=enabled(journal),hunger=hungerEnabled(journal),packet=packetEnabled(journal);
        if(journal.containsKey("playerCapture") && !on)throw new IllegalStateException("PLAYER_CHAIN_VERSION");
        int world=0,living=0,exhaustion=0,network=0,moves=0;long last=-1;List<Object> rows=new ArrayList<>();
        if(on){
            if(packet && (!(journal.get("initialHandlerState") instanceof Map<?,?> handler) || handler.isEmpty()))throw new IllegalStateException("PLAYER_PACKET_INITIAL_MISSING");
            if(packet)rows.add(Map.of("initialHandlerState",journal.get("initialHandlerState")));
            if(((Map<?,?>)journal.get("initialPlayerState")).isEmpty())throw new IllegalStateException("PLAYER_CHAIN_INITIAL_MISSING");
            for(Object raw:(List<?>)journal.get("steps")){
                Map<?,?> frame=(Map<?,?>)raw;List<?> timeline=(List<?>)frame.get("timeline"),players=(List<?>)frame.get("playerCalls"),arrows=(List<?>)frame.get("projectileCalls");
                List<?> commands=frame.get("exhaustionCalls") instanceof List<?> list?list:List.of();
                if(hunger && !frame.containsKey("exhaustionCalls"))throw new IllegalStateException("HUNGER_COMMANDS_MISSING");
                if(players.size()>(packet?16:4) || arrows.size()>8 || commands.size()>16 || timeline.size()>(CombatDuplexReport.enabled(journal)?64:packet?40:hunger?28:12))throw new IllegalStateException("PLAYER_CHAIN_FRAME_LIMIT");
                int pi=0,ai=0,ei=0;
                for(Object item:timeline){
                    Map<?,?> ref=(Map<?,?>)item;int index=((Number)ref.get("index")).intValue();Map<?,?> call;
                    if(CombatDuplexReport.enabled(journal) && ("CLIENT".equals(ref.get("kind")) || "SERVER_TRACK".equals(ref.get("kind"))))continue;
                    if("PLAYER".equals(ref.get("kind"))){
                        if(index!=pi++ || index<0 || index>=players.size())throw new IllegalStateException("PLAYER_CHAIN_TIMELINE");call=(Map<?,?>)players.get(index);
                        if("WORLD_TICK".equals(call.get("kind")))world++;else if("LIVING_TICK".equals(call.get("kind")))living++;else if(packet && "NETWORK_TICK".equals(call.get("kind"))){network++;living++;}else if(packet && "MOVE_PACKET".equals(call.get("kind"))){if(!(call.get("packet") instanceof Map<?,?> input) || input.size()!=8)throw new IllegalStateException("PLAYER_PACKET_COMMAND_MISSING");validatePacket(input);moves++;}else throw new IllegalStateException("PLAYER_CHAIN_KIND");
                    }else if("ARROW".equals(ref.get("kind"))){
                        if(index!=ai++ || index<0 || index>=arrows.size())throw new IllegalStateException("PLAYER_CHAIN_TIMELINE");call=(Map<?,?>)arrows.get(index);
                    }else if(hunger && "EXHAUSTION".equals(ref.get("kind"))){
                        if(index!=ei++ || index<0 || index>=commands.size())throw new IllegalStateException("PLAYER_CHAIN_TIMELINE");call=(Map<?,?>)commands.get(index);
                        if(!(call.get("amount") instanceof Map<?,?> bits) || !(bits.get("floatBits") instanceof String hex))throw new IllegalStateException("HUNGER_COMMAND_AMOUNT");
                        float amount=Float.intBitsToFloat(Integer.parseUnsignedInt(hex,16));if(!Float.isFinite(amount) || amount<0)throw new IllegalStateException("HUNGER_COMMAND_AMOUNT");exhaustion++;
                    }else throw new IllegalStateException("PLAYER_CHAIN_TIMELINE");
                    long tick=((Number)call.get("worldTick")).longValue();if(tick<last || tick>((Number)frame.get("worldTick")).longValue())throw new IllegalStateException("PLAYER_CHAIN_ORDER");last=tick;
                }
                if(pi!=players.size() || ai!=arrows.size() || ei!=commands.size())throw new IllegalStateException("PLAYER_CHAIN_TIMELINE_INCOMPLETE");
                if(packet)rows.add(Map.of("playerPacket",frame.get("playerPacket"),"playerPacketAfterHash",frame.get("playerPacketAfterHash")));
                rows.add(hunger?Map.of("timeline",timeline,"players",players,"exhaustion",commands,"playerCombat",frame.get("playerCombat")):Map.of("timeline",timeline,"players",players,"playerCombat",frame.get("playerCombat")));
                if(world+living+moves>(packet?256:96) || exhaustion>256)throw new IllegalStateException("PLAYER_CHAIN_TOTAL_LIMIT");
            }
        }
        Map<String,Object> report=new LinkedHashMap<>(Map.ofEntries(Map.entry("playerCombatChainCompared",on),Map.entry("nativePlayerWorldTickCalls",world),Map.entry("nativePlayerLivingTickCalls",living),Map.entry("initialPlayerCombatRestoreCount",on?1:0),Map.entry("interCallPlayerCombatRestores",0),Map.entry("playerKinematicsRecordedInput",!packet),Map.entry("serverPacketChainCompared",packet),Map.entry("nativePlayerNetworkTickCalls",network),Map.entry("nativePlayerMovePacketCalls",moves),Map.entry("initialHandlerRestoreCount",packet?1:0),Map.entry("initialPlayerKinematicRestoreCount",on?1:0),Map.entry("interCallHandlerRestores",packet?0:-1),Map.entry("interCallPlayerKinematicRestores",packet?0:-1),Map.entry("clientMovePacketsRecordedInput",packet),Map.entry("playerHungerRecordedInput",!hunger),Map.entry("hungerChainCompared",hunger),Map.entry("initialHungerRestoreCount",on?1:0),Map.entry("interCallHungerStateRestores",hunger?0:-1),Map.entry("nativeExternalExhaustionCalls",exhaustion),Map.entry("recordedExternalExhaustionInputs",hunger),Map.entry("fullPlayerMovementPredicted",false),Map.entry("playerCombatTraceHash",CombatSnapshotIO.hash(Map.of("rows",rows)))));report.putAll(CombatDuplexReport.expected(journal));return Map.copyOf(report);
    }
    private static void validatePacket(Map<?,?> input){
        if(!(input.get("positionChanged") instanceof Boolean) || !(input.get("lookChanged") instanceof Boolean) || !(input.get("onGround") instanceof Boolean))throw new IllegalStateException("PLAYER_PACKET_COMMAND_FLAGS");
        for(String key:List.of("x","y","z")){if(!(input.get(key) instanceof Map<?,?> bits) || !(bits.get("doubleBits") instanceof String hex) || !Double.isFinite(Double.longBitsToDouble(Long.parseUnsignedLong(hex,16))))throw new IllegalStateException("PLAYER_PACKET_COMMAND_POSITION");}
        for(String key:List.of("yaw","pitch")){if(!(input.get(key) instanceof Map<?,?> bits) || !(bits.get("floatBits") instanceof String hex) || !Float.isFinite(Float.intBitsToFloat(Integer.parseUnsignedInt(hex,16))))throw new IllegalStateException("PLAYER_PACKET_COMMAND_LOOK");}
    }

}
