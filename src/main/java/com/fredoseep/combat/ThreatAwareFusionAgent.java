package com.fredoseep.combat;

import com.fredoseep.motion.FusionGuidance;
import com.fredoseep.motion.FusionSearch;
import com.fredoseep.motion.LocalGroundSearch;
import com.fredoseep.motion.MotionInput;
import com.fredoseep.motion.MotionState;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Reusable Fusion decorator. Simulated arrival time and enemy reaction state are branch local.
 * Policy is immutable throughout one search. The executor must replan when its revision changes.
 */
public final class ThreatAwareFusionAgent implements FusionSearch.Agent {
    public static final class Stats {
        public int simulated,meleeRejected,rangedRejected,takeoffPenalties;
        public Map<String,Integer> values(){return Map.of("threat_ticks",simulated,"threat_melee_rejected",meleeRejected,"threat_ranged_rejected",rangedRejected);}
    }
    private record Key(Object terrain,int elapsed,long revision,List<String> enemies,List<String> arrows){}
    private FusionSearch.Agent delegate;
    private MobPrediction.State enemies;
    private final MobPrediction.Geometry geometry;
    private final MobAvoidance.Policy policy;
    private final Stats stats;
    private double takeoffCost;
    public ThreatAwareFusionAgent(FusionSearch.Agent delegate,List<MobPrediction.Enemy> enemies,MobPrediction.Geometry geometry,MobAvoidance.Policy policy,Stats stats){
        this(delegate,enemies,List.of(),geometry,policy,stats);
    }
    public ThreatAwareFusionAgent(FusionSearch.Agent delegate,List<MobPrediction.Enemy> enemies,List<MobPrediction.Shot> observed,MobPrediction.Geometry geometry,MobAvoidance.Policy policy,Stats stats){
        this(delegate,MobPrediction.start(enemies,policy,observed),geometry,policy,stats);
    }
    private ThreatAwareFusionAgent(FusionSearch.Agent delegate,MobPrediction.State enemies,MobPrediction.Geometry geometry,MobAvoidance.Policy policy,Stats stats){
        this.delegate=delegate;this.enemies=enemies;this.geometry=geometry;this.policy=policy;this.stats=stats;
    }
    private ThreatAwareFusionAgent branch(FusionSearch.Agent agent){
        var result=new ThreatAwareFusionAgent(agent,enemies,geometry,policy,stats);
        result.takeoffCost=takeoffCost;
        return result;
    }
    @Override public ThreatAwareFusionAgent copy(){return branch(delegate.copy());}
    @Override public ThreatAwareFusionAgent freshSearchRoot(){return branch(delegate.freshSearchRoot());}
    public int elapsedTicks(){return enemies.ticks();}
    public MobPrediction.State enemyState(){return enemies;}
    @Override public Object contextKey(){
        if(enemies.mobs().isEmpty() && enemies.shots().isEmpty())return delegate.contextKey();
        List<String> mobs=new ArrayList<>(),shots=new ArrayList<>();
        for(var m:enemies.mobs())mobs.add(m.source().id()+":"+q(m.x())+":"+q(m.z())+":"+q(m.vx()*4)+":"+q(m.vz()*4)+":"+m.release());
        for(var a:enemies.shots())shots.add(a.owner()+":"+q(a.flight().position().x())+":"+q(a.flight().position().y())+":"+q(a.flight().position().z())+":"+a.age()+":"+a.observed());
        // Stationary native melee depends on position and remaining cooldown, not absolute time.
        boolean stationary=enemies.shots().isEmpty() && enemies.mobs().stream().allMatch(mob->
                mob.source().meleeReachSquared()>0 && mob.source().speed()==0 && mob.vx()==0 && mob.vz()==0);
        return new Key(delegate.contextKey(),stationary?0:enemies.ticks(),policy.revision(),List.copyOf(mobs),List.copyOf(shots));
    }
    private static long q(double n){return Math.round(n*4);}
    private void advance(MotionState before,MotionState after){
        if(enemies.mobs().isEmpty() && enemies.shots().isEmpty())return;
        boolean exposedJump=before.grounded() && !after.grounded() && after.vy()>.10
                && !delegate.water() && enemies.shots().stream().anyMatch(shot->nearbyFlight(shot,before));
        var next=MobPrediction.step(enemies,before,after,geometry);enemies=next.state();stats.simulated++;
        if(next.danger()!=null){
            if(next.danger().kind().equals("MELEE_REACH"))stats.meleeRejected++;else stats.rangedRejected++;
            throw new IllegalArgumentException("THREAT_"+next.danger().kind());
        }
        if(exposedJump){
            takeoffCost+=8;
            stats.takeoffPenalties++;
        }
    }

