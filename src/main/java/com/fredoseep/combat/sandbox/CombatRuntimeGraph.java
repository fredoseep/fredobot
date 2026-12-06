package com.fredoseep.combat.sandbox;

import net.minecraft.entity.Entity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.math.Box;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.LinkedHashMap;
import java.util.UUID;

/** Shared bounded snapshot reader and native field codec. No snapshot class loading or
 * Java object deserialization; writes are performed only by the worker restorers. */
final class CombatRuntimeGraph {
    final ServerWorld world;
    final List<?> nodes;
    final Map<String,Object> roots;
    CombatRuntimeGraph(ServerWorld world,Map<String,Object> snapshot){
        this.world=world;Map<String,Object> graph=map(snapshot.get("runtime"));
        if(Boolean.TRUE.equals(graph.get("limited")) || !(graph.get("nodes") instanceof List<?> list) || list.size()>4096)throw fail("GRAPH_LIMIT_OR_MISSING");nodes=list;roots=entries(graph.get("root"));
    }
    Object decode(Object encoded,Class<?> type){
        if(encoded instanceof Map<?,?> m){
            if(Boolean.TRUE.equals(m.get("null"))){if(type.isPrimitive())throw fail("NULL_PRIMITIVE");return null;}
            if(type==float.class)return Float.intBitsToFloat(Integer.parseUnsignedInt((String)m.get("floatBits"),16));
            if(type==double.class)return Double.longBitsToDouble(Long.parseUnsignedLong((String)m.get("doubleBits"),16));
            if(Entity.class.isAssignableFrom(type)){Entity entity=world.getEntity(UUID.fromString((String)m.get("entityRef")));if(entity==null || !type.isInstance(entity))throw fail("ENTITY_REFERENCE_UNAVAILABLE");return entity;}
            if(type.isEnum()){@SuppressWarnings({"unchecked","rawtypes"}) Object value=Enum.valueOf((Class)type,(String)m.get("name"));if(!type.getName().equals(m.get("enum")))throw fail("ENUM_TYPE");return value;}
            if(type==Class.class)return m.get("classRef"); // Compare with an existing Class, never load a snapshot class.
            if(type==BlockPos.class){List<?> v=(List<?>)m.get("blockPos");return new BlockPos(((Number)v.get(0)).intValue(),((Number)v.get(1)).intValue(),((Number)v.get(2)).intValue());}
            if(type==Box.class){List<?> v=(List<?>)m.get("box");return new Box(((Number)v.get(0)).doubleValue(),((Number)v.get(1)).doubleValue(),((Number)v.get(2)).doubleValue(),((Number)v.get(3)).doubleValue(),((Number)v.get(4)).doubleValue(),((Number)v.get(5)).doubleValue());}
            if(type==Vec3d.class){List<?> v=(List<?>)m.get("vec3");return new Vec3d(((Number)v.get(0)).doubleValue(),((Number)v.get(1)).doubleValue(),((Number)v.get(2)).doubleValue());}
            if(type==char.class)return (char)((Number)m.get("char")).intValue();
        }
        if(type==boolean.class && encoded instanceof Boolean || type==String.class && encoded instanceof String)return encoded;
        if(encoded instanceof Number n){if(type==int.class)return n.intValue();if(type==long.class)return n.longValue();if(type==short.class)return n.shortValue();if(type==byte.class)return n.byteValue();}
        throw fail("SCALAR_DESCRIPTOR_UNSUPPORTED "+type.getName());
    }
    static Object encode(Object value){
        if(value==null)return Map.of("null",true);if(value instanceof Float f)return Map.of("floatBits",Integer.toHexString(Float.floatToRawIntBits(f)));if(value instanceof Double d)return Map.of("doubleBits",Long.toHexString(Double.doubleToRawLongBits(d)));
        if(value instanceof Enum<?> e)return Map.of("enum",e.getDeclaringClass().getName(),"name",e.name());if(value instanceof Entity e)return Map.of("entityRef",e.getUuid().toString());if(value instanceof Class<?> c)return Map.of("classRef",c.getName());if(value instanceof Character c)return Map.of("char",(int)c);
        if(value instanceof Box b)return Map.of("box",List.of(b.minX,b.minY,b.minZ,b.maxX,b.maxY,b.maxZ));
        if(value instanceof BlockPos p)return Map.of("blockPos",List.of(p.getX(),p.getY(),p.getZ()));if(value instanceof Vec3d v)return Map.of("vec3",List.of(v.x,v.y,v.z));return value;
    }
    Map<String,Object> node(Object ref){return map(nodes.get(id(ref)));}
    int id(Object ref){Map<String,Object> m=map(ref);if(!(m.get("ref") instanceof Number n) || n.doubleValue()!=n.intValue() || n.intValue()<0 || n.intValue()>=nodes.size())throw fail("NODE_REFERENCE");int id=n.intValue();Map<String,Object> node=map(nodes.get(id));if(!(node.get("id") instanceof Number saved) || saved.intValue()!=id)throw fail("NODE_ID");return id;}
    List<?> values(Object ref){Object entries=node(ref).get("entries");if(!(entries instanceof List<?> list) || list.size()>8192)throw fail("ENTRIES_MISSING");return list;}
    Map<String,Object> entries(Object ref){Map<String,Object> result=new LinkedHashMap<>();for(Object raw:values(ref)){if(!(raw instanceof List<?> pair) || pair.size()!=2 || !(pair.get(0) instanceof String key) || result.put(key,pair.get(1))!=null)throw fail("MAP_ENTRY");}return result;}
    Map<String,Object> fields(Object ref){return entries(node(ref).get("fields"));}
    @SuppressWarnings("unchecked")static Map<String,Object> map(Object value){if(!(value instanceof Map<?,?> m))throw fail("DATA_MISSING");return (Map<String,Object>)m;}
    static Map<String,Field> fieldMap(Object object){Map<String,Field> result=new TreeMap<>();for(Class<?> type=object.getClass();type!=null && type!=Object.class;type=type.getSuperclass())for(Field field:type.getDeclaredFields())if(!Modifier.isStatic(field.getModifiers()))result.put(key(field),field);return result;}
    static Field field(Object object,String key){Field field=fieldMap(object).get(key);if(field==null)throw fail("OWNER_FIELD_MISSING "+key);return field;}
    static Field unique(Class<?> type,Class<?> fieldType){List<Field> fields=List.of(type.getDeclaredFields()).stream().filter(f->!Modifier.isStatic(f.getModifiers()) && f.getType()==fieldType).toList();if(fields.size()!=1)throw fail("NATIVE_FIELD_LAYOUT "+type.getName());return fields.get(0);}
    static String key(Field field){return field.getDeclaringClass().getName()+"#"+field.getName();}
    static Object read(Field field,Object target){try{if(!field.trySetAccessible())throw fail("FIELD_ACCESS");return field.get(target);}catch(IllegalAccessException e){throw new IllegalStateException(e);}}
    static IllegalStateException fail(String reason){return new IllegalStateException("RUNTIME_GRAPH_"+reason);}
}
