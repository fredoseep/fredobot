package com.fredoseep.testing.combat;

import com.fredoseep.combat.MobAvoidance;
import com.fredoseep.combat.ClientThreatGeometry;
import com.fredoseep.combat.ObservedArrowThreats;
import com.fredoseep.combat.ThreatReactionGate;
import com.fredoseep.combat.ProjectileFusion;
import com.fredoseep.combat.MobPrediction;
import com.fredoseep.combat.ThreatAwareFusionAgent;
import com.fredoseep.motion.FusionSearch;
import com.fredoseep.mixin.MotionClientAccess;
import com.fredoseep.mixin.MotionLivingAccess;
import com.fredoseep.motion.LocalGroundSearch;
import com.fredoseep.motion.MotionCoordinator;
import com.fredoseep.motion.MotionDebug;
import com.fredoseep.motion.MotionInput;
import com.fredoseep.motion.MotionPlan;
import com.fredoseep.motion.MotionSequence;
import com.fredoseep.motion.MotionState;
import com.fredoseep.motion.sim.FusionWorld;
import com.fredoseep.motion.sim.GroundAgent;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.GameMenuScreen;
import net.minecraft.client.input.Input;
import net.minecraft.entity.Entity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.util.Hand;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** Opt-in experiment only. Native Fusion ground motion + branch-local approximate enemy reactions.
 * Pauses using the vanilla menu during search. It never cancels the caller's original goal.
 */