    /** Prefer keeping ground steering while a live arrow passes within its next eight ticks. */
    private static boolean nearbyFlight(MobPrediction.Shot shot, MotionState state){
        if(!shot.observed())return false;
        var flight=shot.flight();
        for(int tick=0;tick<=8;tick++,flight=flight.next()){
            var pos=flight.position();
            double dx=pos.x()-state.x(),dz=pos.z()-state.z();
            if(dx*dx+dz*dz<=4 && Math.abs(pos.y()-(state.y()+.9))<=1.55)return true;
        }
        return false;
    }
    @Override public MotionState step(MotionInput input){MotionState before=state(),after=delegate.step(input);advance(before,after);return after;}
    @Override public MotionState stepBreathing(MotionInput input,boolean emergency){MotionState before=state(),after=delegate.stepBreathing(input,emergency);advance(before,after);return after;}
    @Override public FusionSearch.Agent apply(FusionSearch.Interaction interaction){
        ThreatAwareFusionAgent copy=copy();
        if(interaction instanceof FusionSearch.Program program){
            for(var leg:program.steps()){
                if(leg.motion()!=null)for(var frame:leg.motion().frames())copy.step(frame.input());
                else copy=(ThreatAwareFusionAgent)copy.apply(leg.interaction());
            }
            return copy;
        }
        if((!enemies.mobs().isEmpty() || !enemies.shots().isEmpty()) && (interaction.kind().equals("BREAK") || interaction.kind().equals("PLACE")))
            throw new IllegalArgumentException("THREAT_EDIT_GEOMETRY_UNSUPPORTED");
        MotionState before=copy.state();FusionSearch.Agent after=copy.delegate.apply(interaction);
        if(before.positionError(after.state())>.05)throw new IllegalArgumentException("THREAT_MOVING_EDIT_UNSUPPORTED");
        for(int tick=0;tick<interaction.ticks();tick++)copy.advance(before,before);
        copy.delegate=after;return copy;
    }
    @Override public boolean checkpointSafe(){
        if(!delegate.checkpointSafe())return false;
        var probe=enemies;
        for(int i=0;i<3;i++){var next=MobPrediction.step(probe,state(),state(),geometry);if(next.danger()!=null)return false;probe=next.state();}
        return true;
    }
    @Override public double contactCost(){return delegate.contactCost()+takeoffCost;}
    @Override public MotionState state(){return delegate.state();}
    @Override public boolean water(){return delegate.water();}
    @Override public boolean climbing(){return delegate.climbing();}
    @Override public boolean horizontalCollision(){return delegate.horizontalCollision();}
    @Override public boolean submerged(){return delegate.submerged();}
    @Override public int availableAir(){return delegate.availableAir();}
    @Override public double escapeHeight(){return delegate.escapeHeight();}
    @Override public boolean reachedGoal(LocalGroundSearch.Goal goal){return delegate.reachedGoal(goal) && checkpointSafe();}
    @Override public boolean underwaterGoal(LocalGroundSearch.Goal goal){return delegate.underwaterGoal(goal);}
    @Override public boolean pitExitSafe(double y,double rim){return delegate.pitExitSafe(y,rim);}
    @Override public FusionGuidance.Water waterProfile(){return delegate.waterProfile();}
    @Override public MotionInput control(MotionInput input,LocalGroundSearch.Goal goal){return delegate.control(input,goal);}
    @Override public Map<String,Integer> interactionDiagnostics(){return delegate.interactionDiagnostics();}
    @Override public List<? extends FusionSearch.Interaction> interactions(){return delegate.interactions();}
    @Override public List<? extends FusionSearch.Interaction> interactions(LocalGroundSearch.Goal goal){return delegate.interactions(goal);}
    @Override public FusionSearch.Interaction prepare(FusionSearch.Interaction interaction){return delegate.prepare(interaction);}
}
