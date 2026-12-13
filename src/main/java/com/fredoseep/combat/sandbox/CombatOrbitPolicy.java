package com.fredoseep.combat.sandbox;

import net.minecraft.util.math.Vec3d;

/** Shared nominal orbit; live terrain checks may redirect or brake this input. */
public final class CombatOrbitPolicy {
    public static final double RADIUS=7.0;
    private CombatOrbitPolicy(){}
    public static Vec3d orbit(double radius,int side,boolean opening){
        double radial=opening?0:Math.max(-.55,Math.min(.28,(radius-RADIUS)*.27));
        return new Vec3d(side*Math.sqrt(1-radial*radial),0,radial);
    }
    public static Vec3d toward(double x,double z,double side,double forward){
        double length=Math.hypot(x,z);
        if(length<1e-8)return Vec3d.ZERO;
        return new Vec3d((z*side+x*forward)/length,0,(-x*side+z*forward)/length);
    }
}
