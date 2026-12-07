package com.fredoseep.combat.sandbox;

import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.server.network.ServerPlayerEntity;
import java.util.function.Function;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Box;
import net.minecraft.util.registry.Registry;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/** Explicit, read-only base projection. Not NBT, a complete actor clone, or an AI restorer. */
public final class CombatActorBase {
    private CombatActorBase(){}
    public static Map<String,Object> capture(Entity entity){
        Map<String,Object> out=new LinkedHashMap<>();Box b=entity.getBoundingBox();var v=entity.getVelocity();
        out.put("loadout",CombatActorLoadout.capture(entity));out.put("schema","fredobot-actor-base/1");out.put("uuid",entity.getUuid().toString());out.put("type",Registry.ENTITY_TYPE.getId(entity.getType()).toString());out.put("entityId",entity.getEntityId());
        out.put("position",List.of(entity.getX(),entity.getY(),entity.getZ()));out.put("velocity",List.of(v.x,v.y,v.z));out.put("rotation",List.of(entity.yaw,entity.pitch));
        out.put("box",List.of(b.minX,b.minY,b.minZ,b.maxX,b.maxY,b.maxZ));out.put("pose",entity.getPose().name());out.put("onGround",entity.isOnGround());out.put("age",entity.age);out.put("fallDistance",entity.fallDistance);
        out.put("player",entity instanceof PlayerEntity);out.put("mob",entity instanceof MobEntity);out.put("projectile",entity instanceof ProjectileEntity);
        if(entity instanceof LivingEntity living){out.put("health",living.getHealth());out.put("headYaw",living.headYaw);out.put("bodyYaw",living.bodyYaw);}
        if(entity instanceof PlayerEntity player){out.put("gameMode",player instanceof ServerPlayerEntity serverPlayer?serverPlayer.interactionManager.getGameMode().name():player.isSpectator()?"SPECTATOR":player.isCreative()?"CREATIVE":"SURVIVAL");out.put("creative",player.isCreative());out.put("spectator",player.isSpectator());}
        if(entity instanceof MobEntity mob){LivingEntity target=mob.getTarget();out.put("target",target==null?"":target.getUuid().toString());out.put("sourceAiDisabled",mob.isAiDisabled());}
        if(entity instanceof ProjectileEntity){
            // getOwner() may lazily fill its entity-id cache in vanilla. Read the existing UUID only.
            Object owner=readOwnerUuid((ProjectileEntity)entity);
            if(owner!=null && !(owner instanceof UUID))throw new IllegalStateException("ACTOR_OWNER_UUID_UNSUPPORTED");out.put("owner",owner==null?"":owner.toString());
        }
        return Map.copyOf(out);
    }
    public record Restored(Map<String,Object> report,List<Entity> entities){}
    public static Restored restore(ServerWorld world,List<?> actors,Function<Map<String,Object>,ServerPlayerEntity> playerFactory)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw new IllegalStateException("ACTOR_RESTORE_REQUIRES_WORKER");
        if(actors.isEmpty() || actors.size()>256)throw new IllegalStateException("ACTOR_BASE_COUNT_INVALID");
        Map<UUID,Entity> entities=new LinkedHashMap<>();Map<UUID,Map<String,Object>> states=new LinkedHashMap<>();Set<Integer> ids=new HashSet<>();
        int players=0,mobs=0,projectiles=0,targets=0,owners=0;
        for(Object entry:actors){
            Map<String,Object> actor=map(entry),state=map(actor.get("base"));UUID uuid=UUID.fromString(string(state,"uuid"));
            if(!"fredobot-actor-base/1".equals(state.get("schema")) || !uuid.toString().equals(actor.get("uuid")) || !string(state,"type").equals(actor.get("type")))throw new IllegalStateException("ACTOR_BASE_IDENTITY_MISMATCH");
            int id=integer(state,"entityId");if(!ids.add(id) || entities.containsKey(uuid))throw new IllegalStateException("ACTOR_DUPLICATE_ID");
            EntityType<?> type=Registry.ENTITY_TYPE.getOrEmpty(new Identifier(string(state,"type"))).orElseThrow(()->new IllegalStateException("ACTOR_UNKNOWN_TYPE"));Entity entity;
            if(Boolean.TRUE.equals(state.get("player"))){
                if(type!=EntityType.PLAYER)throw new IllegalStateException("ACTOR_PLAYER_TYPE_MISMATCH");players++;
                entity=playerFactory.apply(state);
            }else{entity=type.create(world);if(entity==null)throw new IllegalStateException("ACTOR_FACTORY_UNAVAILABLE");}
            if(!(entity instanceof LivingEntity || entity instanceof ProjectileEntity) || Boolean.TRUE.equals(state.get("mob"))!=(entity instanceof MobEntity) || Boolean.TRUE.equals(state.get("projectile"))!=(entity instanceof ProjectileEntity))throw new IllegalStateException("ACTOR_CATEGORY_MISMATCH");
            entity.setUuid(uuid);entity.setEntityId(id);List<?> p=list(state,"position",3),r=list(state,"rotation",2),v=list(state,"velocity",3),b=list(state,"box",6);
            entity.refreshPositionAndAngles(number(p,0),number(p,1),number(p,2),(float)number(r,0),(float)number(r,1));entity.setPose(EntityPose.valueOf(string(state,"pose")));
            entity.setVelocity(number(v,0),number(v,1),number(v,2));entity.setOnGround(bool(state,"onGround"));entity.age=integer(state,"age");entity.fallDistance=(float)number(state,"fallDistance");
            entity.setBoundingBox(new Box(number(b,0),number(b,1),number(b,2),number(b,3),number(b,4),number(b,5)));
            CombatActorLoadout.restore(entity,map(state.get("loadout")));
            if(entity instanceof LivingEntity living){living.setHealth((float)number(state,"health"));living.headYaw=(float)number(state,"headYaw");living.bodyYaw=(float)number(state,"bodyYaw");}
            if(entity instanceof MobEntity mob){mob.setAiDisabled(true);mobs++;}if(entity instanceof ProjectileEntity)projectiles++;
            entities.put(uuid,entity);states.put(uuid,state);
        }
        // Worker-owned actors keep source IDs. New vanilla projectiles must allocate above them;
        // setEntityId does not advance vanilla's static allocation counter.
        reserveDynamicIds(ids.stream().mapToInt(Integer::intValue).max().orElse(0));
        // Bind only after all identities exist. Never silently substitute null for an external target.
        for(var entry:entities.entrySet()){
            Entity e=entry.getValue();Map<String,Object> state=states.get(entry.getKey());
            if(e instanceof MobEntity mob){String ref=string(state,"target");if(!ref.isEmpty()){Entity target=resolve(entities,ref);if(!(target instanceof LivingEntity living))throw new IllegalStateException("ACTOR_TARGET_NOT_LIVING");mob.setTarget(living);targets++;}}
            if(e instanceof ProjectileEntity projectile){String ref=string(state,"owner");if(!ref.isEmpty()){projectile.setOwner(resolve(entities,ref));owners++;}}
        }
        List<Object> verified=new ArrayList<>();
        for(var entry:entities.entrySet()){
            Entity e=entry.getValue();Map<String,Object> expected=new LinkedHashMap<>(states.get(entry.getKey()));Map<String,Object> actual=new LinkedHashMap<>(capture(e));
            // Shadow mobs remain disabled. Source AI flag is diagnostic, not a restored runtime state.
            if(e instanceof MobEntity)actual.put("sourceAiDisabled",expected.get("sourceAiDisabled"));
            if(!CombatSnapshotIO.hash(expected).equals(CombatSnapshotIO.hash(actual)))throw new IllegalStateException("ACTOR_BASE_ROUNDTRIP_MISMATCH "+entry.getKey());
            if(e.world!=world || e instanceof MobEntity mob && !mob.isAiDisabled())throw new IllegalStateException("ACTOR_SHADOW_BINDING_MISMATCH");verified.add(actual);
        }
        // No ticks are performed on these actors. Even the player is a network-free PlayerEntity proxy.
        Map<String,Object> report=Map.ofEntries(Map.entry("schema","fredobot-actor-base-report/1"),Map.entry("actorCount",entities.size()),Map.entry("playerProxyCount",0),Map.entry("serverPlayerCount",players),Map.entry("mobCount",mobs),Map.entry("projectileCount",projectiles),Map.entry("targetBindings",targets),Map.entry("ownerBindings",owners),Map.entry("projectionHash",CombatSnapshotIO.hash(Map.of("actors",verified))),Map.entry("baseRoundtripVerified",true),Map.entry("allActorsBoundToShadowWorld",true),Map.entry("registeredInWorld",false),Map.entry("restoredActorTicks",0),Map.entry("aiStateRestored",false),Map.entry("loadoutSummary",CombatActorLoadout.summary(verified)),Map.entry("equipmentRestored",true),Map.entry("inventoryRestored",true),Map.entry("attributeProjectionVerified",true),Map.entry("allMobAiDisabled",true));
        return new Restored(report,List.copyOf(entities.values()));
    }
    private static void reserveDynamicIds(int maximum)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw new IllegalStateException("ENTITY_ID_RESERVATION_REQUIRES_WORKER");
        List<Field> fields=List.of(Entity.class.getDeclaredFields()).stream().filter(f->Modifier.isStatic(f.getModifiers()) && f.getType()==AtomicInteger.class).toList();if(fields.size()!=1)throw new IllegalStateException("ENTITY_ID_COUNTER_LAYOUT");Field field=fields.get(0);field.setAccessible(true);((AtomicInteger)field.get(null)).accumulateAndGet(Math.addExact(maximum,1),Math::max);
    }
    private static UUID readOwnerUuid(ProjectileEntity projectile){
        // Structural lookup survives named/intermediary mappings; 1.16.1 has one UUID field here.
        List<Field> fields=List.of(ProjectileEntity.class.getDeclaredFields()).stream().filter(f->!Modifier.isStatic(f.getModifiers()) && f.getType()==UUID.class).toList();
        if(fields.size()!=1)throw new IllegalStateException("ACTOR_OWNER_FIELD_LAYOUT_UNSUPPORTED");
        try{Field field=fields.get(0);if(!field.trySetAccessible())throw new IllegalStateException("ACTOR_OWNER_FIELD_INACCESSIBLE");return (UUID)field.get(projectile);}catch(IllegalAccessException error){throw new IllegalStateException("ACTOR_OWNER_FIELD_INACCESSIBLE",error);}
    }
    private static Entity resolve(Map<UUID,Entity> entities,String ref){Entity e=entities.get(UUID.fromString(ref));if(e==null)throw new IllegalStateException("ACTOR_REFERENCE_OUTSIDE_SNAPSHOT "+ref);return e;}
    @SuppressWarnings("unchecked")private static Map<String,Object> map(Object value){if(!(value instanceof Map<?,?> m))throw new IllegalStateException("ACTOR_BASE_MISSING");return (Map<String,Object>)m;}
    private static String string(Map<String,Object> m,String key){if(!(m.get(key) instanceof String s))throw new IllegalStateException("ACTOR_STRING_REQUIRED "+key);return s;}
    private static boolean bool(Map<String,Object> m,String key){if(!(m.get(key) instanceof Boolean b))throw new IllegalStateException("ACTOR_BOOLEAN_REQUIRED "+key);return b;}
    private static int integer(Map<String,Object> m,String key){double v=number(m,key);if(v!=Math.rint(v) || v<Integer.MIN_VALUE || v>Integer.MAX_VALUE)throw new IllegalStateException("ACTOR_INTEGER_REQUIRED "+key);return (int)v;}
    private static double number(Map<String,Object> m,String key){return finite(m.get(key));}
    private static double number(List<?> a,int i){return finite(a.get(i));}
    private static double finite(Object value){if(!(value instanceof Number n) || !Double.isFinite(n.doubleValue()))throw new IllegalStateException("ACTOR_FINITE_NUMBER_REQUIRED");return n.doubleValue();}
    private static List<?> list(Map<String,Object> m,String key,int size){if(!(m.get(key) instanceof List<?> a) || a.size()!=size)throw new IllegalStateException("ACTOR_LIST_REQUIRED "+key);return a;}
}
