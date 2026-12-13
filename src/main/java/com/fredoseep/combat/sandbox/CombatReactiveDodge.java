package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.read;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.entity.projectile.PersistentProjectileEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

/** Local forecast for the dry, flat combat fixture. The scored run still uses vanilla movement and damage. */
public final class CombatReactiveDodge {
    private static final Field IN_GROUND=embeddedField();
    private static final int LOOKAHEAD=6;
    private static final double NEAR_MARGIN=0.12;
    private static final Vec3d APPROACH=new Vec3d(0.35,0,0.50);
    private final boolean reactive, orbitPreferred, counterEnabled;
    private final CombatDodgeBranch branch;
    private final CombatObjectiveRoutes.Walking walking;
    private CombatDodgeBranch.Phase phase;
    private int consecutiveClear;
    private UUID orbitTarget;
    private boolean seenArrow;
    private final Set<UUID> resolved=new HashSet<>();
    private Vec3d previous=APPROACH;

    CombatReactiveDodge(boolean reactive){this(reactive,false);}
    CombatReactiveDodge(boolean reactive,boolean orbitPreferred){this(reactive,orbitPreferred,false);}
    CombatReactiveDodge(boolean reactive,boolean orbitPreferred,boolean counterEnabled){
        this(reactive,orbitPreferred,counterEnabled,null,null);
    }
    CombatReactiveDodge(CombatDodgeBranch branch){this(true,true,true,branch,null);}
    CombatReactiveDodge(CombatObjectiveRoutes.Walking walking){this(false,false,false,null,walking);}
    boolean followsObjective(){return walking!=null;}
    CombatObjectiveRoutes.Walking objectiveWalking(){return walking;}
    private CombatReactiveDodge(boolean reactive,boolean orbitPreferred,boolean counterEnabled,CombatDodgeBranch branch,CombatObjectiveRoutes.Walking walking){
        this.walking=walking;
        this.branch=branch;
        this.reactive=reactive;
        this.orbitPreferred=orbitPreferred;
        this.counterEnabled=counterEnabled;
    }

    void resolve(ArrowEntity arrow){resolved.add(arrow.getUuid());}

    record Decision(Vec3d input,Vec3d reference,List<UUID> visibleArrows,boolean forecastRun){
        int arrows(){return visibleArrows.size();}
    }
    public record Shot(Vec3d position,Vec3d velocity,boolean gravity){}
    private record Candidate(Vec3d input,int contacts,int closeCalls,double forward,double margin,double change){}
    private static final Comparator<Candidate> ORDER=Comparator.comparingInt(Candidate::contacts)
            .thenComparingInt(Candidate::closeCalls).thenComparing(Comparator.comparingDouble(Candidate::forward).reversed())
            .thenComparing(Comparator.comparingDouble(Candidate::margin).reversed()).thenComparingDouble(Candidate::change);

    Decision choose(PlayerEntity client,List<ArrowEntity> existing,int remaining){
        if(walking!=null){
            Vec3d input=walking.input(client);
            return new Decision(input,input,List.of(),false);
        }
        var visible=existing.stream().filter(a->!resolved.contains(a.getUuid()) && !(boolean)read(IN_GROUND,a)
                && a.getVelocity().lengthSquared()>1e-8).toList();
        if(!reactive || visible.isEmpty()){
            previous=APPROACH;
            return new Decision(previous,APPROACH,arrowIds(visible),false);
        }
        previous=pick(client,visible.stream().map(CombatReactiveDodge::shot).toList(),Math.min(LOOKAHEAD,remaining),previous,
                new double[]{0.35,0.50,0.0,-0.50},new double[]{0.50,0.25,0.0});
        return new Decision(previous,APPROACH,arrowIds(visible),true);
    }

    boolean orbitPreferred(){return orbitPreferred;}
    boolean counterEnabled(){return counterEnabled;}
    UUID orbitTarget(){return orbitTarget;}
    CombatDodgeBranch.Phase phase(){return phase;}
    boolean branched(){return branch!=null;}
    boolean counterPlan(){return branch==null || branch.recovery()==CombatDodgeBranch.Recovery.COUNTER;}
    boolean canCounter(){
        return branch==null || phase==CombatDodgeBranch.Phase.RECOVERY && counterPlan();
    }

