package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.entity.mob.SkeletonEntity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.entity.projectile.PersistentProjectileEntity;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.potion.Potion;
import net.minecraft.potion.Potions;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.math.Box;

/** Explicitly armed test-fixture observation. No source setters, raycasts, RNG draws,
 * cancellation or argument substitution. Samples describe the native hit method boundary. */
public final class CombatArrowImpactCapture {
    private CombatArrowImpactCapture(){}
    public record Case(String name,UUID owner,UUID target){}
    private static final class Pending {
        final SkeletonEntity owner;final LivingEntity target;final Map<String,Object> frame;
        Pending(SkeletonEntity owner,LivingEntity target,Map<String,Object> frame){this.owner=owner;this.target=target;this.frame=frame;}
    }
    private static final class Session {
        final MinecraftServer server;final List<Case> cases;final List<Object> samples=new ArrayList<>(),issues=new ArrayList<>();final IdentityHashMap<ArrowEntity,Pending> pending=new IdentityHashMap<>();
        Session(MinecraftServer server,List<Case> cases){this.server=server;this.cases=List.copyOf(cases);}
    }
    private static Session active;
    public static synchronized void arm(MinecraftServer server,List<Case> cases){if(server==null || cases.isEmpty() || cases.size()>8 || cases.stream().map(Case::name).distinct().count()!=cases.size())throw new IllegalArgumentException("IMPACT_CASES");active=new Session(server,cases);}
    public static synchronized void stop(MinecraftServer server){if(active!=null && active.server==server)active=null;}
    public static synchronized Map<String,Object> snapshot(ServerWorld world){return journal(active!=null && active.server==world.getServer()?active:null);}
    public static synchronized Map<String,Object> diagnostics(MinecraftServer server){return journal(active!=null && active.server==server?active:null);}
    private static Map<String,Object> journal(Session session){return Map.of("schema","fredobot-arrow-impact-capture/1","status",session==null?"INACTIVE":"ARMED","samples",session==null?List.of():List.copyOf(session.samples),"issues",session==null?List.of():List.copyOf(session.issues),"sourceObserverWrites",0,"sourceObserverRngDraws",0);}
    public static synchronized int completed(MinecraftServer server){return active!=null && active.server==server?active.samples.size():0;}
    public static synchronized void before(PersistentProjectileEntity projectile,EntityHitResult hit){
        Session session=active;if(session==null || Boolean.getBoolean("fredobot.shadow.native") || projectile.getClass()!=ArrowEntity.class || !(projectile.world instanceof ServerWorld world) || world.getServer()!=session.server || !session.server.isOnThread())return;
        ArrowEntity arrow=(ArrowEntity)projectile;
        try{
            UUID ownerId=(UUID)read(unique(ProjectileEntity.class,UUID.class),arrow);Case selected=session.cases.stream().filter(c->c.owner().equals(ownerId) && c.target().equals(hit.getEntity().getUuid())).findFirst().orElse(null);if(selected==null || session.samples.stream().anyMatch(v->selected.name().equals(map(v).get("case"))))return;
            if(!(world.getEntity(ownerId) instanceof SkeletonEntity owner) || !(hit.getEntity() instanceof LivingEntity target))throw new UnsupportedOperationException("IMPACT_ENTITY_TYPES");
            CombatImpactActorState.requireProfile(owner);CombatImpactActorState.requireProfile(target);
            if(arrow.hasVehicle() || !arrow.getPassengerList().isEmpty() || arrow.getPierceLevel()!=0 || arrow.isNoClip() || arrow.isOnFire() || read(unique(ArrowEntity.class,Potion.class),arrow)!=Potions.EMPTY || !((Set<?>)read(unique(ArrowEntity.class,Set.class),arrow)).isEmpty())throw new UnsupportedOperationException("IMPACT_ARROW_PROFILE");
            if(world.isRaining() || world.isThundering() || !"minecraft:overworld".equals(world.getRegistryKey().getValue().toString()))throw new UnsupportedOperationException("IMPACT_WORLD_PROFILE");
            Box bounds=arrow.getBoundingBox().stretch(arrow.getVelocity()).expand(target instanceof ServerPlayerEntity?4:2).union(owner.getBoundingBox().expand(1)).union(target.getBoundingBox().expand(1));
            Map<String,Object> frame=new LinkedHashMap<>();frame.put("schema","fredobot-arrow-impact-sample/1");frame.put("case",selected.name());frame.put("owner",ownerId.toString());frame.put("target",target.getUuid().toString());frame.put("projectile",arrow.getUuid().toString());frame.put("worldTick",world.getTime());frame.put("worldTimeOfDay",world.getTimeOfDay());frame.put("dimension",world.getRegistryKey().getValue().toString());frame.put("hit",encode(hit.getPos()));frame.put("terrain",CombatArrowStepCapture.terrain(world,bounds));frame.put("before",states(arrow,owner,target));session.pending.put(arrow,new Pending(owner,target,frame));
        }catch(RuntimeException failure){issue(session,"HEAD",failure);}
    }
    public static synchronized void after(PersistentProjectileEntity projectile){Session session=active;if(session==null || Boolean.getBoolean("fredobot.shadow.native") || !session.server.isOnThread() || !(projectile instanceof ArrowEntity arrow))return;Pending pending=session.pending.remove(arrow);if(pending==null)return;try{if(!pending.target.isAlive())throw new IllegalStateException("IMPACT_LETHAL_UNSUPPORTED");pending.frame.put("after",states(arrow,pending.owner,pending.target));if(pending.target instanceof ServerPlayerEntity player)CombatMovementCapture.impact(player);session.samples.add(Map.copyOf(pending.frame));}catch(RuntimeException failure){issue(session,"RETURN",failure);}}
    static Map<String,Object> states(ArrowEntity arrow,SkeletonEntity owner,LivingEntity target){return Map.of("arrow",CombatArrowStepState.capture(arrow),"owner",CombatImpactActorState.capture(owner),"target",CombatImpactActorState.capture(target));}
    private static void issue(Session session,String phase,RuntimeException failure){if(session.issues.size()<8){session.issues.add(Map.of("phase",phase,"error",failure.toString()));System.err.println("[FredoArrowImpactObserver] "+phase+" "+failure);}}
}
