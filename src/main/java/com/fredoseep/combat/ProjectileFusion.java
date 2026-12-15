package com.fredoseep.combat;

import com.fredoseep.mixin.MotionFireballAccess;
import com.fredoseep.mixin.MotionProjectileAccess;
import com.fredoseep.motion.MotionInput;
import com.fredoseep.motion.MotionState;
import com.fredoseep.motion.sim.FusionWorld;
import com.fredoseep.motion.sim.GroundAgent;
import com.fredoseep.testing.combat.ArrowTrajectory;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.projectile.DragonFireballEntity;
import net.minecraft.entity.projectile.ExplosiveProjectileEntity;
import net.minecraft.entity.projectile.FireballEntity;
import net.minecraft.entity.projectile.PersistentProjectileEntity;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.entity.projectile.SmallFireballEntity;
import net.minecraft.entity.projectile.TridentEntity;
import net.minecraft.tag.FluidTags;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RayTraceContext;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/** Shared client observation/ballistics for rendering, candidate scoring and placement.
 * No server state, world writes or projectile ticks. Rebased every native player tick.
 * Other entities use their observed velocity; their future AI is not known.
 */
public final class ProjectileFusion {
    public static final int HORIZON=40;
    private static final double ENTITY_HIT_MARGIN=.3F;
    public static boolean renderEnabled=true;
    public record Segment(Vec3d from,Vec3d to,int tick,double endFraction,boolean terminal){}
    public record Track(ProjectileEntity entity,List<Segment> segments,double splashRadius){}
    public record Prediction(Track track,boolean dangerous,double hitTick,List<Vec3d> points){}
    public record Risk(int hits,double first){}
    private static final Map<Entity,Boolean> contacted=new WeakHashMap<>();
    private static final Map<Entity,Vec3d> returnedAcceleration=new WeakHashMap<>();
    private static World world;
    private static int age=-1;
    private static List<Track> tracks=List.of();
    private static List<Prediction> predictions=List.of();
    private ProjectileFusion(){}
    public static boolean supported(Entity e){return e instanceof PersistentProjectileEntity || e instanceof SmallFireballEntity || e instanceof FireballEntity || e instanceof DragonFireballEntity;}
    /** Prediction overlay only. A confirmed vanilla return accelerates along the new look direction.
     * Does not modify the live entity: its client spawn acceleration can lag the server reflection. */
    public static void confirmReturn(FireballEntity entity,Vec3d outgoing){
        if(entity.world!=world || outgoing.lengthSquared()<1e-10)return;
        returnedAcceleration.put(entity,outgoing.multiply(.1/Math.sqrt(outgoing.lengthSquared())));age=-1;
    }
    public static boolean hasConfirmedReturn(Entity entity){return returnedAcceleration.containsKey(entity);}
    public static void contact(Entity e){
        if(e.world!=world)return;
        contacted.put(e,true);returnedAcceleration.remove(e);
        tracks=tracks.stream().filter(t->t.entity()!=e).toList();
        predictions=predictions.stream().filter(p->p.track().entity()!=e).toList();
    }
    static boolean arrowInGround(PersistentProjectileEntity arrow){
        return ((MotionProjectileAccess)(Object)arrow).fredobot$isInGround();
    }
    public static boolean flying(Entity e){
        return e.isAlive() && !contacted.containsKey(e) && (!(e instanceof PersistentProjectileEntity arrow) || !arrowInGround(arrow));
    }
    /** Terrain ACK/placement changed within the same player tick. */
    public static void invalidateTerrain(){age=-1;}
    public static List<Track> tracks(MinecraftClient c){
        if(c.world!=world){world=c.world;age=-1;contacted.clear();returnedAcceleration.clear();tracks=List.of();predictions=List.of();}
        if(c.world==null || c.player==null)return List.of();
        if(age==c.player.age)return tracks;
        age=c.player.age;List<Track> next=new ArrayList<>();
        for(Entity e:c.world.getEntities(c.player,c.player.getBoundingBox().expand(48),ProjectileFusion::supported)){
            if(!flying(e))continue;
            ProjectileEntity p=(ProjectileEntity)e;
            next.add(trace(c,p));
        }
        tracks=List.copyOf(next);return tracks;
    }
    private static Track trace(MinecraftClient c,ProjectileEntity entity){
        Vec3d velocity=entity.getVelocity();boolean fire=entity instanceof ExplosiveProjectileEntity;
        ProjectileKinematics.Vector acceleration=new ProjectileKinematics.Vector(0,0,0);
        double air=.99F;
        if(fire){MotionFireballAccess f=(MotionFireballAccess)(Object)entity;acceleration=new ProjectileKinematics.Vector(f.fredobot$accelerationX(),f.fredobot$accelerationY(),f.fredobot$accelerationZ());air=f.fredobot$drag();}
        Vec3d returned=returnedAcceleration.get(entity);if(returned!=null)acceleration=vector(returned);
        var flight=new ProjectileKinematics.Flight(vector(new Vec3d(entity.getX(),entity.getY(),entity.getZ())),vector(velocity),acceleration,fire,!entity.hasNoGravity());
        List<Segment> path=new ArrayList<>();
        for(int tick=0;tick<HORIZON;tick++){
            boolean wet=c.world.getFluidState(new BlockPos(flight.position().x(),flight.position().y(),flight.position().z())).isIn(FluidTags.WATER);
            double drag=wet?(fire?.8F:entity instanceof TridentEntity?.99F:.6F):air;
            var next=flight.next(drag);Vec3d from=vec(flight.position()),to=vec(next.position());
            HitResult block=c.world.rayTrace(new RayTraceContext(from,to,RayTraceContext.ShapeType.COLLIDER,RayTraceContext.FluidHandling.NONE,entity));
            double fraction=block.getType()==HitResult.Type.MISS?1:Math.min(1,Math.sqrt(from.squaredDistanceTo(block.getPos())/Math.max(1e-18,from.squaredDistanceTo(to))));
            boolean terminal=block.getType()!=HitResult.Type.MISS;
            Box swept=new Box(Math.min(from.x,to.x),Math.min(from.y,to.y),Math.min(from.z,to.z),Math.max(from.x,to.x),Math.max(from.y,to.y),Math.max(from.z,to.z)).expand(2+tick*.5);
            for(Entity other:c.world.getEntities(entity,swept,e->e!=c.player && e!=entity.getOwner() && e instanceof LivingEntity && e.isAlive())){
                Vec3d drift=other.getVelocity().multiply(Math.min(tick,4));
                double f=intersection(from,to,other.getBoundingBox().offset(drift).expand(ENTITY_HIT_MARGIN));
                if(f<=fraction){fraction=f;terminal=true;}
            }
            path.add(new Segment(from,lerp(from,to,fraction),tick,fraction,terminal));
            if(terminal)break;
            flight=next;
        }
        // Ghast blast proximity only. Dragon breath clouds are intentionally excluded;
        // dragon fireball flight and direct-contact prediction remain enabled.
        return new Track(entity,List.copyOf(path),entity instanceof FireballEntity?2:0);
    }
    public static List<Box> playerPath(MinecraftClient c){
        return FusionWorld.in(c.world,Map.of(),()->{
            List<Box> boxes=new ArrayList<>();boxes.add(c.player.getBoundingBox());
            try{
                GroundAgent ghost=GroundAgent.forCombatPrediction(c,c.player);
                var i=c.player.input;
                for(int t=0;t<HORIZON;t++){
                    ghost.step(new MotionInput(i.pressingForward,i.pressingBack,i.pressingLeft,i.pressingRight,i.jumping && t==0,i.sneaking,c.player.isSprinting(),c.player.yaw,c.player.pitch));
                    boxes.add(ghost.getBoundingBox());
                }
            }catch(IllegalArgumentException unsupported){
                // Unsupported swimming/riding poses: conservative current-box envelope, not a claim of native rollout accuracy.
                while(boxes.size()<=HORIZON){int t=boxes.size();boxes.add(c.player.getBoundingBox().offset(c.player.getVelocity().multiply(t)).expand(.1*t));}
            }
            return List.copyOf(boxes);
        });
    }
    public static Risk risk(MinecraftClient c,List<Box> boxes){
        int hits=0;double first=Double.POSITIVE_INFINITY;
        for(Track t:tracks(c)){double hit=hit(t,boxes);if(Double.isFinite(hit)){hits++;first=Math.min(first,hit);}}
        return new Risk(hits,first);
    }
    public static double hit(Track track,List<Box> boxes){
        return hit(track,boxes,false);
    }
    /** Route guard uses the same tick-order geometry as the search for observed shots. */
    public static double hitForRoute(Track track,List<Box> boxes){
        return hit(track,boxes,true);
    }
    private static double hit(Track track,List<Box> boxes,boolean route){
        boolean leftOwner=track.entity().getOwner()==null || !track.entity().getOwner().getBoundingBox().expand(1).contains(track.segments().isEmpty()?new Vec3d(0,0,0):track.segments().get(0).from());
        for(Segment s:track.segments()){
            if(route && s.tick()>=boxes.size()-1)break;
            Box before=boxes.get(Math.min(s.tick(),boxes.size()-1)),after=boxes.get(Math.min(s.tick()+1,boxes.size()-1));
            if(!leftOwner){leftOwner=!boxes.get(0).expand(1).contains(s.from());if(!leftOwner)continue;}
            // Segment may already be clipped by another collision: use that fraction for body interpolation.
            double f=route
                    ?ArrowTickCollision.firstRouteHit(s.from(),s.to(),before,after,0)
                    :ArrowTrajectory.movingHit(point(s.from()),point(s.to()),body(before),body(interpolate(before,after,s.endFraction())),ENTITY_HIT_MARGIN);
            if(Double.isFinite(f))return s.tick()+f*s.endFraction();
            if(s.terminal() && splashDanger(track,s.to(),after))return s.tick()+s.endFraction();
        }
        return Double.POSITIVE_INFINITY;
    }
    public static boolean splashDanger(Track t,Vec3d impact,Box player){
        double r=t.splashRadius();if(r==0)return false;
        double x=Math.max(player.minX,Math.min(player.maxX,impact.x)),y=Math.max(player.minY,Math.min(player.maxY,impact.y)),z=Math.max(player.minZ,Math.min(player.maxZ,impact.z));
        return impact.squaredDistanceTo(new Vec3d(x,y,z))<=r*r;
    }
    public static double intersection(Vec3d from,Vec3d to,Box box){return ArrowTrajectory.intersection(point(from),point(to),body(box));}
    public static void tick(MinecraftClient c){
        if(c.world==null || c.player==null){world=null;age=-1;tracks=List.of();predictions=List.of();contacted.clear();returnedAcceleration.clear();return;}
        if(tracks(c).isEmpty()){predictions=List.of();return;}
        List<Box> boxes=playerPath(c);List<Prediction> result=new ArrayList<>();
        for(Track t:tracks){
            double hit=hit(t,boxes);List<Vec3d> points=new ArrayList<>();
            if(!t.segments().isEmpty())points.add(t.segments().get(0).from());
            for(Segment s:t.segments()){
                if(hit<s.tick()+s.endFraction()){points.add(lerp(s.from(),s.to(),Math.max(0,(hit-s.tick())/Math.max(1e-12,s.endFraction()))));break;}
                points.add(s.to());
            }
            result.add(new Prediction(t,Double.isFinite(hit),hit,List.copyOf(points)));
        }
        predictions=List.copyOf(result);
    }
    public static List<Prediction> visible(MinecraftClient c){
        if(!renderEnabled || c.world!=world)return List.of();
        return predictions.stream().filter(p->flying(p.track().entity())).toList();
    }
    public static List<Box> boxes(Box initial,List<MotionState> states){
        List<Box> b=new ArrayList<>();b.add(initial);for(MotionState s:states)b.add(initial.offset(s.x()-(initial.minX+initial.maxX)*.5,s.y()-initial.minY,s.z()-(initial.minZ+initial.maxZ)*.5));return b;
    }
    private static Box interpolate(Box a,Box b,double f){return a.offset((b.minX-a.minX)*f,(b.minY-a.minY)*f,(b.minZ-a.minZ)*f);}
    private static ProjectileKinematics.Vector vector(Vec3d p){return new ProjectileKinematics.Vector(p.x,p.y,p.z);}
    private static Vec3d vec(ProjectileKinematics.Vector p){return new Vec3d(p.x(),p.y(),p.z());}
    private static ArrowTrajectory.Point point(Vec3d p){return new ArrowTrajectory.Point(p.x,p.y,p.z);}
    private static ArrowTrajectory.Body body(Box b){return new ArrowTrajectory.Body(b.minX,b.minY,b.minZ,b.maxX,b.maxY,b.maxZ);}
    private static Vec3d lerp(Vec3d a,Vec3d b,double f){return a.add(b.subtract(a).multiply(f));}
}