    /** Candidate for the paired two-shooter replay; this sweep scores movement and arrow damage. */
    Decision chooseOrbit(PlayerEntity client,Box serverBox,List<? extends LivingEntity> mobs,
                         List<ArrowEntity> existing,int frame){
        var target=mobs.stream().filter(m->m.isAlive())
                .min(Comparator.<LivingEntity>comparingInt(m->m.getUuid().equals(orbitTarget)?0:1)
                        .thenComparingDouble(client::squaredDistanceTo)).orElse(null);
        if(target==null){
            client.setSprinting(false);
            return new Decision(Vec3d.ZERO,Vec3d.ZERO,List.of(),false);
        }
        orbitTarget=target.getUuid();
        var visible=existing.stream().filter(a->!resolved.contains(a.getUuid()) && !a.removed
                && !pastPlayer(client,a) && a.getVelocity().lengthSquared()>1e-8).toList();
        seenArrow|=!existing.isEmpty();
        double dx=target.getX()-client.getX(),dz=target.getZ()-client.getZ();
        double range=Math.hypot(dx,dz);
        client.yaw=(float)Math.toDegrees(Math.atan2(-dx,dz));
        Vec3d orbit=CombatOrbitPolicy.orbit(range,1,frame<6);
        if(branch!=null)return chooseBranch(client,serverBox,visible,range,frame);
        if(visible.isEmpty()){
            Vec3d input=seenArrow?(range>3?new Vec3d(0,0,1):Vec3d.ZERO):orbit;
            client.setSprinting(input.lengthSquared()>0);
            return new Decision(input,input,List.of(),false);
        }
        client.setSprinting(true);
        return new Decision(liveCorrection(client,serverBox,visible.stream().map(CombatReactiveDodge::shot).toList(),orbit).input(),
                orbit,arrowIds(visible),true);
    }

    private Decision chooseBranch(PlayerEntity client,Box serverBox,List<ArrowEntity> visible,double range,int frame){
        var orbit=branch.orbit(range,frame<6);
        var ids=arrowIds(visible);
        if(!visible.isEmpty()){
            phase=CombatDodgeBranch.Phase.INCOMING;
            consecutiveClear=0;
            client.setSprinting(true);
            if(branch.evasion()==CombatDodgeBranch.Evasion.KEEP_TANGENT)
                return new Decision(new Vec3d(1,0,0),orbit,ids,false);
            return new Decision(liveCorrection(client,serverBox,visible.stream().map(CombatReactiveDodge::shot).toList(),orbit).input(),
                    orbit,ids,true);
        }
        if(!seenArrow)phase=CombatDodgeBranch.Phase.OPENING;
        else if(++consecutiveClear<2)phase=CombatDodgeBranch.Phase.WAIT_CLEAR;
        else phase=CombatDodgeBranch.Phase.RECOVERY;
        Vec3d input=phase==CombatDodgeBranch.Phase.RECOVERY?branch.recover(range,orbit):orbit;
        client.setSprinting(input.lengthSquared()>0);
        return new Decision(input,input,ids,false);
    }

    private static List<UUID> arrowIds(List<ArrowEntity> arrows){return arrows.stream().map(ArrowEntity::getUuid).toList();}
    private static Shot shot(ArrowEntity arrow){return new Shot(arrow.getPos(),arrow.getVelocity(),!arrow.hasNoGravity());}

    public record LiveDodgePlan(Vec3d input,double clearance){}

