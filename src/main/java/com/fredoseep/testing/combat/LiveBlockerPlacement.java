package com.fredoseep.testing.combat;

import net.minecraft.util.math.Vec3d;

import java.util.List;

/** Placement for the scripted intruder only; the live driver still sees an ordinary entity. */
final class LiveBlockerPlacement {
    private static final double PASS_FIRST_BLOCKER=2.5;
    private static final double LOOKAHEAD=2.30;
    private static final double GOAL_CLEARANCE=1.75;

    private LiveBlockerPlacement(){}

    static Vec3d ahead(Vec3d start,Vec3d player,List<Vec3d> path,int waypoint){
        if(waypoint<0 || waypoint>=path.size())return null;
        Vec3d goal=path.get(path.size()-1);
        Vec3d direction=horizontal(goal.subtract(start)).normalize();
        if(player.subtract(start).dotProduct(direction)<PASS_FIRST_BLOCKER
                || horizontal(goal.subtract(player)).length()<LOOKAHEAD+GOAL_CLEARANCE)return null;
        double remaining=LOOKAHEAD;
        Vec3d from=player;
        for(int i=waypoint;i<path.size();i++){
            var to=path.get(i);
            var delta=horizontal(to.subtract(from));
            double length=delta.length();
            if(length>=remaining){
                Vec3d at=from.add(delta.multiply(remaining/length));
                var toGoal=horizontal(goal.subtract(player));
                var offset=horizontal(at.subtract(player));
                // Keep the new actor close enough to the direct corridor for a useful replan,
                // and leave room to reach the goal without entering its expanded clearance.
                double along=offset.dotProduct(toGoal.normalize());
                double lateral=Math.abs(offset.x*toGoal.z-offset.z*toGoal.x)/toGoal.length();
                if(along<1.6 || lateral>.55 || horizontal(goal.subtract(at)).length()<GOAL_CLEARANCE)
                    return null;
                return at;
            }
            remaining-=length;
            from=to;
        }
        return null;
    }

    private static Vec3d horizontal(Vec3d value){return new Vec3d(value.x,0,value.z);}
}
