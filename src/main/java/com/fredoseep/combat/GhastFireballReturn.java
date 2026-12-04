package com.fredoseep.combat;

import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.projectile.FireballEntity;
import net.minecraft.network.packet.c2s.play.PlayerInteractEntityC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;

/** Look -> raw attack -> restore look. Confirm velocity reversal before declaring success.
 * One confirmed return per entity lifetime; retries keep the original return direction.
 */
public final class GhastFireballReturn {
    private static final int RETRY_TICKS=3,MAX_ATTEMPTS=3;
    private static final class Attempt {
        final Vec3d incoming;
        int sentAge,tries;
        boolean confirmed,exhausted;
        Attempt(Vec3d incoming){this.incoming=incoming;}
    }
    private final Map<FireballEntity,Attempt> attempts=new WeakHashMap<>();
    public void update(MinecraftClient c,Consumer<Map<String,Object>> log){
        List<Box> path=null;
        for(var track:ProjectileFusion.tracks(c)){
            if(!(track.entity() instanceof FireballEntity fireball) || !ProjectileFusion.flying(fireball))continue;
            Attempt attempt=attempts.get(fireball);Vec3d v=fireball.getVelocity();
            if(attempt!=null){
                if(attempt.confirmed || attempt.exhausted)continue;
                // Check acknowledgement BEFORE the danger/range filters: the successful shot is moving away.
                if(v.lengthSquared()>.01 && dot(v,attempt.incoming)<-.05*Math.sqrt(v.lengthSquared()*attempt.incoming.lengthSquared())){
                    attempt.confirmed=true;ProjectileFusion.confirmReturn(fireball,attempt.incoming.multiply(-1));
                    log.accept(Map.of("kind","GHAST_RETURN_CONFIRMED","projectile",fireball.getUuid().toString(),"attempts",attempt.tries,"ackTicks",c.player.age-attempt.sentAge,"outgoing",List.of(v.x,v.y,v.z)));
                    continue;
                }
                if(c.player.age-attempt.sentAge<RETRY_TICKS)continue;
                if(attempt.tries>=MAX_ATTEMPTS){
                    attempt.exhausted=true;
                    log.accept(Map.of("kind","GHAST_RETURN_UNCONFIRMED","projectile",fireball.getUuid().toString(),"attempts",attempt.tries));
                    continue;
                }
            }
            if(ProjectileFusion.hasConfirmedReturn(fireball))continue;
            // Never reverse a departing projectile merely because a long forecast curves back later.
            Vec3d toPlayer=new Vec3d(c.player.getX()-fireball.getX(),c.player.getY()+.9-fireball.getY(),c.player.getZ()-fireball.getZ());
            if(v.lengthSquared()<1e-10 || dot(v,toPlayer)<=0 || c.player.squaredDistanceTo(fireball)>9)continue;
            if(path==null)path=ProjectileFusion.playerPath(c);
            double hit=ProjectileFusion.hit(track,path);if(!Double.isFinite(hit))continue;
            if(attempt==null){attempt=new Attempt(v);attempts.put(fireball,attempt);}
            Vec3d original=attempt.incoming;
            float yaw=(float)Math.toDegrees(Math.atan2(original.x,-original.z));
            float pitch=(float)Math.toDegrees(Math.atan2(original.y,Math.hypot(original.x,original.z)));
            float oldYaw=c.player.yaw,oldPitch=c.player.pitch;
            try{
                c.player.yaw=yaw;c.player.pitch=pitch;
                c.getNetworkHandler().sendPacket(new PlayerMoveC2SPacket.LookOnly(yaw,pitch,c.player.isOnGround()));
                c.getNetworkHandler().sendPacket(new PlayerInteractEntityC2SPacket(fireball,c.player.isSneaking()));
                attempt.sentAge=c.player.age;attempt.tries++;
                log.accept(Map.of("kind","GHAST_RETURN_ATTACK_SENT","projectile",fireball.getUuid().toString(),"hitTick",hit,"incoming",List.of(original.x,original.y,original.z),"aim",List.of(yaw,pitch),"attempt",attempt.tries));
            }finally{
                c.player.yaw=oldYaw;c.player.pitch=oldPitch;
                c.getNetworkHandler().sendPacket(new PlayerMoveC2SPacket.LookOnly(oldYaw,oldPitch,c.player.isOnGround()));
            }
        }
    }
    private static double dot(Vec3d a,Vec3d b){return a.x*b.x+a.y*b.y+a.z*b.z;}
}