public final class ThreatNavigationExperiment implements AutoCloseable {
    private static ThreatNavigationExperiment active;
    private final MinecraftClient client;
    private final Object world;
    private final LocalGroundSearch.Goal goal;
    private final Consumer<Map<String,Object>> log;
    private final Input saved;
    private final boolean autoJump;
    private final Input owned=new RouteInput();
    private List<MixedThreatController.Enemy> observed=List.of();
    private long observedTick=-1;
    private int observedAge=-100,lastInputAge=-1,pendingAge=-1;
    private String phase="PLAN",failure="NONE";
    private boolean closed;
    private GameMenuScreen pause;
    private long pausedAt,previewAt;
    private FusionSearch search;
    private final ArrowEvasionExperiment emergency=new ArrowEvasionExperiment(Set.of()).navigationBounds();
    private final ThreatReactionGate reactionGate=new ThreatReactionGate();
    private boolean deferredLogged;
    private final ArrayDeque<Map<String,Object>> recentInputs=new ArrayDeque<>();
    private MotionState searchInitial;
    private int clearDodgeFrames,lastClearDodgeAge=-1;
    private MotionPlan plan;
    private MotionSequence sequence;
    private MixedThreatController combat;
    private Map<String,Object> lastCombatSummary=Map.of();
    private ThreatAwareFusionAgent.Stats prediction=new ThreatAwareFusionAgent.Stats();
    private MobAvoidance.Policy plannedPolicy;
    private int searches,replans,engagements,attacks,limitedSearches,searchFailures,quietAge=-1;
    public ThreatNavigationExperiment(MinecraftClient client,LocalGroundSearch.Goal goal,Consumer<Map<String,Object>> log){
        if(active!=null)throw new IllegalStateException("Threat navigation already active");
        this.client=client;world=client.world;this.goal=goal;this.log=log;saved=client.player.input;autoJump=client.options.autoJump;
        client.options.autoJump=false;client.player.input=owned;active=this;MotionDebug.begin(world,goal);
    }
    public static void pump(MinecraftClient c){ThreatNavigationExperiment a=active;if(a!=null)a.advance();}
    public static String hudStatus(){return active==null?null:"威胁寻路："+active.phase+" 重搜="+active.replans+" 迎战="+active.engagements+" 规避="+MobAvoidance.isEnabled()+(active.search==null?"":" 节点="+active.search.metrics().get("known"));}
    public String phase(){return phase;}
    public boolean done(){return phase.equals("DONE") || phase.equals("FAILED");}
    public void observe(long tick,List<MixedThreatController.Enemy> enemies){
        if(closed || tick<=observedTick)return;observedTick=tick;observed=List.copyOf(enemies);observedAge=client.player.age;
        if(combat!=null)combat.observe(tick,eligible(),true);
    }
    private List<MixedThreatController.Enemy> eligible(){
        var policy=MobAvoidance.snapshot();return observed.stream().filter(e->e.health()>0 && policy.considers(e.id(),e.attacking())).toList();
    }
    private List<MobPrediction.Enemy> enemies(){
        List<MobPrediction.Enemy> out=new ArrayList<>();
        for(var e:observed){
            Entity entity=client.world.getEntityById(e.entityId());if(e.health()<=0)continue;
            if(entity==null){out.add(new MobPrediction.Enemy(e.id(),MixedThreatController.ranged(e)?MobPrediction.Kind.ARCHER:MobPrediction.Kind.MELEE,e.x(),e.y(),e.z(),0,0,.6,1.95,.12,0,e.attacking()));continue;}
            Box b=entity.getBoundingBox();Vec3d v=entity.getVelocity();boolean ranged=MixedThreatController.ranged(e);
            // Client observations for kinematics, server snapshot only for current aggression/health.
            int draw=entity instanceof MobEntity mob && mob.isUsingItem()?mob.getItemUseTime():0;
            out.add(new MobPrediction.Enemy(e.id(),ranged?MobPrediction.Kind.ARCHER:MobPrediction.Kind.MELEE,entity.getX(),entity.getY(),entity.getZ(),v.x,v.z,b.maxX-b.minX,b.maxY-b.minY,.12,ranged?Math.max(0,20-draw):0,e.attacking()));
        }
        return List.copyOf(out);
    }
    private MobPrediction.Geometry geometry(){return new ClientThreatGeometry(client);}
    private List<MobPrediction.Enemy> nearBows(){return enemies().stream().filter(e->e.kind()==MobPrediction.Kind.ARCHER && e.bowReleaseTicks()<=6 && MobAvoidance.snapshot().considers(e.id(),e.targetingPlayer())).toList();}
    private MobPrediction.Danger futureBowDanger(){
        var state=MobPrediction.start(nearBows(),MobAvoidance.snapshot());if(state.mobs().isEmpty())return null;
        var path=neutralPath();MotionState before=MotionCoordinator.capture(client.player);var geometry=geometry();
        for(int i=1;i<Math.min(13,path.size());i++){
            Box b=path.get(i);MotionState after=new MotionState((b.minX+b.maxX)/2,b.minY,(b.minZ+b.maxZ)/2,0,0,0,false);
            var next=MobPrediction.step(state,before,after,geometry);if(next.danger()!=null)return next.danger();state=next.state();before=after;
        }
        return null;
    }
    /** Exact no-input action used when relinquishing dodge control or entering the pause. */
    private List<Box> neutralPath(){
        return FusionWorld.in(client.world,Map.of(),()->{
            var ghost=GroundAgent.forCombatPrediction(client,client.player);List<Box> out=new ArrayList<>();out.add(ghost.getBoundingBox());
            for(int i=0;i<ProjectileFusion.HORIZON;i++){
                ghost.setSprinting(false);((MotionClientAccess)(Object)ghost).fredobot$setSprintWindow(0);
                ghost.step(new MotionInput(false,false,false,false,false,false,false,client.player.yaw,client.player.pitch));out.add(ghost.getBoundingBox());
            }
            return List.copyOf(out);
        });
    }
    private void stopSprint(){client.player.setSprinting(false);client.options.keySprint.setPressed(false);((MotionClientAccess)(Object)client.player).fredobot$setSprintWindow(0);}
    private void recordInput(){
        var p=client.player;var v=p.getVelocity();
        var row=new LinkedHashMap<String,Object>();row.put("age",p.age);row.put("phase",phase);row.put("observedTick",observedTick);
        row.put("position",List.of(p.getX(),p.getY(),p.getZ()));row.put("velocity",List.of(v.x,v.y,v.z));row.put("grounded",p.isOnGround());
        row.put("input",List.of(owned.movementForward,owned.movementSideways,owned.jumping,owned.sneaking,p.isSprinting(),p.yaw,p.pitch));row.put("planIndex",sequence==null?-1:sequence.index());
        row.put("projectiles",ProjectileFusion.tracks(client).stream().map(t->{var e=t.entity();var speed=e.getVelocity();return Map.of("id",e.getUuid().toString(),"age",e.age,"position",List.of(e.getX(),e.getY(),e.getZ()),"velocity",List.of(speed.x,speed.y,speed.z));}).toList());
        recentInputs.addLast(Map.copyOf(row));while(recentInputs.size()>12)recentInputs.removeFirst();
    }
    private void advance(){
        if(closed)return;
        if(client.world!=world || client.player==null || !client.player.isAlive()){fail("WORLD_PLAYER_CHANGED");return;}
        if(!phase.equals("PLAN"))return;
        try{
            if(pause==null){
                if(client.currentScreen!=null)return;
                var live=ProjectileFusion.risk(client,neutralPath());var bow=futureBowDanger();
                if(live.hits()>0 && live.first()<=6 || bow!=null && bow.tick()<=8){
                    phase="DODGE";clearDodgeFrames=0;lastClearDodgeAge=-1;log.accept(Map.of("kind","THREAT_PREPAUSE_DEFENCE","liveHitInTicks",Double.isFinite(live.first())?live.first():-1,"bowHitInTicks",bow==null?-1:bow.tick()));return;
                }
                if(client.player.age-observedAge>5)return;
                pause=new GameMenuScreen(false);client.openScreen(pause);pausedAt=System.currentTimeMillis();return;
            }
            if(client.currentScreen!=pause){fail("OWNED_PAUSE_CLOSED");return;}
            if(!client.isPaused() || System.currentTimeMillis()-pausedAt<100)return;
            if(search!=null && plannedPolicy.revision()!=MobAvoidance.snapshot().revision()){
                search.cancel();search=null;replans++;log.accept(Map.of("kind","THREAT_SEARCH_POLICY_RESTART"));
            }
            FusionWorld.in(client.world,Map.of(),()->{
                if(search==null){
                    searchInitial=MotionCoordinator.capture(client.player);prediction=new ThreatAwareFusionAgent.Stats();plannedPolicy=MobAvoidance.snapshot();
                    var start=new ThreatAwareFusionAgent(new NativeAgent(GroundAgent.forCombatPrediction(client,client.player)),enemies(),ObservedArrowThreats.capture(client),geometry(),plannedPolicy,prediction);
                    search=new FusionSearch(start,goal,searchFailures==0?5000:10000,searchFailures==0?30000:60000).staged(2000,true,false).prefixRebasing(false);searches++;
                    log.accept(Map.of("kind","THREAT_SEARCH_START","search",searches,"policyRevision",plannedPolicy.revision(),"activeThreats",eligible().size(),"observedArrowPhases",ObservedArrowThreats.capture(client).size(),"arrowHypotheses",ObservedArrowThreats.capture(client).stream().map(a->Map.of("owner",a.owner().toString(),"sourceAge",a.sourceAge(),"position",List.of(a.flight().position().x(),a.flight().position().y(),a.flight().position().z()),"velocity",List.of(a.flight().velocity().x(),a.flight().velocity().y(),a.flight().velocity().z()))).toList(),"enabled",plannedPolicy.enabled(),"exemptions",plannedPolicy.exemptions().stream().map(Object::toString).toList(),"enemyInputs",enemies().stream().map(e->Map.of("id",e.id().toString(),"kind",e.kind().name(),"position",List.of(e.x(),e.y(),e.z()),"velocity",List.of(e.vx(),e.vz()),"speed",e.speed(),"releaseTicks",e.bowReleaseTicks(),"targeting",e.targetingPlayer())).toList(),"goal",List.of(goal.x(),goal.y(),goal.z())));
                }
                long until=System.nanoTime()+4_000_000;
                do{search.step();}while(!search.finished() && System.nanoTime()<until);
                if(System.currentTimeMillis()-previewAt>100){MotionDebug.searchFusion(search.preview(),search.explored());previewAt=System.currentTimeMillis();}
                if(!search.finished())return null;
                var result=search.result();
                if(result!=null && result.complete()){
                    List<MotionPlan.Frame> frames=new ArrayList<>();for(var leg:result.legs())if(leg.motion()!=null)frames.addAll(leg.motion().frames());
                    searchFailures=0;if(!resumeRoute(frames))return null;
                    log.accept(Map.of("kind","THREAT_ROUTE_READY","frames",frames.size(),"predictions",prediction.values(),"metrics",search.metrics()));search=null;
                }else{
                    String reason=search.reason();boolean limit=reason.contains("LIMIT");if(limit)limitedSearches++;
                    if(!limit && !reason.equals("EXHAUSTED")){releasePause();fail("SEARCH_FAILURE "+reason);return null;}
                    log.accept(Map.of("kind","THREAT_ROUTE_REJECTED","reason",reason,"limited",limit,"predictions",prediction.values(),"metrics",search.metrics()));search=null;searchFailures++;
                    if(limit && searchFailures<2)return null; // Larger attempt; a timeout alone is never proof of no detour.
                    releasePause();
                    if(!eligible().isEmpty())engage(limit?"BOUNDED_SEARCH_FAILED":"SAFE_CANDIDATES_EXHAUSTED");else fail("STATIC_ROUTE_NOT_FOUND");
                }
                return null;
            });
        }catch(RuntimeException error){fail("SEARCH_EXCEPTION "+error);}
    }
    private boolean resumeRoute(List<MotionPlan.Frame> frames){
        var current=MotionCoordinator.capture(client.player);
        if(searchInitial.positionError(current)>.15 || searchInitial.velocityError(current)>.15 || searchInitial.grounded()!=current.grounded()){
            log.accept(Map.of("kind","THREAT_PAUSED_ROOT_DIVERGED","expected",searchInitial.toString(),"actual",current.toString()));releasePause();replan("PAUSED_ROOT_DIVERGED");return false;
        }
        releasePause();
        if(frames.isEmpty()){phase="DONE";return true;}
        plan=new MotionPlan("threat-route",searchInitial,frames,.3,.25);sequence=new MotionSequence(plan);pendingAge=-1;phase="MOVE";reactionGate.accepted(client.player.age);deferredLogged=false;MotionDebug.acquire(world,plan);return true;
    }
    private void replan(String reason){
        clearDodgeFrames=0;lastClearDodgeAge=-1;replans++;phase="PLAN";search=null;sequence=null;pendingAge=-1;MotionDebug.begin(world,goal);
        log.accept(Map.of("kind","THREAT_REPLAN","reason",reason,"position",List.of(client.player.getX(),client.player.getY(),client.player.getZ())));
    }
    private MobPrediction.Danger upcoming(){
        if(sequence==null)return null;
        var state=MobPrediction.start(enemies(),MobAvoidance.snapshot());MotionState before=MotionCoordinator.capture(client.player);var geometry=geometry();
        for(int i=sequence.index();i<Math.min(plan.frames().size(),sequence.index()+12);i++){
            MotionState after=plan.frames().get(i).after();var next=MobPrediction.step(state,before,after,geometry);if(next.danger()!=null)return next.danger();state=next.state();before=after;
        }
        return null;
    }
    private void engage(String reason){
        phase="FIGHT";engagements++;sequence=null;pendingAge=-1;quietAge=-1;
        combat=new MixedThreatController(client,true,log,true);combat.observe(observedTick,eligible(),true);
        log.accept(Map.of("kind","THREAT_ENGAGE","reason",reason,"originalGoal",List.of(goal.x(),goal.y(),goal.z())));
    }
    /** Called by the scenario on fresh observations; ordinary client attack, no visibility gate. */
    public void fightTick(){
        if(combat==null || !phase.equals("FIGHT") || client.player.age-observedAge>4)return;
        if(eligible().isEmpty()){
            if(quietAge<0)quietAge=client.player.age;
            if(client.player.age-quietAge>=4){lastCombatSummary=combat.summary();combat.close();combat=null;replan("THREATS_CLEARED_RESUME_ORIGINAL_GOAL");}return;
        }
        quietAge=-1;var target=combat.attackTarget();if(target==null || client.player.getAttackCooldownProgress(.5f)<.99)return;
        Entity entity=client.world.getEntityById(target.entityId());if(entity==null)return;
        double dx=target.x()-client.player.getX(),dz=target.z()-client.player.getZ();boolean pull=MixedThreatController.ranged(target) && Math.hypot(dx,dz)>.8;
        float yaw=(float)Math.toDegrees(Math.atan2(-dx,dz))+(pull?180:0);client.player.yaw=yaw;client.player.pitch=0;
        client.getNetworkHandler().sendPacket(new PlayerMoveC2SPacket.LookOnly(yaw,0,client.player.isOnGround()));
        client.player.setSprinting(pull);client.getNetworkHandler().sendPacket(new ClientCommandC2SPacket(client.player,pull?ClientCommandC2SPacket.Mode.START_SPRINTING:ClientCommandC2SPacket.Mode.STOP_SPRINTING));
        var attack=new LinkedHashMap<String,Object>();List<String> blockers=new ArrayList<>();
        if(pull)blockers.add("SPRINT_PULL");if(client.player.isOnGround())blockers.add("ON_GROUND");if(client.player.fallDistance<=0)blockers.add("NO_FALL_DISTANCE");
        if(client.player.isTouchingWater())blockers.add("WATER");if(client.player.isClimbing())blockers.add("CLIMBING");if(client.player.hasVehicle())blockers.add("RIDING");if(client.player.hasStatusEffect(StatusEffects.BLINDNESS))blockers.add("BLINDNESS");
        attack.put("kind","THREAT_ATTACK");attack.put("target",target.id().toString());attack.put("group",target.group());attack.put("intent",pull?"REVERSE_SPRINT_KNOCKBACK":"FULL_COOLDOWN_IMMEDIATE");
        attack.put("criticalWaitPolicy","NOT_ENABLED_IN_NAVIGATION");attack.put("clientCritEligible",blockers.isEmpty());attack.put("clientCritBlockers",List.copyOf(blockers));
        attack.put("age",client.player.age);attack.put("observedTick",observedTick);attack.put("targetHealth",target.health());attack.put("cooldownBefore",client.player.getAttackCooldownProgress(.5f));
        attack.put("fallDistance",client.player.fallDistance);attack.put("onGround",client.player.isOnGround());attack.put("sprintingAtSend",client.player.isSprinting());attack.put("verticalVelocity",client.player.getVelocity().y);
        client.interactionManager.attackEntity(client.player,entity);client.player.swingHand(Hand.MAIN_HAND);combat.attackSent(target,observedTick);attacks++;
        client.player.setSprinting(false);client.getNetworkHandler().sendPacket(new ClientCommandC2SPacket(client.player,ClientCommandC2SPacket.Mode.STOP_SPRINTING));
        log.accept(Map.copyOf(attack));
    }
    private final class RouteInput extends Input {
        @Override public void tick(boolean slow){
            if(closed || done() || phase.equals("FIGHT") || client.player.age==lastInputAge)return;lastInputAge=client.player.age;
            movementForward=movementSideways=0;pressingForward=pressingBack=pressingLeft=pressingRight=jumping=sneaking=false;
            try{
            if(phase.equals("PLAN")){stopSprint();return;}
            if(client.player.age-observedAge>4){stopSprint();return;}
            if(phase.equals("DODGE")){dodge();return;}
            if(!phase.equals("MOVE"))return;
            if(pendingAge>=0){sequence.afterTick(MotionCoordinator.capture(client.player));pendingAge=-1;MotionDebug.advance(sequence.index());}
            if(sequence.phase()==MotionSequence.Phase.COMPLETE){phase="DONE";MotionDebug.finish(null);return;}
            if(!sequence.ownsControl()){replan("NATIVE_MOTION_DEVIATION");return;}
            if(plannedPolicy.revision()!=MobAvoidance.snapshot().revision()){replan("AVOIDANCE_POLICY_CHANGED");return;}
            List<MotionState> imminent=plan.frames().subList(sequence.index(),Math.min(plan.frames().size(),sequence.index()+12)).stream().map(MotionPlan.Frame::after).toList();
            if(ProjectileFusion.risk(client,ProjectileFusion.boxes(client.player.getBoundingBox(),imminent)).hits()>0){
                phase="DODGE";clearDodgeFrames=0;lastClearDodgeAge=-1;sequence=null;pendingAge=-1;log.accept(Map.of("kind","THREAT_LIVE_PROJECTILE_INTERRUPT"));dodge();return;
            }
            var danger=upcoming();var decision=reactionGate.decide(danger,client.player.age,sequence.index());
            if(danger!=null && decision!=ThreatReactionGate.Decision.CONTINUE){
                if(decision==ThreatReactionGate.Decision.ENGAGE && !eligible().isEmpty())engage("IMMINENT_"+danger.kind());else replan("FUTURE_"+danger.kind());return;
            }
            if(danger!=null && !deferredLogged){deferredLogged=true;log.accept(Map.of("kind","THREAT_PREDICTION_DEFERRED","enemy",danger.enemy().toString(),"danger",danger.kind(),"hitInTicks",danger.tick(),"planIndex",sequence.index()));}
            MotionInput frame=sequence.beforeTick(MotionCoordinator.capture(client.player));if(frame==null){replan("BEFORE_FRAME_DIVERGED");return;}
            pressingForward=frame.forward();pressingBack=frame.back();pressingLeft=frame.left();pressingRight=frame.right();jumping=frame.jump();sneaking=frame.sneak();
            movementForward=(pressingForward?1:0)-(pressingBack?1:0);movementSideways=(pressingLeft?1:0)-(pressingRight?1:0);
            if(slow){movementForward*=.3f;movementSideways*=.3f;}client.player.yaw=frame.yaw();client.player.pitch=frame.pitch();client.player.setSprinting(frame.sprint());client.options.keySprint.setPressed(frame.sprint());pendingAge=client.player.age;
            }finally{recordInput();}
        }
    }
    private void dodge(){
        stopSprint();emergency.setBowThreats(nearBows());
        boolean neutralSafe=ProjectileFusion.risk(client,neutralPath()).hits()==0 && futureBowDanger()==null;
        int age=client.player.age;
        if(neutralSafe){
            if(lastClearDodgeAge!=age){clearDodgeFrames=lastClearDodgeAge==age-1?clearDodgeFrames+1:1;lastClearDodgeAge=age;}
            if(clearDodgeFrames==1)log.accept(Map.of("kind","THREAT_HANDOFF_CHECK","age",age,"requiredSafeTicks",3));
            if(clearDodgeFrames>=3){log.accept(Map.of("kind","THREAT_HANDOFF_CONFIRMED","age",age,"safeTicks",clearDodgeFrames));replan("LIVE_PROJECTILE_DANGER_CLEARED");return;}
        }else{if(clearDodgeFrames>0)log.accept(Map.of("kind","THREAT_HANDOFF_ABORTED","age",age,"safeTicks",clearDodgeFrames));clearDodgeFrames=0;lastClearDodgeAge=-1;}
        var control=emergency.update(client,goal.x(),goal.z(),log);
        if(control==null){if(neutralSafe)return;if(!eligible().isEmpty())engage("PROJECTILE_ROLLOUT_UNSUPPORTED");else fail("PROJECTILE_ROLLOUT_UNSUPPORTED");return;}
        double yaw=Math.toRadians(client.player.yaw);
        owned.movementForward=(float)(-control.x()*Math.sin(yaw)+control.z()*Math.cos(yaw));owned.movementSideways=(float)(control.x()*Math.cos(yaw)+control.z()*Math.sin(yaw));
        owned.pressingForward=owned.movementForward>.01;owned.pressingBack=owned.movementForward<-.01;owned.pressingLeft=owned.movementSideways>.01;owned.pressingRight=owned.movementSideways<-.01;owned.jumping=control.jump();
    }
    private static final class NativeAgent implements FusionSearch.Agent {
        private final GroundAgent ghost;NativeAgent(GroundAgent ghost){this.ghost=ghost;}
        public NativeAgent copy(){return new NativeAgent(ghost.copy());}
        public MotionState state(){return MotionCoordinator.capture(ghost);}
        public boolean water(){return false;}
        public Object contextKey(){return List.of(ghost.getPose(),ghost.isSprinting(),((MotionClientAccess)(Object)ghost).fredobot$getSprintWindow(),((MotionLivingAccess)(Object)ghost).fredobot$getJumpCooldown(),ghost.input.jumping,ghost.input.sneaking);}
        public MotionState step(MotionInput input){return FusionWorld.in(ghost.world,Map.of(),()->ghost.step(input));}
        public List<? extends FusionSearch.Interaction> interactions(){return List.of();}
        public FusionSearch.Agent apply(FusionSearch.Interaction edit){throw new IllegalArgumentException("THREAT_TEST_EDITS_DISABLED");}
    }
    private void releasePause(){if(pause!=null && client.currentScreen==pause)client.openScreen(null);pause=null;}
    private void fail(String reason){failure=reason;phase="FAILED";releasePause();log.accept(Map.of("kind","THREAT_NAVIGATION_FAILED","reason",reason));}
    public Map<String,Object> damageDump(){
        var p=client.player;Box b=p.getBoundingBox();Vec3d v=p.getVelocity();
        Map<String,Object> dump=new LinkedHashMap<>(Map.of("phase",phase,"position",List.of(p.getX(),p.getY(),p.getZ()),"velocity",List.of(v.x,v.y,v.z),"look",List.of(p.yaw,p.pitch),"box",List.of(b.minX,b.minY,b.minZ,b.maxX,b.maxY,b.maxZ),"planIndex",sequence==null?-1:sequence.index(),"goal",List.of(goal.x(),goal.y(),goal.z()),"policy",Map.of("revision",MobAvoidance.snapshot().revision(),"enabled",MobAvoidance.isEnabled(),"exemptions",MobAvoidance.snapshot().exemptions().stream().map(Object::toString).toList()),"enemies",enemies().stream().map(e->Map.of("id",e.id().toString(),"position",List.of(e.x(),e.y(),e.z()),"releaseTicks",e.bowReleaseTicks(),"targeting",e.targetingPlayer())).toList(),"projectiles",ProjectileFusion.visible(client).stream().map(t->Map.of("id",t.track().entity().getUuid().toString(),"danger",t.dangerous(),"hitInTicks",Double.isFinite(t.hitTick())?t.hitTick():-1)).toList()));dump.put("recentInputs",List.copyOf(recentInputs));dump.put("handoffSafeTicks",clearDodgeFrames);dump.put("combat",combat==null?lastCombatSummary:combat.summary());return dump;
    }
    public Map<String,Object> summary(){return Map.of("phase",phase,"failure",failure,"searches",searches,"replans",replans,"engagements",engagements,"attacks",attacks,"limitedSearches",limitedSearches,"predictions",prediction.values(),"combat",combat==null?lastCombatSummary:combat.summary());}
    @Override public void close(){if(closed)return;closed=true;releasePause();if(combat!=null)combat.close();if(client.player!=null && client.player.input==owned){client.player.setSprinting(false);client.options.keySprint.setPressed(false);client.player.input=saved;}client.options.autoJump=autoJump;if(active==this)active=null;MotionDebug.finish(null);}
}
