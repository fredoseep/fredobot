package com.fredoseep.combat;

import com.fredoseep.motion.MotionState;
import com.fredoseep.testing.combat.ArrowTrajectory;
import net.minecraft.util.math.Vec3d;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Branch-local enemy reaction hypotheses, NOT a detached execution of vanilla mob AI.
 * Player physics remains native Fusion. Unknown melee cooldown is conservatively ready.
 * Future bows use observed draw time, approximate pursuit/retreat and ballistic shots.
 */
public final class MobPrediction {
    public enum Kind { MELEE,ARCHER }
    public record Enemy(UUID id,Kind kind,double x,double y,double z,double vx,double vz,
                        double width,double height,double speed,int bowReleaseTicks,boolean targetingPlayer,
                        double meleeReachSquared,int meleeCooldown){
        public Enemy(UUID id,Kind kind,double x,double y,double z,double vx,double vz,double width,double height,
                     double speed,int bowReleaseTicks,boolean targetingPlayer){
            this(id,kind,x,y,z,vx,vz,width,height,speed,bowReleaseTicks,targetingPlayer,0,0);
        }
        public Enemy withElapsedCooldown(int elapsed){
            return new Enemy(id,kind,x,y,z,vx,vz,width,height,speed,bowReleaseTicks,targetingPlayer,
                    meleeReachSquared,Math.max(0,meleeCooldown-elapsed));
        }
        public Enemy{
            if(id==null || kind==null || !Double.isFinite(x+y+z+vx+vz+width+height+speed) || width<=0 || height<=0 || speed<0 || speed>.5 || bowReleaseTicks<0
                    || !Double.isFinite(meleeReachSquared) || meleeReachSquared<0 || meleeCooldown<0)
                throw new IllegalArgumentException("Invalid enemy snapshot");
        }
    }
    public interface Geometry {
        boolean bodyFree(double x,double y,double z,double width,double height);
        double blockFraction(double x,double y,double z,double xx,double yy,double zz);
        default boolean lineClear(double x,double y,double z,double xx,double yy,double zz){return !Double.isFinite(blockFraction(x,y,z,xx,yy,zz));}
    }
    public record Mob(Enemy source,double x,double z,double vx,double vz,int release){}
    public record Shot(UUID owner,ArrowTrajectory.Flight flight,int age,boolean observed,int sourceAge){
        public Shot(UUID owner,ArrowTrajectory.Flight flight,int age){this(owner,flight,age,false,-1);}
        public Shot(UUID owner,ArrowTrajectory.Flight flight,int age,boolean observed){this(owner,flight,age,observed,observed?0:-1);}
    }
    public record State(int ticks,List<Mob> mobs,List<Shot> shots){
        public State{mobs=List.copyOf(mobs);shots=List.copyOf(shots);}
    }
    public record Danger(UUID enemy,String kind,int tick){}
    public record Advance(State state,Danger danger){}
    private MobPrediction(){}
    public static State start(List<Enemy> enemies,MobAvoidance.Policy policy){return start(enemies,policy,List.of());}
    public static State start(List<Enemy> enemies,MobAvoidance.Policy policy,List<Shot> observed){
        return new State(0,enemies.stream().filter(e->policy.considers(e.id(),e.targetingPlayer()))
                .map(e->new Mob(e,e.x(),e.z(),e.vx()*(e.kind()==Kind.ARCHER?1/.546:1),e.vz()*(e.kind()==Kind.ARCHER?1/.546:1),e.kind()==Kind.ARCHER && e.bowReleaseTicks()<=3 && observed.stream().anyMatch(a->a.owner().equals(e.id()) && a.sourceAge()>=0 && a.sourceAge()<=3)?20:e.kind()==Kind.MELEE?e.meleeCooldown():e.bowReleaseTicks())).toList(),observed);
    }
    public static Advance step(State current,MotionState before,MotionState after,Geometry terrain){
        List<Mob> mobs=new ArrayList<>();List<Shot> shots=new ArrayList<>(current.shots());Danger danger=null;int tick=current.ticks()+1;
        for(Mob mob:current.mobs()){
            Enemy e=mob.source();double dx=after.x()-mob.x(),dz=after.z()-mob.z(),d=Math.max(.001,Math.hypot(dx,dz));
            double speed=e.kind()==Kind.MELEE?e.speed():d>10?e.speed():d<4?-e.speed()*.7:0;
            double vx=speed*dx/d,vz=speed*dz/d;
            // Do not freeze a visibly moving archer merely because it is within firing range.
            // Short flat-ground coasting hypothesis; fresh observations replace it during execution.
            if(e.kind()==Kind.ARCHER && d>=4 && d<=10 && current.ticks()<8){vx=mob.vx()*.95;vz=mob.vz()*.95;}
            if(Math.hypot(mob.vx(),mob.vz())>e.speed()*1.5){vx=mob.vx()*.7;vz=mob.vz()*.7;}
            double x=mob.x(),z=mob.z();
            if(terrain.bodyFree(x+vx,e.y(),z+vz,e.width(),e.height())){x+=vx;z+=vz;}
            else if(terrain.bodyFree(x+vx,e.y(),z,e.width(),e.height()))x+=vx;
            else if(terrain.bodyFree(x,e.y(),z+vz,e.width(),e.height()))z+=vz;
            int release=mob.release()-1;
            if(e.kind()==Kind.MELEE){
                // Relative swept distance avoids missing a close pass between simulated endpoints.
                double ax=before.x()-mob.x(),az=before.z()-mob.z(),bx=after.x()-x,bz=after.z()-z;
                double ux=bx-ax,uz=bz-az,t=Math.max(0,Math.min(1,-(ax*ux+az*uz)/Math.max(1e-12,ux*ux+uz*uz)));
                double radius=Math.sqrt(Math.pow(e.width()*2,2)+.6)+.25+Math.min(.3,tick*.003);
                boolean hit=e.meleeReachSquared()>0
                        ? RouteMeleeReach.threatens(ax,before.y()-e.y(),az,bx,after.y()-e.y(),bz,e.meleeReachSquared(),release)
                        : Math.hypot(ax+t*ux,az+t*uz)<radius && after.y()<e.y()+e.height() && after.y()+1.8>e.y();
                if(hit)danger=new Danger(e.id(),"MELEE_REACH",tick);
                release=Math.max(0,release);
            }else if(release<=0 && d<=20 && terrain.lineClear(x,e.y()+e.height()*.85,z,after.x(),after.y()+.9,after.z())){
                double sy=e.y()+e.height()*.85,dy=after.y()+.6-sy+d*.2,length=Math.sqrt(dx*dx+dy*dy+dz*dz);
                if(length>1e-6)shots.add(new Shot(e.id(),new ArrowTrajectory.Flight(new ArrowTrajectory.Point(x,sy,z),new ArrowTrajectory.Point(dx/length*1.6,dy/length*1.6,dz/length*1.6),true),0));
                release=20;
            }
            mobs.add(new Mob(e,x,z,vx,vz,release));
        }
        List<Shot> flying=new ArrayList<>();
        for(Shot shot:shots){
            var a=shot.flight();var next=a.next();var p=a.position();var q=next.position();
            double wall=terrain.blockFraction(p.x(),p.y(),p.z(),q.x(),q.y(),q.z());
            // Hypothetical shots retain their age-dependent uncertainty margin.
            double hit=shot.observed()
                    ?ArrowTickCollision.firstRouteHit(new Vec3d(p.x(),p.y(),p.z()),new Vec3d(q.x(),q.y(),q.z()),
                            ArrowTickCollision.standingBox(before.x(),before.y(),before.z()),
                            ArrowTickCollision.standingBox(after.x(),after.y(),after.z()),ArrowTickCollision.ROUTE_OBSERVATION_MARGIN)
                    :ArrowTrajectory.movingHit(p,q,body(before),body(after),.3+Math.min(.35,shot.age()*.015));
            if(Double.isFinite(hit) && hit<=wall)danger=new Danger(shot.owner(),shot.observed()?"LIVE_PROJECTILE":"ARCHER_SHOT",tick);
            if(!Double.isFinite(wall) && shot.age()<40)flying.add(new Shot(shot.owner(),next,shot.age()+1,shot.observed(),shot.observed()?shot.sourceAge()+1:-1));
        }
        return new Advance(new State(tick,mobs,flying),danger);
    }
    private static ArrowTrajectory.Body body(MotionState s){return new ArrowTrajectory.Body(s.x()-.3,s.y(),s.z()-.3,s.x()+.3,s.y()+1.8,s.z()+.3);}
}
