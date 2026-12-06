package com.fredoseep.combat.sandbox;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import net.minecraft.entity.attribute.EntityAttributeModifier;

/** Constant-capture projection only. Never calls getName()/Supplier.get() on a source modifier. */
public final class ReadOnlyModifierName {
    private ReadOnlyModifierName(){}
    public static Map<String,Object> capture(EntityAttributeModifier modifier){
        Object callback=null;for(Field field:EntityAttributeModifier.class.getDeclaredFields())if(!Modifier.isStatic(field.getModifiers()) && field.getType()==Supplier.class){callback=CombatRuntimeGraph.read(field,modifier);break;}
        if(callback!=null && callback.getClass().isSynthetic() && callback.getClass().getNestHost()==EntityAttributeModifier.class){
            List<Object> captured=new ArrayList<>();for(Field field:CombatRuntimeGraph.fieldMap(callback).values())captured.add(CombatRuntimeGraph.read(field,callback));
            if(captured.size()==1 && captured.get(0) instanceof String name)return Map.of("kind","CONSTANT_CAPTURE","name",name);
        }
        return Map.of("kind","UNSUPPORTED_SUPPLIER","type",callback==null?"null":callback.getClass().getName());
    }
    static Map<String,Object> fromGraph(CombatRuntimeGraph graph,Object ref){
        Map<String,Object> node=graph.node(ref);if(node.get("callbackIdentity") instanceof Map<?,?> identity && Boolean.TRUE.equals(identity.get("synthetic")) && EntityAttributeModifier.class.getName().equals(identity.get("nestHost"))){
            List<Object> values=new ArrayList<>(graph.fields(ref).values());if(values.size()==1 && values.get(0) instanceof String name)return Map.of("kind","CONSTANT_CAPTURE","name",name);
        }
        return Map.of("kind","UNSUPPORTED_SUPPLIER","type",node.get("type"));
    }
    static String require(Map<String,Object> descriptor){
        if(!"CONSTANT_CAPTURE".equals(descriptor.get("kind")) || !(descriptor.get("name") instanceof String name))throw new IllegalStateException("MODIFIER_NAME_UNSUPPORTED_SUPPLIER");return name;
    }
}
