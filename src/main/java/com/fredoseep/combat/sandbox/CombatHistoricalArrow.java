package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.Vec3d;

/** Narrow historical-reference projection, never a projectile simulation or live world actor. */
public final class CombatHistoricalArrow {
    private CombatHistoricalArrow(){}
    public static boolean eligible(Entity entity){return entity.getClass()==ArrowEntity.class && entity.removed;}
    public static Map<String,Object> capture(Entity entity){
        if(!eligible(entity))throw fail("UNSUPPORTED_ENTITY");Vec3d velocity=entity.getVelocity();
        return Map.of("schema","fredobot-historical-arrow/1","uuid",entity.getUuid().toString(),"type","minecraft:arrow","class",ArrowEntity.class.getName(),"position",List.of(entity.getX(),entity.getY(),entity.getZ()),"velocity",List.of(velocity.x,velocity.y,velocity.z),"yaw",encode(entity.yaw),"pitch",encode(entity.pitch),"removed",true);
    }
    static ArrowEntity restore(ServerWorld world,Map<String,Object> saved,int localEntityId){
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw fail("WORKER_REQUIRED");
        if(!"fredobot-historical-arrow/1".equals(saved.get("schema")) || !"minecraft:arrow".equals(saved.get("type")) || !ArrowEntity.class.getName().equals(saved.get("class")) || !Boolean.TRUE.equals(saved.get("removed")))throw fail("DESCRIPTOR");
        if(localEntityId>=0 || world.getEntityById(localEntityId)!=null)throw fail("LOCAL_ID_COLLISION");
        UUID uuid=UUID.fromString((String)saved.get("uuid"));if(world.getEntity(uuid)!=null)throw fail("UUID_ALREADY_REGISTERED");
        List<?> position=vector(saved.get("position")),velocity=vector(saved.get("velocity"));float yaw=floating(saved.get("yaw")),pitch=floating(saved.get("pitch"));
        ArrowEntity arrow=new ArrowEntity(EntityType.ARROW,world);arrow.setUuid(uuid);arrow.setEntityId(localEntityId);arrow.refreshPositionAndAngles(number(position.get(0)),number(position.get(1)),number(position.get(2)),yaw,pitch);arrow.setVelocity(number(velocity.get(0)),number(velocity.get(1)),number(velocity.get(2)));arrow.removed=true;
        if(!CombatSnapshotIO.hash(saved).equals(CombatSnapshotIO.hash(capture(arrow))))throw fail("ROUNDTRIP");verifyDetached(world,arrow);return arrow;
    }
    static void verifyDetached(ServerWorld world,ArrowEntity arrow){
        if(arrow.world!=world || !arrow.removed || world.getEntity(arrow.getUuid())!=null || world.getEntityById(arrow.getEntityId())!=null || !world.getEntities(Entity.class,arrow.getBoundingBox().expand(.01),entity->entity==arrow).isEmpty())throw fail("REGISTERED_OR_CHANGED");
    }
    private static List<?> vector(Object value){if(!(value instanceof List<?> list) || list.size()!=3)throw fail("VECTOR");for(Object coordinate:list)number(coordinate);return list;}
    private static double number(Object value){if(!(value instanceof Number n) || !Double.isFinite(n.doubleValue()))throw fail("NONFINITE_COORDINATE");return n.doubleValue();}
    private static float floating(Object value){float number=Float.intBitsToFloat(Integer.parseUnsignedInt((String)map(value).get("floatBits"),16));if(!Float.isFinite(number))throw fail("NONFINITE_ROTATION");return number;}
    private static IllegalStateException fail(String reason){return new IllegalStateException("HISTORICAL_ARROW_"+reason);}
}
