package com.fredoseep.combat.sandbox;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/** Reads supported JDK default-factory closures. No source predicate is invoked.
 * Module access is supplied normally by --add-opens, never forced open here. */
public final class ReadOnlyPredicateComposition {
    public static final String VM_ARGUMENT="--add-opens=java.base/java.util.function=ALL-UNNAMED";
    private static final Predicate<Object> LEFT=new Marker(),RIGHT=new Marker();
    private static final List<Prototype> PROTOTYPES=List.of(new Prototype("AND",LEFT.and(RIGHT)),new Prototype("OR",LEFT.or(RIGHT)),new Prototype("NOT",LEFT.negate()));
    private record Prototype(String operation,Predicate<Object> closure){}
    private static final class Marker implements Predicate<Object>{@Override public boolean test(Object value){throw new AssertionError("PROTOTYPE_MUST_NOT_EXECUTE");}}
    public record Description(String operation,List<Predicate<?>> operands,boolean readable){}
    private ReadOnlyPredicateComposition(){}
    public static Description describe(Object callback){
        for(Prototype prototype:PROTOTYPES){
            // JDK invokedynamic factories share a closure Class for one call site. No generated
            // lambda ordinal/address, foreign class name, or source method execution is used.
            if(callback==null || callback.getClass()!=prototype.closure.getClass())continue;
            Predicate<?> left=null,right=null;int count=0;
            try{
                for(Field field:callback.getClass().getDeclaredFields()){
                    if(Modifier.isStatic(field.getModifiers()))continue;count++;
                    if(field.getType()!=Predicate.class || !field.trySetAccessible())return new Description(prototype.operation,List.of(),false);
                    Object marker=field.get(prototype.closure),captured=field.get(callback);
                    if(!(captured instanceof Predicate<?> predicate))throw new IllegalStateException("PREDICATE_CAPTURE_TYPE");
                    if(marker==LEFT)left=predicate;else if(marker==RIGHT)right=predicate;else throw new IllegalStateException("PREDICATE_PROTOTYPE_LAYOUT");
                }
            }catch(IllegalAccessException error){return new Description(prototype.operation,List.of(),false);}
            int arity=prototype.operation.equals("NOT")?1:2;
            if(count!=arity || left==null || arity==2 && right==null)throw new IllegalStateException("PREDICATE_CAPTURE_LAYOUT");
            List<Predicate<?>> operands=new ArrayList<>();operands.add(left);if(arity==2)operands.add(right);
            return new Description(prototype.operation,List.copyOf(operands),true);
        }
        return null;
    }
}
