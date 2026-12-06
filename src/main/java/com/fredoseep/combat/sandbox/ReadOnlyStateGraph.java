package com.fredoseep.combat.sandbox;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectOutputStream;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.OptionalDouble;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.TreeMap;
import java.util.Arrays;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.Consumer;

/** Reads fields only. No constructors, setters, entity ticking or arbitrary toString calls.
 * This is a diagnostic transport graph, not an object restorer or a claim of replay completeness. */
public final class ReadOnlyStateGraph {
    public interface Leaves { Object describe(Object value); } // null means expand, not an absent leaf
    private record Pending(Object object,int depth,int id){}
    private final ArrayDeque<Pending> pending=new ArrayDeque<>();
    private final Leaves leaves;
    private final int maxNodes,maxDepth;
    private int values;
    private boolean limited;
    private final Map<String,Integer> issueCounts=new TreeMap<>();
    private final IdentityHashMap<Object,Integer> seen=new IdentityHashMap<>();
    private final List<Map<String,Object>> nodes=new ArrayList<>();
    private final List<String> issues=new ArrayList<>();
    public ReadOnlyStateGraph(Leaves leaves,int maxNodes,int maxDepth){this.leaves=leaves;this.maxNodes=maxNodes;this.maxDepth=maxDepth;}
    public Map<String,Object> capture(Map<String,Object> roots){
        seen.clear();nodes.clear();pending.clear();issues.clear();issueCounts.clear();limited=false;values=0;
        try{
            Object root=value(roots,0);
            // FIFO expansion gives shared objects their shortest root distance. Following
            // PathNode.previous recursively first can exhaust depth before a shallow alias is visited.
            while(!pending.isEmpty())expand(pending.removeFirst());
            return Map.of("root",root,"nodes",List.copyOf(nodes),"issues",List.copyOf(issues),"completeRead",issues.isEmpty(),"limited",limited,"issueCounts",Map.copyOf(issueCounts));
        }finally{pending.clear();seen.clear();}
    }
    /** Values remain live only until capture() finishes on the owning server thread. */
    public static Map<String,Object> fields(Object object){
        Map<String,Object> result=new TreeMap<>();
        for(Class<?> type=object.getClass();type!=Object.class && type!=null;type=type.getSuperclass()){
            for(Field field:type.getDeclaredFields()){
                if(Modifier.isStatic(field.getModifiers()))continue;
                String key=type.getName()+"#"+field.getName();
                try{if(!field.trySetAccessible())result.put(key,new Unreadable("ACCESS_DENIED"));else result.put(key,field.get(object));}
                catch(ReflectiveOperationException | RuntimeException failure){result.put(key,new Unreadable(failure.getClass().getSimpleName()));}
            }
        }
        return result;
    }
    private record Unreadable(String reason){}
    private Object value(Object object,int depth){
        if(++values>65536)return issue("VALUE_LIMIT");
        if(object==null)return Map.of("null",true);
        if(object instanceof String || object instanceof Boolean || object instanceof Byte || object instanceof Short || object instanceof Integer || object instanceof Long)return object;
        if(object instanceof Float f)return Map.of("floatBits",Integer.toHexString(Float.floatToRawIntBits(f)));
        if(object instanceof Double d)return Map.of("doubleBits",Long.toHexString(Double.doubleToRawLongBits(d)));
        if(object instanceof Character c)return Map.of("char",(int)c);
        if(object instanceof UUID id)return Map.of("uuid",id.toString());
        if(object instanceof Enum<?> e)return Map.of("enum",e.getDeclaringClass().getName(),"name",e.name());
        if(object instanceof Unreadable unreadable)return issue(unreadable.reason());
        Object leaf=leaves.describe(object);if(leaf!=null)return leaf;
        Integer prior=seen.get(object);if(prior!=null)return Map.of("ref",prior);
        if(depth>maxDepth)return issue("GRAPH_DEPTH_LIMIT type="+object.getClass().getName()+" depth="+depth+" maxDepth="+maxDepth);
        if(nodes.size()>=maxNodes)return issue("GRAPH_NODE_LIMIT type="+object.getClass().getName()+" nodes="+nodes.size()+" maxNodes="+maxNodes);
        int id=nodes.size();seen.put(object,id);Map<String,Object> node=new LinkedHashMap<>();nodes.add(node);
        node.put("id",id);node.put("type",object.getClass().getName());
        pending.addLast(new Pending(object,depth,id));
        return Map.of("ref",id);
    }
    private void expand(Pending item){
        Object object=item.object();int depth=item.depth(),id=item.id();Map<String,Object> node=nodes.get(id);
        if(object instanceof Predicate<?> || object instanceof Supplier<?> || object instanceof Consumer<?>)node.put("callbackIdentity",callbackIdentity(object));
        ReadOnlyPredicateComposition.Description composition=ReadOnlyPredicateComposition.describe(object);
        if(composition!=null){
            node.put("predicateOperation",composition.operation());
            if(!composition.readable())node.put("state",issue("PREDICATE_CAPTURE_ACCESS_REQUIRED "+composition.operation()));
            else{List<Object> operands=new ArrayList<>();for(Object operand:composition.operands())operands.add(value(operand,depth+1));node.put("predicateOperands",List.copyOf(operands));}
        }else if(object instanceof Random random){
            // Random.writeObject saves seed AND Gaussian-cache state without consuming a draw.
            if(random.getClass()!=Random.class)node.put("state",issue("CUSTOM_RANDOM "+random.getClass().getName()));
            else try{ByteArrayOutputStream bytes=new ByteArrayOutputStream();try(ObjectOutputStream out=new ObjectOutputStream(bytes)){out.writeObject(random);}node.put("randomState",Base64.getEncoder().encodeToString(bytes.toByteArray()));}
            catch(IOException failure){node.put("state",issue("RANDOM_SERIALIZATION "+failure.getClass().getName()));}
        }else if(object instanceof Optional<?> optional){
            node.put("present",optional.isPresent());if(optional.isPresent())node.put("value",value(optional.get(),depth+1));
        }else if(object instanceof OptionalInt optional){node.put("present",optional.isPresent());if(optional.isPresent())node.put("value",optional.getAsInt());
        }else if(object instanceof OptionalLong optional){node.put("present",optional.isPresent());if(optional.isPresent())node.put("value",optional.getAsLong());
        }else if(object instanceof OptionalDouble optional){node.put("present",optional.isPresent());if(optional.isPresent())node.put("value",value(optional.getAsDouble(),depth+1));
        }else if(object.getClass().isArray()){
            List<Object> entries=new ArrayList<>();int length=Array.getLength(object);node.put("length",length);
            for(int i=0;i<Math.min(length,8192) && values<65536;i++)entries.add(value(Array.get(object,i),depth+1));
            if(length>8192 || values>=65536)issue("ARRAY_OR_VALUE_LIMIT");node.put("entries",List.copyOf(entries));
        }else if(object instanceof Map<?,?> map){
            List<Map.Entry<?,?>> entries=new ArrayList<>();for(var entry:map.entrySet()){if(entries.size()>=8192){issue("MAP_LIMIT");break;}key(entry.getKey());entries.add(entry);}entries.sort(Comparator.comparing(e->key(e.getKey())));
            List<Object> items=new ArrayList<>();for(var e:entries){if(items.size()>=8192 || values>=65536){issue("MAP_OR_VALUE_LIMIT");break;}items.add(List.of(value(e.getKey(),depth+1),value(e.getValue(),depth+1)));}node.put("entries",List.copyOf(items));
        }else if(object instanceof Iterable<?> iterable){
            List<Object> items=new ArrayList<>();for(Object element:iterable){if(items.size()>=8192 || values>=65536){issue("ITERABLE_OR_VALUE_LIMIT");break;}items.add(value(element,depth+1));}node.put("entries",List.copyOf(items));
        }else if(object.getClass().getName().startsWith("java.") || object.getClass().getName().startsWith("sun."))node.put("state",issue("UNSUPPORTED_JDK "+object.getClass().getName()));
        else node.put("fields",value(fields(object),depth+1));
        nodes.set(id,Collections.unmodifiableMap(node));
    }
    public static Map<String,Object> callbackIdentity(Object callback){
        Class<?> type=callback.getClass();
        return Map.of("nestHost",type.getNestHost().getName(),"interfaces",Arrays.stream(type.getInterfaces()).map(Class::getName).sorted().toList(),"synthetic",type.isSynthetic(),"hidden",type.isHidden());
    }
    private String key(Object key){
        if(key==null)return "null";
        if(key instanceof Enum<?> e)return e.getDeclaringClass().getName()+":"+e.name();
        if(key instanceof String || key instanceof Byte || key instanceof Short || key instanceof Integer || key instanceof Long || key instanceof Float || key instanceof Double || key instanceof UUID || key instanceof Boolean || key instanceof Character)return key.getClass().getName()+":"+key;
        Object leaf=leaves.describe(key);
        if(leaf instanceof Map<?,?> encoded && !encoded.containsKey("external"))return key.getClass().getName()+":"+new String(CombatSnapshotIO.bytes(Map.of("key",leaf)),StandardCharsets.UTF_8);
        issue("NON_SCALAR_MAP_KEY "+key.getClass().getName());return key.getClass().getName();
    }
    private Object issue(String text){
        if(text.contains("LIMIT"))limited=true;
        if(issueCounts.containsKey(text) || issueCounts.size()<128)issueCounts.merge(text,1,Integer::sum);else issueCounts.merge("OTHER_ISSUES",1,Integer::sum);
        if(issues.size()<128 && !issues.contains(text))issues.add(text);
        return Map.of("unsupported",text);
    }
}
