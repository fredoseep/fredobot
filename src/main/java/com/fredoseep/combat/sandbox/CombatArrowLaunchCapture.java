package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import net.minecraft.entity.Entity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;

/** Bounded observer journal. Hooks read fields only and never change a server entity,
 * consume a draw, call lazy getOwner(), cancel a method, or substitute its parameters. */
public final class CombatArrowLaunchCapture {
    private CombatArrowLaunchCapture(){}
    private static Session active;
    private static final int LIMIT=8;
    private static final class Session {
        final MinecraftServer server;final Set<UUID> owners;final List<Object> samples=new ArrayList<>(),issues=new ArrayList<>();final IdentityHashMap<ProjectileEntity,Map<String,Object>> pending=new IdentityHashMap<>();
        Session(MinecraftServer server,List<UUID> owners){this.server=server;this.owners=Set.copyOf(owners);}
    }
    /** Metadata publication only; no server state is read on the caller's client thread. */
    public static synchronized void arm(MinecraftServer server,List<UUID> owners){if(server==null || owners.isEmpty() || owners.size()>LIMIT)throw new IllegalArgumentException("ARROW_CAPTURE_SESSION");active=new Session(server,owners);}
    public static synchronized void stop(MinecraftServer server){if(active!=null && active.server==server)active=null;}
    public static synchronized int ownerCount(MinecraftServer server,List<UUID> owners){if(active==null || active.server!=server || !active.owners.equals(Set.copyOf(owners)))return 0;return (int)active.samples.stream().map(v->map(v).get("owner")).distinct().count();}
    public static synchronized Map<String,Object> snapshot(ServerWorld world,List<String> owners){
        Session session=active;boolean matches=session!=null && session.server==world.getServer() && session.owners.stream().map(UUID::toString).sorted().toList().equals(owners.stream().sorted().toList());
        return Map.of("schema","fredobot-arrow-launch-capture/1","status",matches?"ARMED":"INACTIVE","samples",matches?List.copyOf(session.samples):List.of(),"issues",matches?List.copyOf(session.issues):List.of(),"sourceRngDrawsByObserver",0,"sourceEntityWritesByObserver",0);
    }
    public static synchronized void before(ProjectileEntity projectile,double x,double y,double z,float speed,float divergence){
        Session session=active;if(session==null || Boolean.getBoolean("fredobot.shadow.native") || projectile.getClass()!=ArrowEntity.class || !(projectile.world instanceof ServerWorld world) || world.getServer()!=session.server || !session.server.isOnThread() || session.samples.size()+session.pending.size()>=LIMIT)return;
        try{UUID owner=(UUID)read(unique(ProjectileEntity.class,UUID.class),projectile);if(!session.owners.contains(owner))return;String ownerKey=owner.toString();long count=session.samples.stream().filter(v->ownerKey.equals(map(v).get("owner"))).count()+session.pending.values().stream().filter(v->ownerKey.equals(v.get("owner"))).count();if(count>=LIMIT/session.owners.size())return;if(session.pending.containsKey(projectile))throw new IllegalStateException("REENTRANT_LAUNCH");
            Map<String,Object> sample=new LinkedHashMap<>();sample.put("schema","fredobot-arrow-launch-sample/1");sample.put("owner",owner.toString());sample.put("projectile",projectile.getUuid().toString());sample.put("sourceTick",world.getTime());sample.put("position",List.of(encode(projectile.getX()),encode(projectile.getY()),encode(projectile.getZ())));sample.put("input",Map.of("direction",List.of(encode(x),encode(y),encode(z)),"speed",encode(speed),"divergence",encode(divergence)));sample.put("beforeRng",random(projectile).projection());session.pending.put(projectile,sample);
        }catch(RuntimeException failure){issue(session,"HEAD",failure);}
    }
    public static synchronized void after(ProjectileEntity projectile){
        Session session=active;if(session==null || Boolean.getBoolean("fredobot.shadow.native") || !session.server.isOnThread())return;Map<String,Object> sample=session.pending.remove(projectile);if(sample==null)return;
        try{sample.put("observed",kinematics(projectile));sample.put("afterRng",random(projectile).projection());session.samples.add(Map.copyOf(sample));}catch(RuntimeException failure){issue(session,"RETURN",failure);}
    }
    private static void issue(Session session,String phase,RuntimeException failure){if(session.issues.size()<LIMIT){session.issues.add(Map.of("phase",phase,"error",failure.toString()));System.err.println("[FredoArrowObserver] "+phase+" "+failure);}}
    static Random generator(ProjectileEntity projectile){return (Random)read(unique(Entity.class,Random.class),projectile);}
    static CombatRandomState.State random(ProjectileEntity projectile){return CombatRandomState.capture(generator(projectile));}
    static Map<String,Object> kinematics(ProjectileEntity projectile){var velocity=projectile.getVelocity();return Map.of("velocity",List.of(encode(velocity.x),encode(velocity.y),encode(velocity.z)),"rotation",List.of(encode(projectile.yaw),encode(projectile.pitch),encode(projectile.prevYaw),encode(projectile.prevPitch)));}
}
