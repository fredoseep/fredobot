package com.fredoseep.testing.combat;

import net.minecraft.util.math.Vec3d;

/** Input-only correction for a first full-cooldown sprint hit with the test's unenchanted axe. */
public final class LiveReverseKnockbackAim {
    public record Plan(float yaw,Vec3d axis,Vec3d predictedVelocity,boolean limited){}
    public record Direction(double toward,double sideways,double angleDegrees){}
    private LiveReverseKnockbackAim(){}

    public static Plan choose(Vec3d attacker,Vec3d target,Vec3d targetVelocity,double resistance,float fallbackYaw){
        Vec3d axis=axis(attacker,target);
        double retained=Math.max(0,1-resistance);
        double strength=(double)(float)(.5*retained);
        if(axis.lengthSquared()<1e-8 || strength<=1e-8)
            return new Plan(fallbackYaw,axis,new Vec3d(targetVelocity.x,0,targetVelocity.z),true);
        Vec3d side=new Vec3d(-axis.z,0,axis.x);
        // Vanilla first hurt applies 0.4 away from the attacker; both hurt and sprint halve the prior XZ velocity.
        double damageImpulse=(double)(float)(.4F*retained);
        Vec3d drift=new Vec3d(.25*targetVelocity.x,0,.25*targetVelocity.z).subtract(axis.multiply(.5*damageImpulse));
        double desired=-drift.dotProduct(side)/strength;
        double correction=Math.max(-1,Math.min(1,desired));
        Vec3d impulse=axis.multiply(Math.sqrt(Math.max(0,1-correction*correction))).add(side.multiply(correction));
        float yaw=(float)Math.toDegrees(Math.atan2(-impulse.x,impulse.z));
        Vec3d prediction=drift.add(impulse.multiply(strength));
        return new Plan(yaw,axis,prediction,Math.abs(desired)>1 || prediction.dotProduct(axis)<=0);
    }

    public static Vec3d axis(Vec3d attacker,Vec3d target){
        return new Vec3d(attacker.x-target.x,0,attacker.z-target.z).normalize();
    }

    public static Direction measure(Vec3d axis,Vec3d velocity){
        double toward=axis.x*velocity.x+axis.z*velocity.z;
        double sideways=-axis.z*velocity.x+axis.x*velocity.z;
        return new Direction(toward,sideways,Math.toDegrees(Math.atan2(Math.abs(sideways),toward)));
    }
}
