package com.fredoseep.testing.combat;

import com.fredoseep.mixin.MotionClientAccess;
import com.fredoseep.combat.ProjectileFusion;
import com.fredoseep.combat.MobAvoidance;
import com.fredoseep.combat.MobPrediction;
import com.fredoseep.combat.ClientThreatGeometry;
import com.fredoseep.mixin.MotionProjectileAccess;
import com.fredoseep.motion.MotionInput;
import com.fredoseep.motion.MotionState;
import com.fredoseep.motion.sim.FusionWorld;
import com.fredoseep.motion.sim.GroundAgent;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.projectile.PersistentProjectileEntity;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RayTraceContext;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Set;
import java.util.LinkedHashSet;
import java.util.function.Consumer;

/** Experimental shared-projectile receding-horizon control. Client-thread only, dry arena only.
 * Dynamic mob pushing/future attacks are not simulated; ordinary vanilla ground/air movement is.
 * Reads client observations only, never server future state or a future spawn-probe event. */
public final class ArrowEvasionExperiment {
    public record Control(double x,double z,boolean jump){}
    private boolean navigationBounds;
    /** Navigation may start mid-jump or far from the old fixture's origin. Terrain admission still applies. */
    public ArrowEvasionExperiment navigationBounds(){navigationBounds=true;return this;}
    private void requireRolloutBounds(MinecraftClient c,MotionState state){
        if(navigationBounds){
            if(Math.hypot(state.x()-c.player.getX(),state.z()-c.player.getZ())>12 || state.y()<c.player.getY()-3 || state.y()>c.player.getY()+6)
                throw new IllegalArgumentException("OUTSIDE_LOCAL_COMBAT_HORIZON");
        }else if(state.y()<3.9 || state.y()>5.5 || Math.abs(state.x())>11 || Math.abs(state.z())>11)
            throw new IllegalArgumentException("OUTSIDE_DRY_TEST_ARENA");
    }
    private record Shot(Entity entity,ArrowTrajectory.Flight flight){}
    private record Forecast(ArrowTrajectory.Point position,boolean blockStop,ArrowTrajectory.Point blockPoint,ClientArrowTimingProbe.Stamp stamp,ArrowTrajectory.Point source){}
    private record Candidate(Control input,int hits,int meleeContacts,int bowHits,double firstHit,double score,List<MotionState> path){}
    /** Approximate melee forecast; only explicitly aggressive, living mobs are supplied. */
    public record Melee(UUID id,double x,double y,double z,double vx,double vz){}
    private Set<UUID> threatOwners=Set.of();
    private final Set<UUID> seenOwners=new LinkedHashSet<>();
    private List<Melee> melee=List.of();
    private List<MobPrediction.Enemy> pendingBows=List.of();
    private int pendingBowPlans;
    public void setBowThreats(List<MobPrediction.Enemy> bows){
        var next=List.copyOf(bows);if(!next.equals(pendingBows))threatRevision++;pendingBows=next;
    }
    private long threatRevision,plannedRevision;
    private int meleePlans,maxObservedArrows,maxMelee;
    public void setThreats(Set<UUID> owners,List<Melee> nextMelee){
        Set<UUID> immutable=Set.copyOf(owners);List<Melee> immutableMelee=List.copyOf(nextMelee);
        if(!threatOwners.equals(immutable) || !melee.equals(immutableMelee))threatRevision++;
        threatOwners=immutable;melee=immutableMelee;
    }
    public ArrowEvasionExperiment(Set<UUID> owners){this.target=null;this.anticipate=false;this.threatOwners=Set.copyOf(owners);}
    private final UUID target;
    private final boolean anticipate;
    /** Initial horizontal separation. Provisional: tested safe at 5, unsafe at 8; refine with 6/7 trials. */
    public static final double FIRST_ARROW_DISTANCE=6.0;
    private enum ApproachPhase { UNDECIDED, ADVANCE_EVASION, COMMIT_CHASE }
    private ApproachPhase approachPhase=ApproachPhase.UNDECIDED;
    private int approachStartAge=-1,advanceFrames,advanceStarts,advanceSide,sideChanges,advancingArrowPlans;
    private double initialDistance=-1;
    private UUID firstArrow;
    private int firstArrowSeenAge=-1;
    private String approachExit="NONE";
    private int bowAge=-100,bowDraw,preemptivePlans,rushDecisions,bowComparisons;
    private Entity bowEntity;
    private boolean bowUsing;
    private Control pursuit;
    private double observedTargetX,observedTargetZ,observedVX,observedVZ;
    private final Map<String,Integer> bowDecisions=new LinkedHashMap<>();
    private record BowCandidate(Control input,int hits,int unresolved,int riskMask,double endDistance,
                                double approachDistance,int contactTick,int burst,List<MotionState> path){}
    public void observeBow(Entity shooter,int age,boolean using,int draw){
        if(bowEntity!=null && bowEntity.getUuid().equals(shooter.getUuid()) && age>bowAge){
            observedVX=(shooter.getX()-observedTargetX)/(age-bowAge);observedVZ=(shooter.getZ()-observedTargetZ)/(age-bowAge);
        }else if(bowEntity==null){observedVX=shooter.getVelocity().x;observedVZ=shooter.getVelocity().z;}
        double speed=Math.hypot(observedVX,observedVZ);if(speed>.23){observedVX*=.23/speed;observedVZ*=.23/speed;}
        observedTargetX=shooter.getX();observedTargetZ=shooter.getZ();
        bowEntity=shooter;bowAge=age;bowUsing=using;bowDraw=draw;
    }
    public void observePursuit(double x,double z){pursuit=new Control(x,z,false);}

