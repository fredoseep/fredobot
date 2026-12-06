package com.fredoseep.combat.sandbox;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Detached-data audit only. Does not load classes, resolve registries, execute callbacks or
 * restore objects. Binding readiness is deliberately distinct from native replay readiness. */
public final class CombatSnapshotBindings {
    private CombatSnapshotBindings(){}
    private record Pending(Object value,String path,int depth){}
    public static Map<String,Object> inspect(Map<String,Object> graph,List<String> actorIds){
        return new Audit(graph,actorIds).run();
    }
    private static final class Audit {
        final Map<String,Object> graph;
        final List<?> nodes;
        final Set<String> actors;
        final Set<Integer> seen=new HashSet<>();
        final Set<String> registry=new TreeSet<>(),classes=new TreeSet<>(),external=new TreeSet<>();
        final Map<String,Integer> blockers=new TreeMap<>();
        final List<Object> examples=new ArrayList<>(),callbacks=new ArrayList<>();
        final ArrayDeque<Pending> pending=new ArrayDeque<>();
        int visits;
        Audit(Map<String,Object> graph,List<String> actorIds){
            this.graph=graph;this.nodes=graph.get("nodes") instanceof List<?> list?list:List.of();actors=new HashSet<>(actorIds);
        }
        Map<String,Object> run(){
            pending.add(new Pending(graph.get("root"),"actors",0));
            while(!pending.isEmpty()){
                if(++visits>262144){block("AUDIT_VALUE_LIMIT","actors");break;}
                Pending next=pending.removeFirst();walk(next.value(),next.path(),next.depth());
            }
            if(Boolean.TRUE.equals(graph.get("limited")))block("SNAPSHOT_TRUNCATED","runtime");
            // The reader's flags remain authoritative, including errors in unreachable nodes.
            if(!Boolean.TRUE.equals(graph.get("completeRead")))block("RUNTIME_READ_INCOMPLETE","runtime");
            if(seen.size()!=nodes.size())block("UNREACHABLE_NODES","runtime");
            Map<String,Object> result=new TreeMap<>();
            result.put("schema","fredobot-combat-bindings/1");result.put("nativeReplayReady",false);
            result.put("noKnownBindingBlockers",blockers.isEmpty());result.put("bindingsVerified",false);result.put("visitedNodes",seen.size());
            result.put("registryBindings",List.copyOf(registry));result.put("classBindings",List.copyOf(classes));
            result.put("externalBindings",List.copyOf(external));result.put("callbackSlots",List.copyOf(callbacks));
            result.put("blockerCounts",Map.copyOf(blockers));result.put("blockerExamples",List.copyOf(examples));
            return Map.copyOf(result);
        }
        void add(Object value,String path,int depth){pending.addLast(new Pending(value,path,depth));}
        void walk(Object value,String path,int depth){
            if(depth>256){block("AUDIT_DEPTH_LIMIT",path);return;}
            if(value instanceof Map<?,?> map){
                if(map.containsKey("ref")){
                    Object raw=map.get("ref");
                    if(!(raw instanceof Number number) || number.doubleValue()!=number.intValue() || number.intValue()<0 || number.intValue()>=nodes.size()){
                        block("INVALID_NODE_REFERENCE",path);return;
                    }
                    int id=number.intValue();if(!seen.add(id))return;
                    if(!(nodes.get(id) instanceof Map<?,?> node) || !(node.get("id") instanceof Number stored) || stored.intValue()!=id){block("INVALID_NODE",path);return;}
                    String type=String.valueOf(node.get("type"));
                    if(type.contains("$$Lambda") || type.startsWith("java.util.function.")){
                        // A JVM-generated class name is diagnostic, never a reconstruction key.
                        if(callbacks.size()<128)callbacks.add(Map.of("path",path,"runtimeType",type,"node",id,"policy","REBUILD_AND_VERIFY_IN_SHADOW"));
                        block("CALLBACK_REQUIRES_REBIND",path);
                    }
                    if(node.containsKey("predicateOperands"))add(node.get("predicateOperands"),path+"/predicateOperands",depth+1);
                    if(node.containsKey("state"))add(node.get("state"),path+"/state",depth+1);
                    if(node.containsKey("fields"))add(node.get("fields"),path,depth+1);
                    if(node.containsKey("value"))add(node.get("value"),path+"/value",depth+1);
                    if(node.get("entries") instanceof List<?> entries){
                        for(int i=0;i<entries.size();i++){
                            Object entry=entries.get(i);
                            if(entry instanceof List<?> pair && pair.size()==2 && pair.get(0) instanceof String name){
                                add(pair.get(1),path+"/"+name,depth+1);
                            }else add(entry,path+"/["+i+"]",depth+1);
                        }
                    }
                    return;
                }
                if(map.get("registry") instanceof String kind && map.get("id") instanceof String id)registry.add(kind+"="+id);
                if(map.get("classRef") instanceof String name)classes.add(name);
                if(map.get("external") instanceof String name)external.add(name);
                if(map.get("entityRef") instanceof String uuid && !actors.contains(uuid))block("ENTITY_OUTSIDE_SNAPSHOT "+uuid,path);
                if(map.get("unsupported") instanceof String reason)block(reason,path);
                // Descriptor contents can contain structured values (e.g. fluid properties).
                for(var entry:map.entrySet())add(entry.getValue(),path+"/"+entry.getKey(),depth+1);
            }else if(value instanceof List<?> list){for(int i=0;i<list.size();i++)add(list.get(i),path+"/["+i+"]",depth+1);}
        }
        void block(String reason,String path){
            if(blockers.containsKey(reason) || blockers.size()<128)blockers.merge(reason,1,Integer::sum);else blockers.merge("OTHER_BLOCKERS",1,Integer::sum);
            if(examples.size()<128)examples.add(Map.of("reason",reason,"path",path));
        }
    }
}
