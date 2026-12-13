package com.fredoseep.motion;

import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

/** Flat-ground, no-edit Fusion candidate for the sandbox's waypoint controller. */
public final class CombatPassageSearch {
    private static final double WAYPOINT_ERROR=.18;
    // The waypoint driver can start turning before touching the waypoint. Keep extra room for it.
    private static final double STEERING_BUFFER=.8;
    public enum Side { EITHER, LEFT, RIGHT }
    private final FusionSearch search;
    private final PassageSide passageSide;
    private final Vec3d start,goal;
    private final BlockerClearance clearance;

    public CombatPassageSearch(FusionSearch.Agent agent,Vec3d goal,Box blocker){
        this(agent,goal,blocker,Side.EITHER);
    }

    public CombatPassageSearch(FusionSearch.Agent agent,Vec3d goal,Box blocker,Side side){
        start=point(agent.state());
        this.goal=goal;
        passageSide=new PassageSide(start,goal,blocker.getCenter(),side);
        clearance=new BlockerClearance(blocker,blocker.expand(STEERING_BUFFER,0,STEERING_BUFFER));
        search=new FusionSearch(new Walking(agent,clearance,start.y,passageSide),new LocalGroundSearch.Goal(goal.x,goal.y,goal.z),
                20_000,18_000).staged(3_000,true,false).prefixRebasing(false);
    }

    public boolean finished(){return search.finished();}
    public String reason(){return search.reason();}
    public Map<String,Object> metrics(){
        var out=new LinkedHashMap<>(search.metrics());
        out.put("startsInsideSteeringBuffer",clearance.insideBuffer(start));
        return Map.copyOf(out);
    }
    public void cancel(){search.cancel();}
    public void step(){search.step();}

    public List<Vec3d> waypoints(){
        var result=search.result();
        if(!search.finished() || result==null || !result.complete())
            throw new IllegalStateException("OBJECTIVE_FUSION_NO_COMPLETE_ROUTE "+search.reason());
        List<Vec3d> positions=new ArrayList<>();
        positions.add(start);
        for(var leg:result.legs()){
            if(leg.motion()==null)throw new IllegalStateException("OBJECTIVE_FUSION_NON_WALKING_LEG");
            for(var frame:leg.motion().frames())positions.add(point(frame.after()));
        }
        positions.add(goal);
        List<Vec3d> waypoints=new ArrayList<>();
        simplify(positions,0,positions.size()-1,waypoints);
        if(waypoints.isEmpty() || waypoints.size()>8)
            throw new IllegalStateException("OBJECTIVE_FUSION_WAYPOINT_COUNT "+waypoints.size());
        Vec3d previous=start;
        var segments=new ArrayList<>(waypoints);
        segments.add(goal);
        for(Vec3d next:segments){
            if(!clearance.permits(previous,next))
                throw new IllegalStateException("OBJECTIVE_FUSION_SHORTCUT_BLOCKER");
            if(passageSide.wrongCrossing(previous,next,.65))
                throw new IllegalStateException("OBJECTIVE_FUSION_SHORTCUT_WRONG_SIDE "+passageSide.side());
            previous=next;
        }
        return List.copyOf(waypoints);
    }

    private void simplify(List<Vec3d> points,int from,int to,List<Vec3d> out){
        Vec3d start=points.get(from),delta=points.get(to).subtract(start);
        double length=delta.lengthSquared(),max=WAYPOINT_ERROR*WAYPOINT_ERROR;
        int split=-1;
        for(int i=from+1;i<to;i++){
            Vec3d offset=points.get(i).subtract(start);
            double t=length<=1e-10?0:Math.max(0,Math.min(1,offset.dotProduct(delta)/length));
            double error=offset.subtract(delta.multiply(t)).lengthSquared();
            if(error>max){max=error;split=i;}
        }
        // Compression must preserve the same clearance and crossing rules as the search.
        if(split<0 && (!clearance.permits(start,points.get(to)) || passageSide.wrongCrossing(start,points.get(to),.65)))
            split=(from+to)/2;
        if(split<=from)return;
        simplify(points,from,split,out);
        out.add(points.get(split));
        simplify(points,split,to,out);
    }

