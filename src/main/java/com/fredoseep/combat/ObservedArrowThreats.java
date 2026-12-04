package com.fredoseep.combat;

import com.fredoseep.testing.combat.ArrowTrajectory;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.projectile.PersistentProjectileEntity;
import net.minecraft.util.math.Vec3d;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Immutable dry-arrow observations. Both current and one-tick-ahead phases protect against tick skew.
 * No server future-state read, live entity ticking or world mutation.
 */
public final class ObservedArrowThreats {
    private ObservedArrowThreats(){}
    public static List<MobPrediction.Shot> capture(MinecraftClient c){
        List<MobPrediction.Shot> out=new ArrayList<>();
        for(var track:ProjectileFusion.tracks(c)){
            if(!(track.entity() instanceof PersistentProjectileEntity arrow) || arrow.isTouchingWater() || !ProjectileFusion.flying(arrow))continue;
            Vec3d v=arrow.getVelocity();UUID owner=arrow.getOwner()==null?arrow.getUuid():arrow.getOwner().getUuid();
            var flight=new ArrowTrajectory.Flight(new ArrowTrajectory.Point(arrow.getX(),arrow.getY(),arrow.getZ()),new ArrowTrajectory.Point(v.x,v.y,v.z),!arrow.hasNoGravity());
            out.add(new MobPrediction.Shot(owner,flight,0,true,arrow.age));
            if(!track.segments().isEmpty() && !track.segments().get(0).terminal())out.add(new MobPrediction.Shot(owner,flight.next(),0,true,arrow.age+1));
        }
        return List.copyOf(out);
    }
}
