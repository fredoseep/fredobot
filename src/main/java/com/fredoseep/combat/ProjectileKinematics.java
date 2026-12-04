package com.fredoseep.combat;

/** 1.16 tick order: position uses old velocity; drag/gravity/acceleration affect next tick. */
public final class ProjectileKinematics {
    private ProjectileKinematics(){}
    public record Vector(double x,double y,double z){
        public Vector add(Vector b){return new Vector(x+b.x,y+b.y,z+b.z);}
        public Vector scale(double s){return new Vector(x*s,y*s,z*s);}
    }
    public record Flight(Vector position,Vector velocity,Vector acceleration,boolean fireball,boolean gravity){
        public Flight next(double drag){
            Vector next=fireball?velocity.add(acceleration).scale(drag):velocity.scale(drag).add(new Vector(0,gravity?-.05:0,0));
            return new Flight(position.add(velocity),next,acceleration,fireball,gravity);
        }
    }
}