    /** First shot takes precedence: keep lateral momentum and do not sprint into the arrow. */
    public static LiveDodgePlan liveCorrection(PlayerEntity player,Box serverBox,Shot shot,Vec3d approach){
        return liveCorrection(player,serverBox,List.of(shot),approach);
    }
    private static LiveDodgePlan liveCorrection(PlayerEntity player,Box serverBox,List<Shot> shots,Vec3d approach){
        double yaw=Math.toRadians(player.yaw),sin=Math.sin(yaw),cos=Math.cos(yaw);
        LiveDodgePlan best=null;
        double bestScore=Double.NEGATIVE_INFINITY;
        for(double side:new double[]{1,.80,.50,0,-.50,-.80,-1})for(double forward:new double[]{0,-.30,-.55}){
            Vec3d input=new Vec3d(side,0,forward);
            double scale=player.getMovementSpeed()/Math.max(1,input.length());
            Vec3d accel=new Vec3d((side*cos-forward*sin)*scale,0,(forward*cos+side*sin)*scale);
            double clearance=Double.POSITIVE_INFINITY;
            int overlappingBranches=0;
            for(Shot shot:shots)for(Box startBox:new Box[]{serverBox,player.getBoundingBox()})for(int lag=0;lag<=1;lag++){
                Box box=startBox;
                Vec3d pos=shot.position(),vel=shot.velocity();
                Vec3d movement=new Vec3d(player.getVelocity().x,0,player.getVelocity().z);
                double branchClearance=Double.POSITIVE_INFINITY;
                for(int step=0;step<11;step++){
                    if(step>=lag){
                        movement=movement.add(accel);
                        box=box.offset(movement.x,0,movement.z);
                        movement=movement.multiply(.546);
                    }
                    var bounds=List.of(box.minX,box.minY,box.minZ,box.maxX,box.maxY,box.maxZ);
                    branchClearance=Math.min(branchClearance,((Number)CombatArrowClearance.sample(step,vec(pos),vec(vel),bounds,false)
                            .get("expandedBoxClearance")).doubleValue());
                    pos=pos.add(vel);
                    vel=vel.multiply(.99F).add(0,shot.gravity()?-.05F:0,0);
                }
                clearance=Math.min(clearance,branchClearance);
                if(branchClearance<=1e-8)overlappingBranches++;
            }
            // Prefer a schedule safe in both tick orders and at both observed positions.
            double score=clearance-10*overlappingBranches-.015*Math.abs(side-approach.x)-.006*Math.abs(forward);
            if(best==null || score>bestScore){
                best=new LiveDodgePlan(input,clearance);
                bestScore=score;
            }
        }
        return best;
    }

    /** In this flat arena, do not cut inward until a live arrow has a clear downrange lead. */
    public static boolean pastPlayer(PlayerEntity player,ArrowEntity arrow){
        if((boolean)read(IN_GROUND,arrow))return true;
        Vec3d velocity=arrow.getVelocity();
        double speed=Math.hypot(velocity.x,velocity.z);
        if(speed<0.35)return false;
        Vec3d offset=arrow.getPos().subtract(player.getPos());
        return (offset.x*velocity.x+offset.z*velocity.z)/speed>2.0;
    }

    public record CounterDecision(Vec3d input,boolean attackNow){}

    /** Choose a short approach/brake schedule; the real hit still needs range and cooldown now. */
    public static CounterDecision liveCounter(PlayerEntity player,LivingEntity target){
        final double reach=2.75;
        final int horizon=6;
        Vec3d delta=target.getPos().subtract(player.getPos());
        double distance=Math.hypot(delta.x,delta.z);
        if(distance<=reach && Math.abs(delta.y)<=0.45 && player.getAttackCooldownProgress(.5f)>=.99f)
            return new CounterDecision(Vec3d.ZERO,true);
        if(distance<1e-6)return new CounterDecision(Vec3d.ZERO,false);
        double dx=delta.x/distance,dz=delta.z/distance;
        Vec3d v=player.getVelocity(),mob=target.getVelocity();
        double closing=Math.max(-0.25,Math.min(0.25,mob.x*dx+mob.z*dz));
        double bestScore=Double.POSITIVE_INFINITY,bestInput=0;
        for(double forward:new double[]{0,.45,1}){
            double gap=distance,speed=v.x*dx+v.z*dz,minGap=distance;
            int attackTick=horizon+1;
            for(int tick=1;tick<=horizon;tick++){
                speed+=forward*player.getMovementSpeed();
                gap+=closing*Math.pow(.80,tick-1)-speed;
                minGap=Math.min(minGap,gap);
                speed*=.546;
                if(gap>=1.25 && gap<=reach && player.getAttackCooldownProgress(tick+.5f)>=.99f)
                    attackTick=Math.min(attackTick,tick);
            }
            double score=attackTick*10+Math.max(0,gap-reach)*2+Math.max(0,1.45-minGap)*30+forward*.05;
            if(score<bestScore){bestScore=score;bestInput=forward;}
        }
        return new CounterDecision(new Vec3d(0,0,bestInput),false);
    }