    private int lastAge=-1,lastMeasured=-1,plans,rejected,overrides,matchedPlayer,matchedArrow,missingArrow,predictionErrors;
    private double playerError,arrowError;
    private int rebaseReplans;
    private int embeddedObservations,stoppedChecks,unexpectedStops,blockStillFlying,largeFlightResiduals;
    private final Map<UUID,String> arrowStates=new LinkedHashMap<>();
    private final Map<String,Integer> alignmentCounts=new LinkedHashMap<>();
    private MotionState expectedPlayer;
    private Map<UUID,Forecast> expectedArrows=Map.of();
    private Control current;
    public ArrowEvasionExperiment(UUID target){this(target,false);}
    public ArrowEvasionExperiment(UUID target,boolean anticipate){this.target=target;this.anticipate=anticipate;this.threatOwners=Set.of(target);}
    public void invalidateTerrain(){lastAge=-1;plannedRevision=-1;current=null;}
    /** Includes the current body and exact analog strength; native terrain admission still applies. */
    public static List<Box> movementPath(MinecraftClient c,Control action){
        return FusionWorld.in(c.world,Map.of(),()->{
            GroundAgent ghost=GroundAgent.forCombatPrediction(c,c.player);List<Box> path=new ArrayList<>();path.add(ghost.getBoundingBox());
            for(int i=0;i<12;i++){ghost.stepCombatInput(action.x(),action.z(),action.jump() && i==0);path.add(ghost.getBoundingBox());}
            return List.copyOf(path);
        });
    }
    public Control update(MinecraftClient c,double targetX,double targetZ,Consumer<Map<String,Object>> log){
        try{return calculate(c,targetX,targetZ,log);}
        catch(RuntimeException failure){predictionErrors++;lastAge=c.player.age;current=null;expectedPlayer=null;expectedArrows=Map.of();log.accept(Map.of("kind","prediction_error","age",lastAge,"error",failure.toString()));return null;}
    }
    private Control calculate(MinecraftClient c,double targetX,double targetZ,Consumer<Map<String,Object>> log){
        int age=c.player.age;
        if(age==lastAge)return current;
        measure(c,age,log);
        List<Shot> shots=new ArrayList<>();
        for(Entity e:c.world.getEntities(c.player,c.player.getBoundingBox().expand(20),entity->entity instanceof PersistentProjectileEntity)){
            PersistentProjectileEntity arrow=(PersistentProjectileEntity)e;Entity owner=arrow.getOwner();
            if(owner==null || !threatOwners.contains(owner.getUuid()))continue;
            Vec3d v=arrow.getVelocity();
            String state=!arrow.isAlive()?"REMOVED":embedded(arrow)?"EMBEDDED":arrow.isTouchingWater()?"WET_UNSUPPORTED":v.x*v.x+v.y*v.y+v.z*v.z<.001?"NO_MOTION":"FLYING";
            String previous=arrowStates.put(arrow.getUuid(),state);
            if(!state.equals(previous))log.accept(Map.of("kind","arrow_state","age",age,"id",arrow.getUuid().toString(),"state",state,"position",List.of(arrow.getX(),arrow.getY(),arrow.getZ()),"velocity",List.of(v.x,v.y,v.z)));
            if(state.equals("EMBEDDED"))embeddedObservations++;
            if(!state.equals("FLYING"))continue;
            seenOwners.add(owner.getUuid());
            shots.add(new Shot(arrow,new ArrowTrajectory.Flight(new ArrowTrajectory.Point(arrow.getX(),arrow.getY(),arrow.getZ()),new ArrowTrajectory.Point(v.x,v.y,v.z),!arrow.hasNoGravity())));
        }
        if(anticipate)advancePhase(c,targetX,targetZ,shots,log);
        // Recheck native state before reusing the second input tick of an old plan.
        if(shots.isEmpty() && melee.isEmpty() && pendingBows.isEmpty() && ProjectileFusion.tracks(c).isEmpty()){
            lastAge=age;current=null;expectedPlayer=null;expectedArrows=Map.of();
            return anticipate?beforeRelease(c,targetX,targetZ,log):null;
        }
        boolean changed=sourceChanged(shots) || threatRevision!=plannedRevision || ProjectileFusion.tracks(c).stream().anyMatch(t->!(t.entity() instanceof PersistentProjectileEntity) || t.entity().isTouchingWater());
        if(lastAge>=0 && age-lastAge<2 && current!=null && !changed)return new Control(current.x(),current.z(),false);
        if(lastAge>=0 && age-lastAge<2 && current!=null && changed){rebaseReplans++;log.accept(Map.of("kind","plan_invalidated","age",age,"reason","ARROW_CORRECTION_COLLISION_OR_SET_CHANGED"));}
        lastAge=age;plannedRevision=threatRevision;current=null;expectedPlayer=null;expectedArrows=Map.of();
        maxObservedArrows=Math.max(maxObservedArrows,shots.size());maxMelee=Math.max(maxMelee,melee.size());
        // Never silently truncate a threat set and call it safe.
        if(shots.size()>8){log.accept(Map.of("kind","unsupported","reason","TOO_MANY_ARROWS","age",age));return null;}
        if(melee.size()>8){log.accept(Map.of("kind","unsupported","reason","TOO_MANY_MELEE","age",age));return null;}
        long began=System.nanoTime();List<Candidate> candidates=new ArrayList<>();List<String> failures=new ArrayList<>();
        double bearing=Math.atan2(targetZ-c.player.getZ(),targetX-c.player.getX());
        FusionWorld.in(c.world,Map.of(),()->{
            List<Control> directions=new ArrayList<>();
            if(advancing())directions.addAll(advancingInputs(bearing,true));
            else for(int direction=-1;direction<8;direction++){
                double angle=bearing+direction*Math.PI/4;
                directions.add(direction<0?new Control(0,0,false):new Control(Math.cos(angle),Math.sin(angle),false));
            }
            for(Control direction:directions)for(boolean jump:List.of(false,true)){
                if(jump && !c.player.isOnGround())continue;
                Control input=new Control(direction.x(),direction.z(),jump);
                try{candidates.add(simulate(c,shots,input,targetX,targetZ));}
                catch(IllegalArgumentException unsupported){rejected++;if(failures.size()<3)failures.add(unsupported.toString());}
            }
            return null;
        });
        if(candidates.isEmpty()){log.accept(Map.of("kind","unsupported","age",age,"reason","NO_VALID_ROLLOUT","failures",failures));return null;}
        Candidate best=candidates.stream().min(Comparator.comparingInt((Candidate a)->a.hits()+a.meleeContacts())
                .thenComparing(Comparator.comparingDouble(Candidate::firstHit).reversed()).thenComparingDouble(Candidate::score)).orElseThrow();
        plans++;if(!pendingBows.isEmpty())pendingBowPlans++;if(!melee.isEmpty())meleePlans++;if(advancing())advancingArrowPlans++;overrides++;current=best.input();expectedPlayer=best.path().get(0);
        Map<UUID,Forecast> next=new LinkedHashMap<>();for(Shot shot:shots)next.put(shot.entity().getUuid(),forecast(c,shot));expectedArrows=Map.copyOf(next);
        Map<String,Object> row=new LinkedHashMap<>();row.put("kind","plan");row.put("age",age);row.put("observedArrows",shots.size());row.put("candidates",candidates.size());row.put("rejected",rejected);
        row.put("approachPhase",approachPhase.name());row.put("predictedHits",best.hits());row.put("predictedBowHits",best.bowHits());row.put("pendingBows",pendingBows.size());row.put("bowInputs",pendingBows.stream().map(e->Map.of("id",e.id().toString(),"releaseInTicks",e.bowReleaseTicks(),"position",List.of(e.x(),e.y(),e.z()),"velocity",List.of(e.vx(),e.vz()))).toList());row.put("predictedMeleeContacts",best.meleeContacts());row.put("meleeThreats",melee.size());row.put("meleeInputs",melee.stream().map(m->Map.of("id",m.id().toString(),"position",List.of(m.x(),m.y(),m.z()),"velocity",List.of(m.vx(),m.vz()))).toList());row.put("firstPredictedHitTick",Double.isFinite(best.firstHit())?best.firstHit():-1);
        row.put("allCandidatesRisky",candidates.stream().allMatch(a->a.hits()+a.meleeContacts()>0));
        row.put("input",List.of(current.x(),current.z(),current.jump()));row.put("elapsedMicros",(System.nanoTime()-began)/1000);
        row.put("candidateRisk",candidates.stream().map(a->Map.of("input",List.of(a.input().x(),a.input().z(),a.input().jump()),"hits",a.hits(),"bowHits",a.bowHits(),"meleeContacts",a.meleeContacts(),"firstHit",Double.isFinite(a.firstHit())?a.firstHit():-1)).toList());
        row.put("playerPath",best.path().stream().map(s->List.of(s.x(),s.y(),s.z())).toList());row.put("failures",failures);
        row.put("arrows",shots.stream().map(s->Map.of("owner",((PersistentProjectileEntity)s.entity()).getOwner().getUuid().toString(),"id",s.entity().getUuid().toString(),"position",point(s.flight().position()),"velocity",point(s.flight().velocity()),"clock",clock(ClientArrowTimingProbe.stamp(s.entity().getUuid())))).toList());
        log.accept(row);return current;
    }
    private boolean advancing(){return anticipate && approachPhase==ApproachPhase.ADVANCE_EVASION;}
    private void advancePhase(MinecraftClient c,double tx,double tz,List<Shot> shots,Consumer<Map<String,Object>> log){
        int age=c.player.age;
        if(approachPhase==ApproachPhase.UNDECIDED){
            if(bowEntity==null || pursuit==null || age<bowAge || age-bowAge>4)return;
            initialDistance=Math.hypot(tx-c.player.getX(),tz-c.player.getZ());approachStartAge=age;
            approachPhase=initialDistance>FIRST_ARROW_DISTANCE?ApproachPhase.ADVANCE_EVASION:ApproachPhase.COMMIT_CHASE;
            if(advancing())advanceStarts++;
            log.accept(Map.of("kind","approach_phase","age",age,"phase",approachPhase.name(),"distance",initialDistance,"threshold",FIRST_ARROW_DISTANCE,"reason","INITIAL_DISTANCE_LATCH"));
        }
        if(!advancing())return;
        advanceFrames++;
        if(firstArrow==null && !shots.isEmpty()){
            firstArrow=shots.get(0).entity().getUuid();firstArrowSeenAge=age;
            log.accept(Map.of("kind","first_arrow_seen","age",age,"id",firstArrow.toString(),"distance",Math.hypot(tx-c.player.getX(),tz-c.player.getZ())));
        }
        if(firstArrow!=null){
            ClientArrowTimingProbe.Stamp clock=ClientArrowTimingProbe.stamp(firstArrow);
            if(clock!=null && clock.collisions()>0){commit(log,age,"ARROW_ENTITY_COLLISION");return;}
            String nativeState=arrowStates.get(firstArrow);
            if("EMBEDDED".equals(nativeState)){commit(log,age,"ARROW_EMBEDDED");return;}
            Shot tracked=shots.stream().filter(a->firstArrow.equals(a.entity().getUuid())).findFirst().orElse(null);
            if(tracked!=null){
                double dx=tracked.entity().getX()-c.player.getX(),dz=tracked.entity().getZ()-c.player.getZ();
                Vec3d v=tracked.entity().getVelocity();
                if(Math.hypot(dx,dz)>1.5 && dx*v.x+dz*v.z>0){commit(log,age,"ARROW_PASSED_HORIZONTAL");return;}
            }else if(age-firstArrowSeenAge>=3){commit(log,age,"ARROW_LOST_TRACK");return;}
        }
        if(age-approachStartAge>=80)commit(log,age,"APPROACH_TIMEOUT");
    }
    private void commit(Consumer<Map<String,Object>> log,int age,String reason){
        approachPhase=ApproachPhase.COMMIT_CHASE;approachExit=reason;
        // End the two-tick cached input immediately when the phase changes.
        current=null;expectedPlayer=null;expectedArrows=Map.of();
        log.accept(Map.of("kind","approach_phase","age",age,"phase",approachPhase.name(),"reason",reason,"firstArrow",firstArrow==null?"none":firstArrow.toString()));
    }
    /** All headings have a positive radial component. No pure lateral or reverse input. */
    private static List<Control> forwardInputs(double bearing,boolean straight,int side){
        List<Control> out=new ArrayList<>();
        if(straight)out.add(new Control(Math.cos(bearing),Math.sin(bearing),false));
        for(int sign:new int[]{-1,1})if(side==0 || side==sign)for(int degrees:new int[]{30,45,60,75}){
            double angle=bearing+Math.toRadians(sign*degrees);out.add(new Control(Math.cos(angle),Math.sin(angle),false));
        }
        return out;
    }
    private List<Control> advancingInputs(double bearing,boolean straight){
        double retreatSpeed=Math.max(0,observedVX*Math.cos(bearing)+observedVZ*Math.sin(bearing));
        return forwardInputs(bearing,straight,0).stream().filter(input->
                .215*(input.x()*Math.cos(bearing)+input.z()*Math.sin(bearing))>=retreatSpeed+.03).toList();
    }
    private Control beforeRelease(MinecraftClient c,double tx,double tz,Consumer<Map<String,Object>> log){
        if(!advancing() || pursuit==null)return null;
        int age=c.player.age,stale=age-bowAge;
        if(bowEntity==null || !bowEntity.isAlive() || stale<0 || stale>4)return null;
        // In-flight but temporarily unobserved: do not invent another release during the grace period.
        if(firstArrow!=null)return null;
        double distance=Math.hypot(tx-c.player.getX(),tz-c.player.getZ());
        int draw=bowUsing?Math.min(26,bowDraw+stale):0;
        int nominal=Math.max(0,20-draw),early=Math.max(0,nominal-2),late=nominal+3;
        int burst=Math.min(late+10,nominal+(int)Math.ceil(distance/1.4)+4);
        int[] release={early,nominal,late};long began=System.nanoTime();
        List<BowCandidate> baseline=new ArrayList<>(),candidates=new ArrayList<>();List<String> failures=new ArrayList<>();
        double bearing=Math.atan2(tz-c.player.getZ(),tx-c.player.getX());
        FusionWorld.in(c.world,Map.of(),()->{
            try{baseline.add(bowRollout(c,pursuit,0,tx,tz,release));}
            catch(IllegalArgumentException unsupported){failures.add(unsupported.toString());}
            for(Control input:advancingInputs(bearing,false)){
                try{candidates.add(bowRollout(c,input,burst,tx,tz,release));}
                catch(IllegalArgumentException unsupported){rejected++;if(failures.size()<3)failures.add(unsupported.toString());}
            }
            return null;
        });
        if(candidates.isEmpty()){bowDecision(log,age,"UNSUPPORTED_ADVANCE",Map.of("failures",failures));return null;}
        bowComparisons++;
        // Prefer resolving threats, then fewer hits. Later impact alone never wins.
        // Preserve a chosen side on risk ties, then maximize forward progress.
        BowCandidate best=candidates.stream().min(Comparator.comparingInt((BowCandidate a)->a.hits()+a.unresolved())
                .thenComparingInt(a->advanceSide!=0 && sideOf(a.input(),bearing)!=advanceSide?1:0)
                .thenComparingDouble(BowCandidate::approachDistance).thenComparingDouble(BowCandidate::endDistance)).orElseThrow();
        int side=sideOf(best.input(),bearing);if(advanceSide!=0 && side!=advanceSide)sideChanges++;advanceSide=side;
        preemptivePlans++;current=best.input();expectedPlayer=best.path().get(0);
        Map<String,Object> detail=new LinkedHashMap<>();detail.put("distance",distance);detail.put("drawTicks",draw);detail.put("releaseWindow",List.of(early,nominal,late));
        detail.put("baseline",baseline.isEmpty()?Map.of("unsupported",true):bowRisk(baseline.get(0)));detail.put("candidateRisk",candidates.stream().map(ArrowEvasionExperiment::bowRisk).toList());
        detail.put("chosen",bowRisk(best));detail.put("allCandidatesRisky",candidates.stream().allMatch(a->a.hits()+a.unresolved()>0));
        detail.put("elapsedMicros",(System.nanoTime()-began)/1000);detail.put("failures",failures);detail.put("horizon",late+48);
        detail.put("radialInput",best.input().x()*Math.cos(bearing)+best.input().z()*Math.sin(bearing));
        detail.put("playerPath",best.path().stream().map(a->List.of(a.x(),a.y(),a.z())).toList());
        bowDecision(log,age,"ADVANCE_EVASION",detail);return current;
    }
    private static int sideOf(Control input,double bearing){return Math.cos(bearing)*input.z()-Math.sin(bearing)*input.x()<0?-1:1;}
    private void bowDecision(Consumer<Map<String,Object>> log,int age,String mode,Map<String,Object> details){
        bowDecisions.merge(mode,1,Integer::sum);
        Map<String,Object> row=new LinkedHashMap<>(details);row.put("kind","bow_decision");row.put("mode",mode);row.put("age",age);log.accept(row);
    }
    private static Map<String,Object> bowRisk(BowCandidate c){
        return Map.of("input",List.of(c.input().x(),c.input().z(),false),"burst",c.burst(),"hits",c.hits(),"unresolved",c.unresolved(),"riskMask",c.riskMask(),"contactTick",c.contactTick(),"approachDistance",c.approachDistance(),"endDistance",c.endDistance());
    }
    private BowCandidate bowRollout(MinecraftClient c,Control input,int burst,double tx,double tz,int[] release){
        GroundAgent ghost=GroundAgent.forCombatPrediction(c,c.player);List<MotionState> path=new ArrayList<>();
        List<ArrowTrajectory.Flight> hypotheses=new ArrayList<>();List<Boolean> stopped=new ArrayList<>();
        Box before=ghost.getBoundingBox();int hits=0,riskMask=0,contactTick=99;double approachDistance=Double.POSITIVE_INFINITY;
        double vx=observedVX,vz=observedVZ;
        ContactFollowServo follow=new ContactFollowServo(true);
        follow.observe(0,0,tx-vx,tz-vz);
        for(int tick=0;tick<release[release.length-1]+48;tick++){
            double targetX=tx+vx*Math.min(tick,8),targetZ=tz+vz*Math.min(tick,8);
            // At each release hypothesis the shooter re-aims at this candidate's future body.
            for(int at:release)if(at==tick){
                double sx=bowEntity.getX()+vx*Math.min(tick,8),sz=bowEntity.getZ()+vz*Math.min(tick,8),sy=bowEntity.getY()+1.64;
                double dx=ghost.getX()-sx,dz=ghost.getZ()-sz,dy=ghost.getY()+.6-sy+Math.hypot(dx,dz)*.2;
                double length=Math.sqrt(dx*dx+dy*dy+dz*dz);
                if(length<.01)throw new IllegalArgumentException("DEGENERATE_LAUNCH");
                for(double spread:new double[]{-.06,0,.06}){
                    double cosine=Math.cos(spread),sine=Math.sin(spread);
                    hypotheses.add(new ArrowTrajectory.Flight(new ArrowTrajectory.Point(sx,sy,sz),new ArrowTrajectory.Point((dx*cosine-dz*sine)*1.6/length,dy*1.6/length,(dx*sine+dz*cosine)*1.6/length),true));stopped.add(false);
                }
            }
            follow.observe(tick+1,tick,targetX,targetZ);
            Vec3d carried=ghost.getVelocity();ContactFollowServo.Command pursue=follow.command(tick,ghost.getX(),ghost.getZ(),carried.x,carried.z,ghost.isOnGround());
            // Baseline's first tick uses the actual live servo input, including analog strength.
            Control control=tick<burst?input:tick==0?pursuit:new Control(pursue.x(),pursue.z(),false);
            MotionState state=ghost.stepCombatInput(control.x(),control.z());path.add(state);Box after=ghost.getBoundingBox();
            requireRolloutBounds(c,state);
            double separation=Math.hypot(state.x()-targetX,state.z()-targetZ);
            if(separation<=3.25 && contactTick==99)contactTick=tick+1;
            if(tick==7)approachDistance=separation;
            for(int i=0;i<hypotheses.size();i++)if(!stopped.get(i)){
                ArrowTrajectory.Flight a=hypotheses.get(i),next=a.next();
                if(!c.world.getFluidState(new BlockPos(a.position().x(),a.position().y(),a.position().z())).isEmpty()
                        || !c.world.getFluidState(new BlockPos(next.position().x(),next.position().y(),next.position().z())).isEmpty())throw new IllegalArgumentException("WET_ARROW_PATH");
                HitResult wall=c.world.rayTrace(new RayTraceContext(vec(a.position()),vec(next.position()),RayTraceContext.ShapeType.COLLIDER,RayTraceContext.FluidHandling.NONE,bowEntity));
                double length=Math.sqrt(sq(next.position().x()-a.position().x())+sq(next.position().y()-a.position().y())+sq(next.position().z()-a.position().z()));
                Vec3d at=wall.getPos();double wallFraction=wall.getType()==HitResult.Type.MISS?Double.POSITIVE_INFINITY:Math.sqrt(sq(at.x-a.position().x())+sq(at.y-a.position().y())+sq(at.z-a.position().z()))/Math.max(1e-12,length);
                double hit=ArrowTrajectory.movingHit(a.position(),next.position(),body(before),body(after),.3);
                if(Double.isFinite(hit) && hit<=wallFraction){hits++;riskMask|=1<<i;stopped.set(i,true);}
                else if(Double.isFinite(wallFraction))stopped.set(i,true);
                hypotheses.set(i,next);
            }
            before=after;
        }
        int unresolved=0;for(boolean stop:stopped)if(!stop)unresolved++;
        MotionState end=path.get(path.size()-1);
        return new BowCandidate(input,hits,unresolved,riskMask,Math.hypot(end.x()-tx-vx*8,end.z()-tz-vz*8),approachDistance,contactTick,burst,List.copyOf(path));
    }
    private Candidate simulate(MinecraftClient c,List<Shot> shots,Control input,double tx,double tz){
        GroundAgent ghost=GroundAgent.forCombatPrediction(c,c.player);List<MotionState> path=new ArrayList<>();
        int hits=0,contacts=0;double first=Double.POSITIVE_INFINITY;Box before=ghost.getBoundingBox();
        Set<UUID> released=new LinkedHashSet<>();for(Shot shot:shots)if(shot.entity() instanceof PersistentProjectileEntity a && a.getOwner()!=null && a.age<=3)released.add(a.getOwner().getUuid());
        var future=MobPrediction.start(pendingBows.stream().filter(e->!released.contains(e.id())).toList(),MobAvoidance.snapshot());
        var geometry=new ClientThreatGeometry(c);Set<UUID> predictedBowHits=new LinkedHashSet<>();MotionState prior=new MotionState(c.player.getX(),c.player.getY(),c.player.getZ(),c.player.getVelocity().x,c.player.getVelocity().y,c.player.getVelocity().z,c.player.isOnGround());
        double[] mx=new double[melee.size()],mz=new double[melee.size()];boolean[] touched=new boolean[melee.size()];
        for(int i=0;i<melee.size();i++){mx[i]=melee.get(i).x();mz[i]=melee.get(i).z();}
        float yaw=(float)Math.toDegrees(Math.atan2(-input.x(),input.z()));boolean moving=Math.hypot(input.x(),input.z())>.1;
        for(int tick=0;tick<12;tick++){
            ghost.setSprinting(false);((MotionClientAccess)(Object)ghost).fredobot$setSprintWindow(0);
            MotionState s=ghost.step(new MotionInput(moving,false,false,false,input.jump() && tick==0,false,false,yaw,0));path.add(s);Box after=ghost.getBoundingBox();
            requireRolloutBounds(c,s);
            if(!future.mobs().isEmpty()){
                var next=MobPrediction.step(future,prior,s,geometry);future=next.state();
                if(next.danger()!=null){predictedBowHits.add(next.danger().enemy());first=Math.min(first,tick+1);}
            }
            prior=s;
            for(int i=0;i<melee.size();i++){
                Melee mob=melee.get(i);double dx=s.x()-mx[i],dz=s.z()-mz[i],distance=Math.max(.001,Math.hypot(dx,dz));
                double decay=Math.pow(.7,tick),vx=mob.vx()*decay,vz=mob.vz()*decay;
                if(Math.hypot(vx,vz)>.16){mx[i]+=vx;mz[i]+=vz;}
                else {mx[i]+=.115*dx/distance;mz[i]+=.115*dz/distance;}
                // Conservative close-contact proxy, not an exact vanilla attack cooldown/model.
                if(!touched[i] && Math.hypot(s.x()-mx[i],s.z()-mz[i])<1.7 && after.minY<mob.y()+1.95 && after.maxY>mob.y()){
                    touched[i]=true;contacts++;first=Math.min(first,tick+1);
                }
            }
            before=after;
        }
        ProjectileFusion.Risk risk=ProjectileFusion.risk(c,ProjectileFusion.boxes(c.player.getBoundingBox(),path));
        hits=risk.hits()+predictedBowHits.size();first=Math.min(first,risk.first());
        MotionState end=path.get(path.size()-1);
        // Risk dominates. Among equal-risk candidates prefer approach and stable walking.
        double score=Math.hypot(end.x()-tx,end.z()-tz)+(input.jump()?.12:0);
        return new Candidate(input,hits,contacts,predictedBowHits.size(),first,score,List.copyOf(path));
    }
    private void measure(MinecraftClient c,int age,Consumer<Map<String,Object>> log){
        if(age!=lastAge+1 || expectedPlayer==null || age==lastMeasured)return;lastMeasured=age;
        double e=Math.sqrt(sq(c.player.getX()-expectedPlayer.x())+sq(c.player.getY()-expectedPlayer.y())+sq(c.player.getZ()-expectedPlayer.z()));playerError+=e;matchedPlayer++;
        List<Entity> live=c.world.getEntities(c.player,c.player.getBoundingBox().expand(24),entity->expectedArrows.containsKey(entity.getUuid()));
        double maxArrow=0;int found=0,flightCount=0,stops=0,largeResiduals=0,blockMismatch=0;
        List<Map<String,Object>> details=new ArrayList<>();
        for(Entity entity:live){
            PersistentProjectileEntity arrow=(PersistentProjectileEntity)entity;Forecast forecast=expectedArrows.get(arrow.getUuid());found++;
            ClientArrowTimingProbe.Stamp now=ClientArrowTimingProbe.stamp(arrow.getUuid());
            String alignment=alignment(forecast,now);alignmentCounts.merge(alignment,1,Integer::sum);
            String state;
            double error=distance(arrow,forecast.position());
            if(embedded(arrow)){
                stoppedChecks++;stops++;state="COLLISION_STOP";
                if(!forecast.blockStop())unexpectedStops++;
            }else if(!alignment.equals("ALIGNED") && !alignment.equals("UNOBSERVED")){state=alignment;}
            else if(forecast.blockStop()){blockStillFlying++;blockMismatch++;state="PREDICTED_BLOCK_STILL_FLYING";}
            else {
                // Keep free-flight residuals separate from native collision transitions.
                state=alignment.equals("ALIGNED")?"FLYING":"TIMING_UNOBSERVED";
                if(alignment.equals("ALIGNED")){arrowError+=error;matchedArrow++;flightCount++;maxArrow=Math.max(maxArrow,error);
                    if(error>.1){largeFlightResiduals++;largeResiduals++;}}
            }
            Map<String,Object> detail=new LinkedHashMap<>();detail.put("id",arrow.getUuid().toString());detail.put("state",state);
            detail.put("alignment",alignment);detail.put("clockBefore",clock(forecast.stamp()));detail.put("clockNow",clock(now));
            detail.put("predictedBlockStop",forecast.blockStop());detail.put("rawFreeFlightError",error);
            detail.put("actualPosition",List.of(arrow.getX(),arrow.getY(),arrow.getZ()));detail.put("predictedPosition",point(forecast.position()));
            if(forecast.blockStop())detail.put("blockPoint",point(forecast.blockPoint()));details.add(detail);
        }
        missingArrow+=expectedArrows.size()-found;
        Map<String,Object> row=new LinkedHashMap<>();row.put("kind","prediction_check");row.put("age",age);row.put("playerPositionError",e);
        row.put("observedArrows",found);row.put("missingArrows",expectedArrows.size()-found);row.put("flyingArrowChecks",flightCount);
        row.put("collisionStops",stops);row.put("blockStillFlying",blockMismatch);row.put("largeFlightResiduals",largeResiduals);
        row.put("maxArrowPositionError",maxArrow);row.put("arrows",details);log.accept(row);
    }
    private Forecast forecast(MinecraftClient c,Shot shot){
        ArrowTrajectory.Point from=shot.flight().position(),to=shot.flight().next().position();
        HitResult wall=c.world.rayTrace(new RayTraceContext(vec(from),vec(to),RayTraceContext.ShapeType.COLLIDER,RayTraceContext.FluidHandling.NONE,shot.entity()));
        Vec3d p=wall.getPos();return new Forecast(to,wall.getType()!=HitResult.Type.MISS,new ArrowTrajectory.Point(p.x,p.y,p.z),ClientArrowTimingProbe.stamp(shot.entity().getUuid()),from);
    }
    public Map<String,Object> summary(){
        Map<String,Object> out=new LinkedHashMap<>();out.put("seenOwners",seenOwners.stream().map(UUID::toString).toList());out.put("meleePlans",meleePlans);out.put("pendingBowPlans",pendingBowPlans);out.put("maxMelee",maxMelee);out.put("maxObservedArrows",maxObservedArrows);out.put("approachPhase",approachPhase.name());out.put("approachExit",approachExit);out.put("initialDistance",initialDistance);out.put("distanceThreshold",FIRST_ARROW_DISTANCE);out.put("advanceStarts",advanceStarts);out.put("advanceFrames",advanceFrames);out.put("advancingArrowPlans",advancingArrowPlans);out.put("sideChanges",sideChanges);out.put("bowComparisons",bowComparisons);out.put("bowDecisions",Map.copyOf(bowDecisions));out.put("preemptivePlans",preemptivePlans);out.put("rushDecisions",rushDecisions);out.put("predictionErrors",predictionErrors);out.put("plans",plans);out.put("overrides",overrides);out.put("rejectedCandidates",rejected);
        out.put("playerChecks",matchedPlayer);out.put("meanPlayerError",matchedPlayer==0?0:playerError/matchedPlayer);
        out.put("arrowChecks",matchedArrow);out.put("meanArrowError",matchedArrow==0?0:arrowError/matchedArrow);out.put("missingArrows",missingArrow);
        out.put("embeddedObservations",embeddedObservations);out.put("collisionStops",stoppedChecks);out.put("unexpectedStops",unexpectedStops);
        out.put("predictedBlockStillFlying",blockStillFlying);out.put("largeFlightResiduals",largeFlightResiduals);out.put("rebaseReplans",rebaseReplans);out.put("alignmentCounts",Map.copyOf(alignmentCounts));return out;
    }
    private boolean sourceChanged(List<Shot> shots){
        if(expectedArrows.size()!=shots.size())return true;
        for(Shot shot:shots){Forecast old=expectedArrows.get(shot.entity().getUuid());
            if(old==null)return true;
            ClientArrowTimingProbe.Stamp now=ClientArrowTimingProbe.stamp(shot.entity().getUuid());
            if(old.stamp()!=null && now!=null && (old.stamp().corrections()!=now.corrections() || old.stamp().collisions()!=now.collisions()))return true;
        }
        return false;
    }
    private static String alignment(Forecast expected,ClientArrowTimingProbe.Stamp now){
        ClientArrowTimingProbe.Stamp before=expected.stamp();
        if(before==null || now==null)return "UNOBSERVED";
        if(now.collisions()!=before.collisions())return "ENTITY_COLLISION";
        if(now.corrections()!=before.corrections())return "NETWORK_CORRECTION";
        long ticks=now.ticks()-before.ticks();
        if(ticks==0)return "ARROW_NOT_ADVANCED";
        if(ticks!=1)return "ARROW_TICK_COUNT_MISMATCH";
        if(now.tickStart()==null || now.tickEnd()==null)return "INCOMPLETE_TICK_PAIR";
        if(ClientArrowTimingProbe.distance(now.tickStart().position(),expected.source())>.001)return "SOURCE_CHANGED_BEFORE_TICK";
        return "ALIGNED";
    }
    private static Map<String,Object> clock(ClientArrowTimingProbe.Stamp s){return s==null?Map.of("observed",false):Map.of("observed",true,"ticks",s.ticks(),"corrections",s.corrections(),"collisions",s.collisions());}
    private static boolean embedded(PersistentProjectileEntity arrow){return ((MotionProjectileAccess)(Object)arrow).fredobot$isInGround();}
    private static double distance(Entity arrow,ArrowTrajectory.Point p){return Math.sqrt(sq(arrow.getX()-p.x())+sq(arrow.getY()-p.y())+sq(arrow.getZ()-p.z()));}
    private static List<Double> point(ArrowTrajectory.Point p){return List.of(p.x(),p.y(),p.z());}
    private static Vec3d vec(ArrowTrajectory.Point p){return new Vec3d(p.x(),p.y(),p.z());}
    private static ArrowTrajectory.Body body(Box b){return new ArrowTrajectory.Body(b.minX,b.minY,b.minZ,b.maxX,b.maxY,b.maxZ);}
    private static double sq(double x){return x*x;}
}