    private static Vec3d point(MotionState s){return new Vec3d(s.x(),s.y(),s.z());}
    /** LEFT/RIGHT are relative to the start -> goal direction, even when the world axes rotate. */
    private record PassageSide(Vec3d center,double dx,double dz,Side side){
        PassageSide(Vec3d start,Vec3d goal,Vec3d center,Side side){
            this(center, (goal.x-start.x)/Math.hypot(goal.x-start.x,goal.z-start.z),
                    (goal.z-start.z)/Math.hypot(goal.x-start.x,goal.z-start.z),side);
            if(side!=Side.EITHER && (!Double.isFinite(dx) || !Double.isFinite(dz)
                    || along(start)>=0 || along(goal)<=0))
                throw new IllegalArgumentException("OBJECTIVE_FUSION_INVALID_PASSAGE_AXIS");
        }
        double along(Vec3d p){return (p.x-center.x)*dx+(p.z-center.z)*dz;}
        boolean wrongCrossing(Vec3d before,Vec3d after,double margin){
            if(side==Side.EITHER)return false;
            double a=along(before),b=along(after);
            if(a*b>0)return false;
            double t=a==b?0:a/(a-b);
            Vec3d at=before.add(after.subtract(before).multiply(t));
            double left=(at.x-center.x)*dz-(at.z-center.z)*dx;
            return (side==Side.LEFT?left:-left)<margin;
        }
    }

    private record BlockerClearance(Box physical,Box buffer){
        private static Box playerBox(Vec3d p){
            return new Box(p.x-.3,p.y,p.z-.3,p.x+.3,p.y+1.8,p.z+.3);
        }
        boolean insideBuffer(Vec3d p){return playerBox(p).intersects(buffer);}
        boolean permits(Vec3d from,Vec3d to){
            var body=playerBox(from);
            var step=to.subtract(from);
            var swept=body.stretch(step);
            if(swept.intersects(physical))return false;
            if(!swept.intersects(buffer))return true;
            if(!insideBuffer(from))return false;
            var offset=from.subtract(physical.getCenter());
            // A route already in the extra steering margin may move out. The slope of
            // horizontal distance squared must be nonnegative from the start of this step.
            return step.x*step.x+step.z*step.z>1e-10
                    && offset.x*step.x+offset.z*step.z>=-1e-10;
        }
    }

    private record Walking(FusionSearch.Agent delegate,BlockerClearance clearance,double floor,PassageSide side) implements FusionSearch.Agent{
        @Override public Walking copy(){return new Walking(delegate.copy(),clearance,floor,side);}
        @Override public MotionState state(){return delegate.state();}
        @Override public boolean water(){return false;}
        @Override public boolean horizontalCollision(){return delegate.horizontalCollision();}
        @Override public Object contextKey(){return delegate.contextKey();}
        @Override public List<? extends FusionSearch.Interaction> interactions(){return List.of();}
        @Override public FusionSearch.Agent apply(FusionSearch.Interaction edit){
            throw new IllegalArgumentException("OBJECTIVE_FUSION_EDITS_DISABLED");
        }
        @Override public MotionState step(MotionInput input){
            if(input.jump() || input.sneak())throw new IllegalArgumentException("OBJECTIVE_FUSION_WALK_ONLY");
            var before=state();
            var after=delegate.step(input);
            if(!after.grounded() || delegate.water() || Math.abs(after.y()-floor)>.12)
                throw new IllegalArgumentException("OBJECTIVE_FUSION_NON_FLAT");
            if(!clearance.permits(point(before),point(after)))throw new IllegalArgumentException("OBJECTIVE_FUSION_BLOCKER");
            if(side.wrongCrossing(point(before),point(after),.65))
                throw new IllegalArgumentException("OBJECTIVE_FUSION_WRONG_SIDE");
            return after;
        }
    }
}
