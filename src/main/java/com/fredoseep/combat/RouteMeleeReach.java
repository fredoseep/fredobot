package com.fredoseep.combat;

/** Relative 3D sweep between consecutive snapshots; range is the mob's native squared reach. */
public final class RouteMeleeReach {
    private RouteMeleeReach() {}
    public static boolean threatens(double ax,double ay,double az,double bx,double by,double bz,
                                    double reachSquared,int cooldownAfterTick){
        if(cooldownAfterTick>0)return false;
        double dx=bx-ax,dy=by-ay,dz=bz-az;
        double length=dx*dx+dy*dy+dz*dz;
        double t=length<1e-12?0:Math.max(0,Math.min(1,-(ax*dx+ay*dy+az*dz)/length));
        double x=ax+t*dx,y=ay+t*dy,z=az+t*dz;
        return x*x+y*y+z*z<=reachSquared;
    }
}
