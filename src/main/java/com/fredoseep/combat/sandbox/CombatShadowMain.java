package com.fredoseep.combat.sandbox;

import java.io.EOFException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Independent JDK-only worker, currently transport/validation only. No Minecraft bootstrap. */
public final class CombatShadowMain {
    private CombatShadowMain(){}
    public static void main(String[] args)throws Exception{
        for(int requests=0;requests<10000;requests++){
            Map<String,Object> request;
            try{request=CombatSandboxWire.read(System.in);}catch(EOFException end){return;}
            Map<String,Object> response;
            try{response=analyze(request);}
            catch(Exception error){response=Map.of("protocol",1,"id",String.valueOf(request.get("id")),"status","ERROR","error",error.toString());}
            CombatSandboxWire.write(System.out,response);
        }
    }
    public static Map<String,Object> analyze(Map<String,Object> request)throws IOException{
        if(!(request.get("protocol") instanceof Number protocol) || protocol.longValue()!=1 || !"ANALYZE".equals(request.get("operation")))throw new IOException("SHADOW_PROTOCOL_MISMATCH");
        if(!(request.get("id") instanceof String id) || !(request.get("snapshot") instanceof Map<?,?> raw))throw new IOException("SHADOW_INVALID_REQUEST");
        @SuppressWarnings("unchecked") Map<String,Object> snapshot=(Map<String,Object>)raw;
        if(!"fredobot-combat-snapshot/1".equals(snapshot.get("schema")) || !"1.16.1".equals(snapshot.get("minecraft")))throw new IOException("SHADOW_SNAPSHOT_VERSION");
        String hash=CombatSnapshotIO.hash(snapshot);if(!hash.equals(request.get("expectedHash")))throw new IOException("SHADOW_HASH_MISMATCH");
        if(!(snapshot.get("runtime") instanceof Map<?,?> runtime) || !(snapshot.get("actors") instanceof List<?> actors))throw new IOException("SHADOW_SNAPSHOT_MISSING_DATA");
        List<String> ids=new ArrayList<>();for(Object actor:actors){
            if(!(actor instanceof Map<?,?> entity) || !(entity.get("uuid") instanceof String uuid) || ids.contains(uuid))throw new IOException("SHADOW_INVALID_ACTOR");ids.add(uuid);
        }
        @SuppressWarnings("unchecked") Map<String,Object> graph=(Map<String,Object>)runtime;
        Map<String,Object> audit=CombatSnapshotBindings.inspect(graph,ids);
        return Map.ofEntries(Map.entry("protocol",1),Map.entry("id",id),Map.entry("status","WORKER_SNAPSHOT_VALIDATED"),
                Map.entry("snapshotHash",hash),Map.entry("bindingAuditHash",CombatSnapshotIO.hash(audit)),Map.entry("bindingAudit",audit),
                Map.entry("workerPid",ProcessHandle.current().pid()),Map.entry("actorCount",ids.size()),
                Map.entry("worldTick",snapshot.get("worldTick")),Map.entry("nativeRuntimeLoaded",false),Map.entry("nativeReplayReady",false));
    }
}
