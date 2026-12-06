package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;

import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.ai.control.MoveControl;
import net.minecraft.entity.ai.control.LookControl;
import net.minecraft.entity.ai.control.JumpControl;
import net.minecraft.entity.ai.control.BodyControl;
import net.minecraft.server.world.ServerWorld;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Worker-only controller and LivingEntity primitive projection. No controller tick,
 * movement command, AI tick, data-tracker replacement or arbitrary object factory. */
public final class CombatMotionState {
    public record Restored(Map<String,Object> report,Map<Integer,Object> bindings){}
    private static final List<Class<?>> CONTROLS=List.of(MoveControl.class,LookControl.class,JumpControl.class,BodyControl.class);
    private final ServerWorld world;
    private final CombatRuntimeGraph graph;
    private final Map<Integer,Object> bindings=new LinkedHashMap<>();
    private final IdentityHashMap<Object,Integer> reverse=new IdentityHashMap<>();
    private final List<Object> verified=new ArrayList<>(),deferred=new ArrayList<>();
    private int livingCount,mobCount,controllerCount,scalarWrites,ownerBindings,constants;

    private CombatMotionState(ServerWorld world,Map<String,Object> snapshot,Map<Integer,Object> existing){
        this.world=world;graph=new CombatRuntimeGraph(world,snapshot);
        existing.forEach((id,value)->{bindings.put(id,value);Integer other=reverse.put(value,id);if(other!=null && !other.equals(id))throw fail("EXISTING_ALIAS_MISMATCH");});
    }
    public static Restored restore(ServerWorld world,Map<String,Object> snapshot,Map<Integer,Object> existing)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");
        return new CombatMotionState(world,snapshot,existing).run(snapshot);
    }
    public static boolean isControllerType(Class<?> type){return CONTROLS.stream().anyMatch(base->base.isAssignableFrom(type));}

    private Restored run(Map<String,Object> snapshot)throws Exception{
        if(!(snapshot.get("actors") instanceof List<?> actors))throw fail("ACTORS_MISSING");
        // Validate every Mob before any scalar writes, rather than disabling AI as a side effect.
        for(Object raw:actors){Entity entity=resolve(map(raw));if(entity instanceof MobEntity mob && !mob.isAiDisabled())throw fail("MOB_AI_MUST_REMAIN_DISABLED");}
        for(Object raw:actors){Entity entity=resolve(map(raw));if(!(entity instanceof LivingEntity living))continue;
            Map<String,Object> source=graph.entries(graph.roots.get(entity.getUuid().toString()));livingCount++;
            // Deliberately bounded to mutable primitives declared by LivingEntity. This includes
            // movement inputs, jump cooldown, swing/use counters and damage timers, not their
            // companion ItemStack, tracked flags, effect instances or DamageSource objects.
            for(Field field:fieldMap(living).values())if(field.getDeclaringClass()==LivingEntity.class && field.getType().isPrimitive() && !Modifier.isFinal(field.getModifiers())){
                if(!source.containsKey(key(field)))throw fail("LIVING_FIELD_MISSING "+key(field));
                scalar(living,field,source.get(key(field)),entity.getUuid()+"/living");
            }
            if(!(living instanceof MobEntity mob))continue;mobCount++;
            for(Class<?> type:CONTROLS){Field root=unique(MobEntity.class,type);Object ref=source.get(key(root)),target=read(root,mob);int id=graph.id(ref);
                if(target==null || !target.getClass().getName().equals(graph.node(ref).get("type")))throw fail("CONTROLLER_TYPE_MISMATCH "+key(root));
                Object prior=bindings.putIfAbsent(id,target);Integer other=reverse.putIfAbsent(target,id);
                if(prior!=null && prior!=target || other!=null && other!=id)throw fail("CONTROLLER_ALIAS_MISMATCH");
                restoreController(mob,target,graph.fields(ref),entity.getUuid()+"/"+key(root));controllerCount++;
            }
        }
        Map<String,Object> report=Map.ofEntries(Map.entry("schema","fredobot-motion-state/1"),Map.entry("livingCount",livingCount),Map.entry("mobCount",mobCount),Map.entry("controllerCount",controllerCount),Map.entry("scalarFieldsWritten",scalarWrites),Map.entry("ownerBindingsVerified",ownerBindings),Map.entry("constantFieldsVerified",constants),Map.entry("deferredFields",List.copyOf(deferred)),Map.entry("projectionHash",CombatSnapshotIO.hash(Map.of("fields",verified))),Map.entry("controllerProjectionVerified",deferred.isEmpty()),Map.entry("livingScalarProjectionVerified",true),Map.entry("referenceAliasesVerified",true),Map.entry("fullActionStateRestored",false),Map.entry("aiStateRestored",false),Map.entry("restoredActorTicks",0),Map.entry("controllerTicks",0));
        return new Restored(report,Map.copyOf(bindings));
    }
    private Entity resolve(Map<String,Object> actor){Entity entity=world.getEntity(UUID.fromString((String)actor.get("uuid")));if(entity==null || entity.world!=world)throw fail("ENTITY_NOT_REGISTERED");return entity;}
    private void restoreController(MobEntity owner,Object target,Map<String,Object> source,String path)throws Exception{
        Map<String,Field> fields=fieldMap(target);if(!source.keySet().equals(fields.keySet()))throw fail("CONTROLLER_FIELD_LAYOUT "+path);
        for(var entry:fields.entrySet()){Field field=entry.getValue();Class<?> type=field.getType();Object value=source.get(entry.getKey());
            if(type.isPrimitive() || type.isEnum() || type==String.class){scalar(target,field,value,path);continue;}
            if(Entity.class.isAssignableFrom(type)){
                Object current=read(field,target),expected=graph.decode(value,type);
                // The native controller must remain attached to exactly its own shadow Mob.
                if(expected!=owner || current!=owner)throw fail("CONTROLLER_OWNER_MISMATCH "+path+"/"+key(field));
                ownerBindings++;verified.add(row(path,field,value));continue;
            }
            if(deferred.size()>=128)throw fail("DEFERRED_LIMIT");
            deferred.add(Map.of("path",path+"/"+key(field),"reason","UNSUPPORTED_CONTROLLER_FIELD "+type.getName()));
        }
    }
    private void scalar(Object target,Field field,Object encoded,String path)throws Exception{
        Object expected=graph.decode(encoded,field.getType()),current=read(field,target);
        if(Modifier.isFinal(field.getModifiers())){if(!Objects.equals(expected,current))throw fail("CONTROLLER_CONSTANT_MISMATCH "+path+"/"+key(field));constants++;}
        else{field.set(target,expected);scalarWrites++;}
        Object observed=encode(read(field,target));if(!CombatSnapshotIO.hash(Map.of("v",encoded)).equals(CombatSnapshotIO.hash(Map.of("v",observed))))throw fail("SCALAR_ROUNDTRIP "+path+"/"+key(field));
        verified.add(row(path,field,observed));
    }
    private static Map<String,Object> row(String path,Field field,Object value){return Map.of("path",path+"/"+key(field),"value",value);}
    private static IllegalStateException fail(String reason){return new IllegalStateException("MOTION_STATE_"+reason);}
}
