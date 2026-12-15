package com.fredoseep.motion;

import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

/** Continuous player-box sweep against a captured entity box. */
public final class RouteBlockerGeometry {
    private RouteBlockerGeometry(){}

    public static boolean intersects(Box body,Vec3d delta,Box obstacle){
        double[] min={obstacle.minX-body.maxX,obstacle.minY-body.maxY,obstacle.minZ-body.maxZ};
        double[] max={obstacle.maxX-body.minX,obstacle.maxY-body.minY,obstacle.maxZ-body.minZ};
        double[] motion={delta.x,delta.y,delta.z};
        double start=0,end=1;
        for(int axis=0;axis<3;axis++){
            double d=motion[axis];
            if(Math.abs(d)<1e-9){
                if(min[axis]>=0 || max[axis]<=0)return false;
                continue;
            }
            double a=min[axis]/d,b=max[axis]/d;
            start=Math.max(start,Math.min(a,b));
            end=Math.min(end,Math.max(a,b));
            if(start>=end)return false;
        }
        return start<end;
    }

    /** For a jump starting inside the ordinary window, inspect its landing as well. */
    public static int lookaheadEnd(MotionPlan plan,int index,boolean grounded){
        int normal=Math.min(plan.frames().size(),index+6);
        int limit=Math.min(plan.frames().size(),index+20);
        boolean airborne=!grounded;
        int end=normal;
        for(int i=index;i<end;i++){
            boolean nextGrounded=plan.frames().get(i).after().grounded();
            if(!nextGrounded && (i<normal || airborne)){
                end=Math.max(end,Math.min(limit,i+2));
            }else if(nextGrounded && airborne){
                end=Math.max(end,Math.min(limit,i+4));
            }
            airborne=!nextGrounded;
        }
        return end;
    }

    /** Project the remaining horizontal slide after releasing input. */
    public static Vec3d brakingTail(Vec3d velocity){
        // Vanilla retains horizontal speed between ticks, even with no keys down.
        // Leave extra room for one client/server observation tick.
        return new Vec3d(velocity.x*2.5,0,velocity.z*2.5);
    }

    public static boolean permits(Box body,Vec3d delta,Box blocker,Box margin){
        // If vanilla push/inertia already caused overlap, only allow a horizontal
        // exit on the current side. A free endpoint across the mob is not an exit.
        if(body.intersects(blocker)){
            var offset=body.getCenter().subtract(blocker.getCenter());
            return Math.hypot(delta.x,delta.z)>1e-7
                    && offset.x*delta.x>=-1e-10 && offset.z*delta.z>=-1e-10;
        }
        if(intersects(body,delta,blocker))return false;
        if(!intersects(body,delta,margin))return true;
        if(!body.intersects(margin))return false;
        var offset=body.getCenter().subtract(blocker.getCenter());
        return offset.x*delta.x+offset.z*delta.z>=-1e-10;
    }
}
