package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.entity.Entity;
import net.minecraft.entity.attribute.EntityAttribute;
import net.minecraft.util.registry.Registry;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.world.World;

/** Read-only capture comparison. Does not call callbacks or infer their method bodies.
 * Supported JDK compositions compare operation and ordered operands; unknown closures stay opaque. */
final class CombatCallbackCapture {
    private final ServerWorld world;
    private final CombatRuntimeGraph graph;
    private final Map<Integer,Object> bindings;
    private final List<Object> verified=new ArrayList<>(),pending=new ArrayList<>();
    private int slots,fields,entityLinks,objectLinks,opaque,compositions;
    CombatCallbackCapture(ServerWorld world,CombatRuntimeGraph graph,Map<Integer,Object> bindings){
        this.world=world;this.graph=graph;this.bindings=Map.copyOf(bindings);
    }
    void verify(Object encoded,Object callback,String path){
        slots++;compare(encoded,callback,path,new HashMap<>(),0);
    }
    private void compare(Object encoded,Object callback,String path,Map<Integer,Object> seen,int depth){
        if(depth>8)throw fail("DEPTH_LIMIT");
        if(!isCallback(callback))throw fail("CALLBACK_MISSING "+path);
        Map<String,Object> source=graph.node(encoded);
        Object identity=source.get("callbackIdentity");
        if(identity==null)throw fail("IDENTITY_MISSING "+path);
        if(!CombatSnapshotIO.hash(map(identity)).equals(CombatSnapshotIO.hash(ReadOnlyStateGraph.callbackIdentity(callback))))throw fail("IDENTITY_MISMATCH "+path);
        if(!callback.getClass().isSynthetic() && !callback.getClass().getName().equals(source.get("type")))throw fail("CLASS_MISMATCH "+path);
        int id=graph.id(encoded);Object prior=seen.putIfAbsent(id,callback);
        if(prior!=null){if(prior!=callback)throw fail("CAPTURE_ALIAS_MISMATCH "+path);return;}
        if(source.get("predicateOperation") instanceof String operation){
            ReadOnlyPredicateComposition.Description actual=ReadOnlyPredicateComposition.describe(callback);
            if(actual==null || !actual.readable())throw fail("JDK_COMPOSITION_ACCESS_OR_TYPE "+path);
            if(!operation.equals(actual.operation()) || !(source.get("predicateOperands") instanceof List<?> operands) || operands.size()!=actual.operands().size())throw fail("JDK_COMPOSITION_LAYOUT "+path);
            for(int i=0;i<operands.size();i++)compare(operands.get(i),actual.operands().get(i),path+"/"+operation+"/["+i+"]",seen,depth+1);
            compositions++;verified.add(Map.of("path",path,"operation",operation,"arity",operands.size()));return;
        }
        if(callback.getClass().getName().startsWith("java.")){
            opaque++;defer(path,"OPAQUE_JDK_CALLBACK");return;
        }
        Map<String,Object> captured=new TreeMap<>();
        for(var entry:graph.fields(encoded).entrySet())if(captured.put(shortKey(entry.getKey()),entry.getValue())!=null)throw fail("DUPLICATE_CAPTURE_FIELD");
        Map<String,Field> actual=new TreeMap<>();
        for(Field field:fieldMap(callback).values())if(actual.put(field.getName(),field)!=null)throw fail("DUPLICATE_NATIVE_FIELD");
        if(!captured.keySet().equals(actual.keySet()))throw fail("FIELD_LAYOUT_MISMATCH "+path);
        for(var entry:actual.entrySet()){
            Field field=entry.getValue();Object value=read(field,callback),saved=captured.get(entry.getKey());String slot=path+"/"+entry.getKey();
            if(isCallback(value)){compare(saved,value,slot,seen,depth+1);continue;}
            if(saved instanceof Map<?,?> m && m.get("ref") instanceof Number){
                Object expected=bindings.get(graph.id(saved));
                if(expected==null){defer(slot,"CAPTURE_OBJECT_UNSUPPORTED");continue;}
                if(value!=expected)throw fail("OBJECT_BINDING_MISMATCH "+slot);objectLinks++;
            }else if(value instanceof Entity entity){
                Object expected=graph.decode(saved,Entity.class);
                if(entity!=expected || entity.world!=world || world.getEntity(entity.getUuid())!=entity)throw fail("ENTITY_BINDING_MISMATCH "+slot);entityLinks++;
            }else if(value instanceof EntityAttribute attribute){
                if(!(saved instanceof Map<?,?> m) || !"minecraft:attribute".equals(m.get("registry")) || !Registry.ATTRIBUTE.getId(attribute).toString().equals(m.get("id")))throw fail("ATTRIBUTE_REGISTRY_MISMATCH "+slot);
            }else if(value instanceof World || value instanceof MinecraftServer){
                String kind=value instanceof World?"WORLD":"SERVER";Object expected=value instanceof World?world:world.getServer();
                if(value!=expected || !(saved instanceof Map<?,?> m) || !kind.equals(m.get("external")))throw fail("EXTERNAL_BINDING_MISMATCH "+slot);objectLinks++;
            }else if(value==null || field.getType().isPrimitive() || value instanceof String || value instanceof Number || value instanceof Boolean || value instanceof Enum<?> || value instanceof Class<?>){
                if(!Objects.equals(encode(value),saved))throw fail("VALUE_MISMATCH "+slot);
            }else{defer(slot,"CAPTURE_VALUE_UNSUPPORTED");continue;}
            fields++;verified.add(Map.of("path",slot,"source",saved));
        }
        // Include stateless callbacks too; generated lambda names and process addresses are omitted.
        verified.add(Map.of("path",path,"identity",identity,"captureCount",captured.size()));
    }
    Map<String,Object> report(){
        return Map.ofEntries(Map.entry("schema","fredobot-callback-capture/1"),Map.entry("callbackSlotsChecked",slots),Map.entry("captureFieldsVerified",fields),Map.entry("entityBindingsVerified",entityLinks),Map.entry("objectBindingsVerified",objectLinks),Map.entry("jdkCompositionsVerified",compositions),Map.entry("opaqueJdkCallbacks",opaque),Map.entry("pending",List.copyOf(pending)),Map.entry("readableCaptureProjectionVerified",pending.stream().allMatch(v->"OPAQUE_JDK_CALLBACK".equals(map(v).get("reason")))),Map.entry("allCaptureSlotsVerified",pending.isEmpty()),Map.entry("projectionHash",CombatSnapshotIO.hash(Map.of("fields",verified))),Map.entry("sourceCallbacksExecuted",0),Map.entry("sourceCallbackSemanticsVerified",false),Map.entry("restoredActorTicks",0));
    }
    private void defer(String path,String reason){if(pending.size()>=256)throw fail("PENDING_LIMIT");pending.add(Map.of("path",path,"reason",reason));}
    private static String shortKey(String key){int separator=key.lastIndexOf('#');if(separator<0)throw fail("FIELD_KEY");return key.substring(separator+1);}
    private static boolean isCallback(Object value){return value instanceof Predicate<?> || value instanceof Supplier<?> || value instanceof Consumer<?>;}
    private static IllegalStateException fail(String reason){return new IllegalStateException("CALLBACK_CAPTURE_"+reason);}
}