    private static Vec3d pick(PlayerEntity client,List<Shot> shots,int steps,Vec3d previous,double[] sides,double[] forwards){
        Candidate best=null;
        for(double side:sides)for(double forward:forwards){
            var input=new Vec3d(side,0,forward);
            var candidate=forecast(client,input,shots,steps,previous);
            if(best==null || ORDER.compare(candidate,best)<0)best=candidate;
        }
        return best.input();
    }

    private static Candidate forecast(PlayerEntity player,Vec3d input,List<Shot> shots,int steps,Vec3d previous){
        double yaw=Math.toRadians(player.yaw),sin=Math.sin(yaw),cos=Math.cos(yaw);
        boolean ground=player.isOnGround();
        double speed=ground?player.getMovementSpeed():0.02;
        double scale=speed/Math.max(1.0,input.length());
        var accel=new Vec3d((input.x*cos-input.z*sin)*scale,0,(input.z*cos+input.x*sin)*scale);
        Vec3d[] starts=shots.stream().map(Shot::position).toArray(Vec3d[]::new);
        Vec3d[] velocities=shots.stream().map(Shot::velocity).toArray(Vec3d[]::new);
        double[] min=new double[shots.size()];
        Arrays.fill(min,Double.POSITIVE_INFINITY);
        Vec3d shift=Vec3d.ZERO,velocity=player.getVelocity();
        for(int i=0;i<steps;i++){
            // Client movement is applied before existing projectiles tick in the shadow trial.
            var move=velocity.add(accel);
            shift=shift.add(move.x,ground?0:move.y,move.z);
            double friction=ground?0.546:0.91;
            velocity=new Vec3d(move.x*friction,ground?0:(move.y-0.08)*0.98,move.z*friction);
            Box box=player.getBoundingBox().offset(shift.x,shift.y,shift.z);
            var bounds=List.of(box.minX,box.minY,box.minZ,box.maxX,box.maxY,box.maxZ);
            for(int j=0;j<shots.size();j++){
                double clearance=((Number)CombatArrowClearance.sample(i,vec(starts[j]),vec(velocities[j]),bounds,false)
                        .get("expandedBoxClearance")).doubleValue();
                min[j]=Math.min(min[j],clearance);
                starts[j]=starts[j].add(velocities[j]);
                velocities[j]=velocities[j].multiply(0.99F).add(0,shots.get(j).gravity?-0.05F:0,0);
            }
        }
        int contacts=0,closeCalls=0;
        double margin=Double.POSITIVE_INFINITY;
        for(double distance:min){
            if(distance<=1e-8)contacts++;
            if(distance<NEAR_MARGIN)closeCalls++;
            margin=Math.min(margin,distance);
        }
        return new Candidate(input,contacts,closeCalls,-shift.x*sin+shift.z*cos,margin,
                Math.abs(input.x-previous.x)+Math.abs(input.z-previous.z));
    }

    private static List<Double> vec(Vec3d v){return List.of(v.x,v.y,v.z);}
    private static Field embeddedField(){
        try{return PersistentProjectileEntity.class.getDeclaredField("inGround");}
        catch(NoSuchFieldException e){throw new IllegalStateException("DODGE_ARROW_GROUND_LAYOUT",e);}
    }
}
