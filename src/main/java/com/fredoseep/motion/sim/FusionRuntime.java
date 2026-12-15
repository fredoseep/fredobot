package com.fredoseep.motion.sim;

import com.fredoseep.algorithm.planning.TerrainReadiness;
import com.fredoseep.Test;
import com.fredoseep.combat.MobAvoidance;
import com.fredoseep.combat.MobPrediction;
import com.fredoseep.combat.ClientThreatGeometry;
import com.fredoseep.combat.ObservedArrowThreats;
import com.fredoseep.combat.ProjectileFusion;
import com.fredoseep.combat.RouteBodyPolicy;
import com.fredoseep.combat.RouteArrowSample;
import com.fredoseep.combat.RouteMeleeObservation;
import com.fredoseep.combat.ThreatAwareFusionAgent;
import net.minecraft.entity.projectile.PersistentProjectileEntity;
import com.fredoseep.motion.RouteBlockerGeometry;
import com.fredoseep.preflight.EarlyResetPreflight;
import com.fredoseep.testing.CreativeWorldTestRunner;
import com.fredoseep.testing.FusionArrowTimingProbe;
import com.fredoseep.excutor.BotEngine;
import com.fredoseep.logging.GlobalStateLogger;
import com.fredoseep.motion.FusionSearch;
import com.fredoseep.motion.FusionBudget;
import com.fredoseep.motion.FusionSearchHud;
import com.fredoseep.motion.GroundRouteSearch;
import com.fredoseep.motion.LocalGroundSearch;
import com.fredoseep.motion.MotionCoordinator;
import com.fredoseep.motion.MotionPlan;
import com.fredoseep.motion.MotionSequence;
import com.fredoseep.motion.PlannedInput;
import com.fredoseep.motion.MotionState;
import com.fredoseep.motion.MotionDebug;
import java.util.ArrayList;
import com.fredoseep.utils.player.InventoryHelper;
import com.fredoseep.utils.player.WorkbenchApproach;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.entity.mob.HostileEntity;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.GameMenuScreen;
import net.minecraft.client.input.Input;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.text.LiteralText;
import net.minecraft.util.Hand;
import net.minecraft.tag.FluidTags;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RayTraceContext;

/** Default land/water/edit planning with verified checkpoints on search-budget exhaustion. */
public final class FusionRuntime {
    private static boolean enabled=true;
    private static final int MAX_CONTINUATIONS=16,MAX_ENTITY_REPLANS=2;
    private static final int MAX_ARROW_REPLANS_PER_ARROW=2,MAX_ARROW_REPLANS_PER_ROUTE=6;
    public enum BlockerDecision{CONTINUE,WAIT,REPLAN,STOP}
    private static final long MAX_JOB_MILLIS=30*60_000L;
    private static final long FALLING_WAIT_MILLIS=3000,FALLING_STABLE_MILLIS=250;
    private static Job job;
    private static final Logger LOGGER=LogManager.getLogger("FredoBotFusion");
    private record Monitor(long started,long updated,Thread owner,String phase,String goal,Map<String,Object> metrics,FusionSearch search) {}
    private static volatile Monitor monitor;
    private static long lastStaleWarning;
    static {
        Executors.newSingleThreadScheduledExecutor(r->{Thread t=new Thread(r,"fredobot-fusion-status");t.setDaemon(true);return t;})
                .scheduleAtFixedRate(FusionRuntime::heartbeat,2,2,TimeUnit.SECONDS);
    }
    private static final class Job {
        final boolean shortLogTask;
        final ClientWorld world;final ClientPlayerEntity player;final LocalGroundSearch.Goal goal;
        final Set<BlockPos> blacklist;final BooleanSupplier current;final Consumer<RuntimeGroundMotion.Outcome> callback;
        final long started=System.currentTimeMillis();TerrainReadiness terrain;
        FusionBudget budget;long segmentStarted=started;double segmentStartDistance,segmentStartY,pitExitRim;
        int continuations,lastSearchStage=1;boolean partial,pitExit;MotionState endpoint;
        GameMenuScreen pause;long pauseTime,lastLog;FusionSearch search;List<FusionSearch.Leg> legs;
        int index,editStart=-1,lastEditAge=-1,totalFrames;MotionPlan authorized;
        Input saved;PlannedInput editInput;boolean motionPending;String phase="WAITING_TERRAIN";
        long lastPreview,lastWatchPublication;String summary="";
        long fallingSince,fallingClearSince;String fallingDetail="";
        UUID observedBlocker,avoidBlocker;
        int blockedTicks,stableBlockedTicks,entityReplans,unbrokenWait,resumeFrame=-1;
        boolean brakeOverlap, pendingArrowReplan, avoidObservedArrows, arrowSearch;
        int arrowReplans, softContactAge=Integer.MIN_VALUE, softReplans;
        RouteArrowSample arrowTrigger;
        CompletableFuture<ObservedArrowThreats.PausedArrows> pausedArrows;
        long arrowSnapshotDeadline;
        final Map<UUID,Integer> replansByArrow=new HashMap<>();
        Map<UUID,List<RouteArrowSample>> arrowCoverage=Map.of();
        final Set<UUID> loggedCoveredArrows=new HashSet<>();
        UUID softContactWitness;
        final RouteMeleeObservation melee=new RouteMeleeObservation();
        boolean avoidMelee, pendingMeleeReplan, meleeSearch;
        int meleeReplans, meleeAirWait;
        long meleeSnapshotWait;
        ThreatAwareFusionAgent.Stats threatStats;
        List<MobPrediction.Enemy> meleeThreats=List.of(), meleeReplanSnapshot=List.of();
        Job(MinecraftClient c,LocalGroundSearch.Goal g,Set<GroundRouteSearch.Cell> forbidden,BooleanSupplier current,Consumer<RuntimeGroundMotion.Outcome> callback,boolean shortLogTask){
            this.shortLogTask=shortLogTask;world=c.world;player=c.player;goal=g;this.current=current;this.callback=callback;
            segmentStartDistance=distance(player,g);segmentStartY=player.getY();
            budget=FusionBudget.forDistance(Math.sqrt(Math.pow(g.x()-player.getX(),2)+Math.pow(g.y()-player.getY(),2)
                    +Math.pow(g.z()-player.getZ(),2)),Runtime.getRuntime().maxMemory());
            blacklist=forbidden.stream().map(p->new BlockPos(p.x(),p.y(),p.z())).collect(Collectors.toUnmodifiableSet());
            terrain=new TerrainReadiness(player.getBlockPos().getX(),player.getBlockPos().getZ(),(int)Math.floor(g.x()),(int)Math.floor(g.z()),
                    4,started,30_000,500);
        }
    }
    private FusionRuntime(){}
    public static boolean enabled(){return enabled;}
    public static boolean ownsTask(){return job!=null;}
    private static boolean testOwns(MinecraftClient c,LocalGroundSearch.Goal goal){
        return CreativeWorldTestRunner.ownsProductionFusion(c.world,goal.x(),goal.y(),goal.z());
    }
    public static boolean authorizesWorldTest(MotionPlan plan){
        Job j=job;
        return authorizes(plan) && j!=null && testOwns(MinecraftClient.getInstance(),j.goal);
    }
    public static boolean authorizes(MotionPlan plan){return job!=null && job.authorized==plan && job.current.getAsBoolean();}
    public static String hudStatus(){return job==null?null:"Fusion："+job.phase+" 接续="+job.continuations+job.summary+(job.legs==null?"":" "+job.index+"/"+job.legs.size());}
    /** Render only immutable published counters; hide optimization labels once execution starts. */
    public static List<String> searchHudLines(){
        if(FusionBoatRuntime.ownsTask())return FusionBoatRuntime.searchHudLines();
        Job j=job;Monitor view=monitor;
        if(j==null || j.legs!=null || view==null)return List.of();
        List<String> lines=new ArrayList<>(FusionSearchHud.lines(view.metrics(),j.shortLogTask));
        if(view.metrics().get("prefix_attempts") instanceof Number n && n.intValue()>0)
            lines.add("清零重搜："+view.metrics().get("prefix_rebases")+" 轮；"+view.metrics().get("prefix_decision"));
        return List.copyOf(lines);
    }
    public static boolean command(String text){
        if(!text.equals("#fredomotion fusion") && !text.startsWith("#fredomotion fusion "))return false;
        String mode=text.substring("#fredomotion fusion".length()).trim();MinecraftClient c=MinecraftClient.getInstance();
        if(mode.equals("on") || mode.equals("off")){
            enabled=mode.equals("on");if(!enabled && job!=null)MotionCoordinator.cancel("FUSION_DISABLED");
        }
        if(c.player!=null)c.player.sendMessage(new LiteralText("[Motion] Fusion="+enabled+"；#fredomotion fusion on|off|status"),false);
        return true;
    }
    public static boolean begin(LocalGroundSearch.Goal goal,Set<GroundRouteSearch.Cell> blacklist,BooleanSupplier current,
                                Consumer<RuntimeGroundMotion.Outcome> callback){
        return begin(goal,blacklist,current,callback,false);
    }
    public static boolean begin(LocalGroundSearch.Goal goal,Set<GroundRouteSearch.Cell> blacklist,BooleanSupplier current,
                                Consumer<RuntimeGroundMotion.Outcome> callback,boolean shortLogTask){
        MinecraftClient c=MinecraftClient.getInstance();
        if(!enabled || !RuntimeGroundMotion.enabled() || job!=null || RuntimeGroundMotion.ownsTask() || MotionCoordinator.ownsControl() || c.world==null || c.player==null || c.getServer()==null
                || c.currentScreen!=null || !c.isOnThread() || !current.getAsBoolean()
                || !allowsRouteOwner(c,goal) || GroundMotionExperiments.pending() || EarlyResetPreflight.blocking(c)
                || Test.currentMission!=Test.CurrentTestingMission.IDLE)return false;
        try{FusionSafety.start(c.player);FusionSafety.goal(c.player,goal);}
        catch(FusionSafety.TransientCollision falling){/* The retained job settles this before pausing or simulating. */}
        catch(IllegalArgumentException unsupported){return false;}
        job=new Job(c,goal,blacklist,current,callback,shortLogTask);MotionDebug.begin(c.world,goal);log("fusion_started",job,Map.of("max_known",job.budget.maxKnown(),
                "search_budget_ms",job.budget.searchMillis(),"job_budget_ms",job.budget.jobMillis()));return true;
    }
    private static boolean allowsRouteOwner(MinecraftClient c,LocalGroundSearch.Goal goal){
        return CreativeWorldTestRunner.isActive()?testOwns(c,goal):BotEngine.getInstance().isRunning();
    }
    public static void watchdog(MinecraftClient c){
        Job j=job;if(j==null)return;
        if(!enabled || !RuntimeGroundMotion.enabled() || c.world!=j.world || c.player!=j.player || !j.player.isAlive() || !j.current.getAsBoolean()
                || !allowsRouteOwner(c,j.goal) || EarlyResetPreflight.blocking(c)
                || Test.currentMission!=Test.CurrentTestingMission.IDLE){
            MotionCoordinator.cancel("FUSION_OWNER_CHANGED");return;
        }
        if(System.currentTimeMillis()-j.started>MAX_JOB_MILLIS || System.currentTimeMillis()-j.segmentStarted>j.budget.jobMillis()){
            finish(j,RuntimeGroundMotion.Status.FAILED,"FUSION_JOB_TIMEOUT");return;
        }
        if(System.currentTimeMillis()-j.lastWatchPublication>=1000){publish(j);j.lastWatchPublication=System.currentTimeMillis();}
        if(j.legs!=null && !j.motionPending){
            if(c.isPaused() || c.currentScreen!=null)return;
            if(j.index>=j.legs.size()){
                if(j.partial)continueFromCheckpoint(c,j);else finish(j,RuntimeGroundMotion.Status.COMPLETE,"COMPLETE");return;
            }
            FusionSearch.Leg leg=j.legs.get(j.index);
            if(leg.interaction()!=null)interaction(c,j,(FusionAgent.Edit)leg.interaction());
            else submit(c,j);
        }
    }
    public static void pump(MinecraftClient c){
        WorkbenchApproach.pump(c);
        Job j=job;if(j==null || j.legs!=null)return;
        try{
            if(j.pause==null && c.currentScreen!=null){cancel("FUSION_SCREEN_CHANGED");return;}
            if(j.pause!=null && c.currentScreen!=j.pause){cancel("FUSION_PAUSE_CLOSED");return;}
            if(j.search==null && !settledStart(c,j))return;
            var check=j.terrain.check(System.currentTimeMillis(),(x,z)->j.world.getChunkManager().isChunkLoaded(x,z));
            if(check.timedOut){finish(j,RuntimeGroundMotion.Status.FAILED,"TERRAIN_TIMEOUT");return;}
            if(!check.ready)return;
            if(j.pause==null){
                if(MobAvoidance.isEnabled()){
                    j.meleeThreats=sampleMelee(c,j);
                    if(j.melee.waitingForFirstSample(c)){
                        long now=System.nanoTime();
                        if(j.meleeSnapshotWait==0)j.meleeSnapshotWait=now;
                        if(now-j.meleeSnapshotWait<200_000_000)return;
                        log("fusion_melee_snapshot_timeout",j,Map.of("wait_ms",200));
                    }
                }
                double dx=j.goal.x()-j.player.getX(),dz=j.goal.z()-j.player.getZ();
                j.player.yaw=(float)Math.toDegrees(Math.atan2(-dx,dz));
                j.player.pitch=(float)-Math.toDegrees(Math.atan2(j.goal.y()-j.player.getEyeY(),Math.hypot(dx,dz)));
                j.pause=new GameMenuScreen(false);j.phase="PAUSING";c.openScreen(j.pause);return;
            }
            if(c.currentScreen!=j.pause){cancel("FUSION_PAUSE_CLOSED");return;}
            if(!c.isPaused())return;
            if(j.pauseTime==0){j.pauseTime=System.currentTimeMillis();return;}
            if(System.currentTimeMillis()-j.pauseTime<150)return;
            if(j.search==null){
                ObservedArrowThreats.PausedArrows confirmed=null;
                if(j.avoidObservedArrows){
                    if(j.pausedArrows==null){
                        boolean omitSnapshot=CreativeWorldTestRunner.omitProductionFusionArrowSnapshot(
                                j.world,j.goal.x(),j.goal.y(),j.goal.z());
                        j.pausedArrows=omitSnapshot?CompletableFuture.completedFuture(null)
                                :ObservedArrowThreats.requestPausedArrows(c,j.arrowTrigger);
                        j.arrowSnapshotDeadline=System.nanoTime()+150_000_000L;
                    }
                    if(!j.pausedArrows.isDone() && System.nanoTime()<j.arrowSnapshotDeadline)return;
                    if(j.pausedArrows.isDone() && !j.pausedArrows.isCompletedExceptionally())
                        confirmed=j.pausedArrows.getNow(null);
                }
                HostileEntity avoid=observedEntity(j);
                UUID modeled=avoid==null?null:avoid.getUuid();
                FusionSafety.start(j.player,modeled);FusionSafety.goal(j.player,j.goal,modeled);
                j.phase="PREPARING_SIMULATOR";publish(j);
                // Admission can precede a falling-block wait: anchor execution progress to
                // the actual paused simulation root, not the earlier request position.
                j.segmentStartY=j.player.getY();j.segmentStartDistance=distance(j.player,j.goal);
                j.lastSearchStage=1;
                int first=j.budget.initialKnown(j.segmentStartDistance);
                FusionSearch.Agent searchAgent=new FusionAgent(c,j.blacklist,modeled,avoid==null?null:avoid.getBoundingBox());
                boolean observeArrows=j.avoidObservedArrows;
                var routeArrows=observeArrows?ObservedArrowThreats.captureForRoute(c,j.arrowTrigger,confirmed):null;
                var arrows=routeArrows==null?List.<MobPrediction.Shot>of():routeArrows.shots();
                j.arrowCoverage=routeArrows==null?Map.of():routeArrows.phases();
                j.loggedCoveredArrows.clear();
                j.arrowTrigger=null;
                String arrowSnapshot=confirmed!=null?"CAPTURED"
                        :j.pausedArrows!=null && !j.pausedArrows.isDone()?"TIMEOUT":"UNCONFIRMED";
                j.pausedArrows=null;
                j.avoidObservedArrows=false;
                j.arrowSearch=!arrows.isEmpty();
                if(observeArrows && testOwns(c,j.goal))FusionArrowTimingProbe.searchRoot(j.player,j.arrowReplans,arrows);
                var sampledMelee=sampleMelee(c,j);
                var melee=j.avoidMelee && !j.melee.hasFreshSample(c) && MobAvoidance.isEnabled()
                        ?j.meleeReplanSnapshot.stream().filter(e->MobAvoidance.snapshot().considers(e.id(),e.targetingPlayer())).toList()
                        :sampledMelee;
                j.avoidMelee=false;
                j.meleeReplanSnapshot=List.of();
                j.meleeSearch=!melee.isEmpty();
                j.threatStats=j.arrowSearch || j.meleeSearch?new ThreatAwareFusionAgent.Stats():null;
                if(j.arrowSearch || j.meleeSearch){
                    searchAgent=new ThreatAwareFusionAgent(searchAgent,melee,arrows,new ClientThreatGeometry(c),
                            MobAvoidance.snapshot(),j.threatStats);
                }
                if(routeArrows!=null)log("fusion_projectile_plan",j,Map.of("phases",arrows.size(),
                        "sources",arrows.stream().map(a->a.owner().toString()).distinct().toList(),
                        "entities",routeArrows.phases().keySet().stream().map(UUID::toString).sorted().toList(),
                        "carried",routeArrows.carried().stream().map(UUID::toString).toList(),
                        "alternate_trajectory",routeArrows.alternate().stream().map(UUID::toString).toList(),
                        "server_aligned",routeArrows.serverAligned().stream().map(UUID::toString).toList(),
                        "server_snapshot",arrowSnapshot,
                        "root_grounded",j.player.isOnGround(),"root_velocity",j.player.getVelocity().toString()));
                if(j.meleeSearch)log("fusion_melee_plan",j,Map.of("enemies",melee.stream().map(e->e.id().toString()).toList()));
                j.search=new FusionSearch(searchAgent,j.goal,j.budget.searchMillis(),j.shortLogTask?first:j.budget.maxKnown())
                        .staged(first,!j.shortLogTask,!j.shortLogTask && !j.arrowSearch && !j.meleeSearch);
                log("fusion_search_limits",j,Map.of("distance",j.segmentStartDistance,"states_per_block",FusionBudget.INITIAL_STATES_PER_BLOCK,
                        "first_limit",first,"hard_limit",j.shortLogTask?first:j.budget.maxKnown(),"short_log_task",j.shortLogTask));
                j.phase="SEARCHING";publish(j);
            }
            long deadline=System.nanoTime()+3_000_000;
            do{j.search.step();}while(!j.search.finished() && System.nanoTime()<deadline);
            int stage=j.search.stage();
            if(stage!=j.lastSearchStage){j.lastSearchStage=stage;log("fusion_search_limit_increased",j,j.search.metrics());}
            if(System.currentTimeMillis()-j.lastPreview>=250 || j.search.finished()){
                MotionDebug.searchFusion(j.search.preview(),j.search.explored());
                publish(j);j.lastPreview=System.currentTimeMillis();
            }
            if(System.currentTimeMillis()-j.lastLog>=2000){log("fusion_progress",j,j.search.metrics());j.lastLog=System.currentTimeMillis();}
            if(!j.search.finished())return;
            log("fusion_search_done",j,j.search.metrics());
            if(j.meleeSearch)log("fusion_melee_plan_result",j,Map.of(
                    "melee_rejected",j.threatStats.meleeRejected,"complete",j.search.result()!=null && j.search.result().complete()));
            if(j.arrowSearch)log("fusion_projectile_plan_result",j,Map.of(
                    "projectile_rejected",j.threatStats.rangedRejected,"takeoff_penalties",j.threatStats.takeoffPenalties,
                    "complete",j.search.result()!=null && j.search.result().complete()));
            if(j.search.result()==null){
                finish(j,RuntimeGroundMotion.Status.FAILED,
                        (j.meleeSearch?"FUSION_ENTITY_MELEE_ROUTE_UNAVAILABLE: "
                                :j.arrowSearch?"FUSION_ENTITY_PROJECTILE_ROUTE_UNAVAILABLE: ":"")+j.search.reason());return;
            }
            j.partial=!j.search.result().complete();j.endpoint=j.search.result().endpoint();
            j.pitExit=j.search.result().pitExit();j.pitExitRim=j.pitExit?((Number)j.search.metrics().get("escape_height")).doubleValue():Double.NaN;
            j.legs=join(j.search.result().legs());j.phase=j.partial?"EXECUTING_CHECKPOINT":"EXECUTING";
            log("fusion_route_ready",j,Map.of("complete",!j.partial,"endpoint",j.endpoint.toString(),"cost_ticks",j.search.result().cost(),"legs",j.legs.size(),
                    "checkpoint_kind",j.partial?(j.pitExit?"PIT_EXIT":"PROGRESS"):"FINAL_GOAL","actions",j.legs.stream().map(l->l.motion()==null?l.interaction().kind()+" "+((FusionAgent.Edit)l.interaction()).pos().toShortString():"MOTION "+l.motion().frames().size()).toList()));
            if(j.arrowSearch && testOwns(c,j.goal))FusionArrowTimingProbe.beforeResume(j.player,j.arrowReplans);
            c.openScreen(null);
            if(!j.legs.isEmpty() && j.legs.get(0).motion()!=null)submit(c,j);
        }catch(RuntimeException failure){finish(j,RuntimeGroundMotion.Status.FAILED,"FUSION_ERROR: "+failure);}
    }
    private static HostileEntity observedEntity(Job j){
        if(j.avoidBlocker==null)return null;
        var policy=MobAvoidance.snapshot();
        if(!policy.enabled() || policy.exemptions().contains(j.avoidBlocker))return null;
        return j.world.getEntities(HostileEntity.class,j.player.getBoundingBox().expand(5),
                m->m.isAlive() && !RouteBodyPolicy.softContact(m) && j.avoidBlocker.equals(m.getUuid())).stream().findFirst().orElse(null);
    }

    /** Wait only for actual transient falling-block entities, never ignore them in a simulated route. */
    private static boolean settledStart(MinecraftClient c,Job j){
        long now=System.currentTimeMillis();
        HostileEntity avoid=observedEntity(j);
        UUID modeled=avoid==null?null:avoid.getUuid();
        try{FusionSafety.start(j.player,modeled);FusionSafety.goal(j.player,j.goal,modeled);}
        catch(FusionSafety.TransientCollision falling){
            if(j.fallingSince==0){
                j.fallingSince=now;j.fallingDetail=falling.getMessage();j.phase="WAITING_FALLING_BLOCK";
                log("fusion_wait_falling_block",j,Map.of("reason",j.fallingDetail,"timeout_ms",FALLING_WAIT_MILLIS));
            }
            j.fallingClearSince=0;
            if(j.pause!=null && c.currentScreen==j.pause){c.openScreen(null);j.pause=null;j.pauseTime=0;}
            if(now-j.fallingSince>=FALLING_WAIT_MILLIS)finish(j,RuntimeGroundMotion.Status.FAILED,"FALLING_BLOCK_SETTLE_TIMEOUT: "+j.fallingDetail);
            return false;
        }
        if(j.fallingSince!=0){
            if(j.fallingClearSince==0)j.fallingClearSince=now;
            if(now-j.fallingClearSince<FALLING_STABLE_MILLIS)return false;
            log("fusion_falling_block_settled",j,Map.of("waited_ms",now-j.fallingSince));
            j.fallingSince=0;j.fallingClearSince=0;j.fallingDetail="";j.phase="WAITING_TERRAIN";
        }
        return true;
    }
    private static double distance(ClientPlayerEntity p,LocalGroundSearch.Goal g){
        return Math.sqrt(Math.pow(g.x()-p.getX(),2)+Math.pow(g.y()-p.getY(),2)+Math.pow(g.z()-p.getZ(),2));
    }
    /** Retain the same task/final goal. No callback or business-stage completion at a checkpoint. */
    private static void continueFromCheckpoint(MinecraftClient c,Job j){
        double remaining=distance(j.player,j.goal),progress=j.segmentStartDistance-remaining;
        if(j.continuations>=MAX_CONTINUATIONS){finish(j,RuntimeGroundMotion.Status.FAILED,"CHECKPOINT_SEGMENT_LIMIT");return;}
        if(j.endpoint==null || MotionCoordinator.capture(j.player).positionError(j.endpoint)>.25
                || !FusionSafety.checkpoint(j.player)
                || (j.pitExit?!FusionSafety.pitExit(j.player,j.segmentStartY,j.pitExitRim):progress<2.5)){
            finish(j,RuntimeGroundMotion.Status.FAILED,"CHECKPOINT_UNSAFE_OR_NO_PROGRESS");return;
        }
        log("fusion_checkpoint_reached",j,Map.of("progress_blocks",progress,"remaining_blocks",remaining,
                "checkpoint_kind",j.pitExit?"PIT_EXIT":"PROGRESS","height_gain",j.player.getY()-j.segmentStartY));
        j.continuations++;
        restartFromCurrent(c,j,"fusion_continuation_started");
    }

    private static void restartFromCurrent(MinecraftClient c,Job j,String event){
        restartFromCurrent(c,j,event,Map.of());
    }
    private static void restartFromCurrent(MinecraftClient c,Job j,String event,Map<String,?> detail){
        double remaining=distance(j.player,j.goal);
        restore(j);j.segmentStartDistance=remaining;j.segmentStartY=j.player.getY();j.segmentStarted=System.currentTimeMillis();
        j.budget=FusionBudget.forDistance(remaining,Runtime.getRuntime().maxMemory());
        j.terrain=new TerrainReadiness(j.player.getBlockPos().getX(),j.player.getBlockPos().getZ(),
                (int)Math.floor(j.goal.x()),(int)Math.floor(j.goal.z()),4,j.segmentStarted,30_000,500);
        j.search=null;j.legs=null;j.index=0;j.authorized=null;j.motionPending=false;j.partial=false;j.pitExit=false;j.endpoint=null;
        j.editStart=-1;j.lastEditAge=-1;j.pauseTime=0;j.lastLog=0;j.lastPreview=0;j.summary="";j.phase="WAITING_TERRAIN";
        // Request pause immediately; build the simulator from the actual paused state,
        // including the retained velocity and ground flag if interrupted midair.
        double dx=j.goal.x()-j.player.getX(),dz=j.goal.z()-j.player.getZ();
        j.player.yaw=(float)Math.toDegrees(Math.atan2(-dx,dz));
        j.player.pitch=(float)-Math.toDegrees(Math.atan2(j.goal.y()-j.player.getEyeY(),Math.hypot(dx,dz)));
        j.pause=new GameMenuScreen(false);c.openScreen(j.pause);MotionDebug.begin(j.world,j.goal);
        Map<String,Object> data=new HashMap<>(detail);
        data.put("remaining_blocks",remaining);
        data.put("max_known",j.budget.maxKnown());
        data.put("search_budget_ms",j.budget.searchMillis());
        log(event,j,data);
    }
    /** Merge rollouts: no stop/re-aim/handoff at internal search boundaries. */
    private static List<FusionSearch.Leg> join(List<FusionSearch.Leg> legs){
        var result=new ArrayList<FusionSearch.Leg>();var frames=new ArrayList<MotionPlan.Frame>();
        MotionState initial=null;
        for(FusionSearch.Leg leg:legs){
            if(leg.motion()!=null){
                if(initial==null)initial=leg.motion().initial();
                frames.addAll(leg.motion().frames());
            }else{
                if(!frames.isEmpty()){result.add(new FusionSearch.Leg(new MotionPlan("fusion-run",initial,frames,.2,.15),null));frames.clear();initial=null;}
                result.add(leg);
            }
        }
        if(!frames.isEmpty())result.add(new FusionSearch.Leg(new MotionPlan("fusion-run",initial,frames,.2,.15),null));
        return List.copyOf(result);
    }
    /** Trace only the first motion leg of a fixture's projectile replan. */
    public static void traceArrowTiming(ClientPlayerEntity player,MotionPlan plan,int frame,boolean after){
        Job j=job;
        if(j!=null && j.player==player && j.authorized==plan && j.index==0 && j.arrowSearch)
            FusionArrowTimingProbe.playerFrame(player,plan,frame,after);
    }

    /** Called before the coordinator consumes an input frame. WAIT does not advance the sequence. */
    public static BlockerDecision guardMovement(MinecraftClient c,MotionPlan plan,int index){
        Job j=job;
        if(j==null || j.authorized!=plan || c.player!=j.player || c.world!=j.world
                || c.getServer()==null || c.getServer().isRemote())return BlockerDecision.CONTINUE;
        var player=j.player;
        var policy=MobAvoidance.snapshot();
        HostileEntity hit=null;
        var body=player.getBoundingBox();
        var brake=RouteBlockerGeometry.brakingTail(player.getVelocity());
        boolean grounded=player.isOnGround();
        boolean dryMovement=!player.isTouchingWater() && !player.isClimbing()
                && !player.isFallFlying() && !player.hasVehicle();
        if(dryMovement){
            observeSoftContact(j,body,plan,index);
            var arrowDanger=approachingProjectile(c,j,plan,index,body);
            if(arrowDanger!=null){
                j.pendingArrowReplan=true;
                j.arrowTrigger=arrowDanger.sample();
                log("fusion_projectile_threat",j,Map.of("entity",arrowDanger.sample().id().toString(),
                        "impact_in_ticks",arrowDanger.tick(),"frame",index,"arrow_pos",arrowDanger.sample().position().toString(),
                        "arrow_velocity",arrowDanger.sample().velocity().toString(),"arrow_age",arrowDanger.sample().arrowAge(),
                        "player_age",arrowDanger.sample().playerAge(),"grounded",grounded));
                // The detached player can simulate from a falling/rising state.
                // Unlike a melee blocker, waiting for landing may miss the shot entirely.
                return BlockerDecision.REPLAN;
            }
            if(policy.enabled()){
                j.meleeThreats=sampleMelee(c,j);
                if(j.pendingMeleeReplan){
                    if(grounded)return BlockerDecision.REPLAN;
                    return ++j.meleeAirWait>=32?BlockerDecision.STOP:BlockerDecision.WAIT;
                }
                if(!j.meleeThreats.isEmpty()){
                    var danger=approachingMelee(c,plan,index,j.meleeThreats,policy);
                    if(danger!=null){
                        j.pendingMeleeReplan=true;
                        j.meleeAirWait=0;
                        j.meleeReplanSnapshot=j.meleeThreats;
                        var enemy=j.meleeThreats.stream().filter(e->e.id().equals(danger.enemy())).findFirst().orElseThrow();
                        log("fusion_melee_threat",j,Map.of("entity",enemy.id().toString(),"tick",danger.tick(),
                                "reach",Math.sqrt(enemy.meleeReachSquared()),"cooldown",enemy.meleeCooldown(),"grounded",grounded));
                        return grounded?BlockerDecision.REPLAN:BlockerDecision.WAIT;
                    }
                }
            }else{
                j.meleeThreats=List.of();
                j.avoidMelee=false;
                j.pendingMeleeReplan=false;
            }
        }else{
            j.pendingMeleeReplan=false;
        }
        if(dryMovement && policy.enabled()){
            var nearby=j.world.getEntities(HostileEntity.class,body.expand(8,4,8),
                    mob->mob.isAlive() && !RouteBodyPolicy.softContact(mob) && !policy.exemptions().contains(mob.getUuid()));
            MotionState root=index==0?plan.initial():plan.frames().get(index-1).after();
            Vec3d from=Vec3d.ZERO;
            boolean first=true;
            double closest=Double.POSITIVE_INFINITY;
            int horizon=RouteBlockerGeometry.lookaheadEnd(plan,index,grounded);
            for(int i=index;i<horizon;i++){
                var frame=plan.frames().get(i);
                Vec3d to=new Vec3d(frame.after().x()-root.x(),frame.after().y()-root.y(),frame.after().z()-root.z());
                Vec3d step=to.subtract(from);
                Box at=body.offset(from.x,from.y,from.z);
                for(var mob:nearby){
                    Box obstacle=mob.getBoundingBox();
                    // An already-overlapping witness stays active even if inertia
                    // takes the player past the mob's center during braking.
                    boolean overlap=first && body.intersects(obstacle);
                    if(overlap && j.observedBlocker==null && mob.getUuid().equals(j.avoidBlocker)
                            && RouteBlockerGeometry.permits(body,step,obstacle,obstacle))continue;
                    var rel=obstacle.getCenter().subtract(at.getCenter());
                    var buffer=obstacle.expand(.12,0,.12);
                    // While coasting through a jump the frozen frame no longer describes
                    // the actual landing position. Keep the same witness until landing.
                    boolean airborneHold=first && !grounded && mob.getUuid().equals(j.observedBlocker);
                    boolean inertia=first && grounded && rel.x*brake.x+rel.z*brake.z>1e-9
                            && RouteBlockerGeometry.intersects(body,brake,buffer);
                    boolean onRoute=rel.x*step.x+rel.z*step.z>1e-9
                            && RouteBlockerGeometry.intersects(at,step,buffer);
                    if(!overlap && !airborneHold && !inertia && !onRoute)continue;
                    double range=rel.x*rel.x+rel.z*rel.z;
                    if(range<closest){closest=range;hit=mob;}
                }
                if(hit!=null)break;
                first=false;
                from=to;
            }
        }
        if(hit==null){
            if(dryMovement && policy.enabled() && !grounded && j.observedBlocker!=null)
                return ++j.unbrokenWait>=32?BlockerDecision.STOP:BlockerDecision.WAIT;
            if(j.resumeFrame!=index)j.resumeFrame=-1;
            j.unbrokenWait=0;
            if(j.observedBlocker!=null){
                log("fusion_entity_clear",j,Map.of("entity",j.observedBlocker.toString(),"wait_ticks",j.blockedTicks));
                j.observedBlocker=null;j.blockedTicks=0;j.stableBlockedTicks=0;j.resumeFrame=index;
            }
            return BlockerDecision.CONTINUE;
        }
        UUID id=hit.getUuid();
        if(!id.equals(j.observedBlocker)){
            j.observedBlocker=id;j.blockedTicks=0;j.stableBlockedTicks=0;j.resumeFrame=-1;j.brakeOverlap=false;
            log("fusion_entity_wait",j,Map.of("entity",id.toString(),"at",hit.getPos().toString(),"frame",index,
                    "overlap",body.intersects(hit.getBoundingBox()),"grounded",grounded,"braking_tail",brake.toString()));
        }
        j.brakeOverlap|=body.intersects(hit.getBoundingBox());
        j.blockedTicks++;j.unbrokenWait++;
        Vec3d v=player.getVelocity();
        j.stableBlockedTicks=grounded && Math.hypot(v.x,v.z)<.035?j.stableBlockedTicks+1:0;
        if(j.blockedTicks>=2 && j.stableBlockedTicks>=3){j.avoidBlocker=id;return BlockerDecision.REPLAN;}
        return j.unbrokenWait>=32?BlockerDecision.STOP:BlockerDecision.WAIT;
    }

    private static void observeSoftContact(Job j,Box body,MotionPlan plan,int index){
        MotionState root=index==0?plan.initial():plan.frames().get(index-1).after();
        MotionState next=plan.frames().get(index).after();
        Vec3d delta=new Vec3d(next.x()-root.x(),next.y()-root.y(),next.z()-root.z());
        for(var mob:j.world.getEntities(HostileEntity.class,body.stretch(delta).expand(.25),
                e->e.isAlive() && RouteBodyPolicy.softContact(e))){
            if(!RouteBlockerGeometry.intersects(body,delta,mob.getBoundingBox().expand(.15,0,.15)))continue;
            if(!mob.getUuid().equals(j.softContactWitness)){
                log("fusion_soft_body_pass",j,Map.of("entity",mob.getUuid().toString(),"frame",index));
                j.softContactWitness=mob.getUuid();
            }
            j.softContactAge=j.player.age;
            break;
        }
    }

    private static List<MobPrediction.Enemy> sampleMelee(MinecraftClient c,Job j){
        var policy=MobAvoidance.snapshot();
        return policy.enabled()?j.melee.sample(c).stream().filter(e->policy.considers(e.id(),e.targetingPlayer())).toList():List.of();
    }

    private static MobPrediction.Danger approachingMelee(MinecraftClient c,MotionPlan plan,int index,
                                                        List<MobPrediction.Enemy> enemies,MobAvoidance.Policy policy){
        MotionState planned=index==0?plan.initial():plan.frames().get(index-1).after();
        MotionState actual=MotionCoordinator.capture(c.player),before=actual;
        var state=MobPrediction.start(enemies,policy);
        var geometry=new ClientThreatGeometry(c);
        int horizon=Math.max(Math.min(plan.frames().size(),index+8),RouteBlockerGeometry.lookaheadEnd(plan,index,actual.grounded()));
        for(int i=index;i<horizon;i++){
            MotionState next=plan.frames().get(i).after();
            MotionState after=new MotionState(next.x()-planned.x()+actual.x(),next.y()-planned.y()+actual.y(),
                    next.z()-planned.z()+actual.z(),next.vx(),next.vy(),next.vz(),next.grounded());
            var advance=MobPrediction.step(state,before,after,geometry);
            if(advance.danger()!=null)return advance.danger();
            state=advance.state();before=after;
        }
        return null;
    }

    private record ProjectileDanger(RouteArrowSample sample,double tick){}
    private static ProjectileDanger approachingProjectile(MinecraftClient c,Job j,MotionPlan plan,int index,Box body){
        var tracks=ProjectileFusion.tracks(c);
        if(tracks.isEmpty())return null;
        MotionState root=index==0?plan.initial():plan.frames().get(index-1).after();
        List<Box> boxes=new ArrayList<>();boxes.add(body);
        for(int i=index;i<Math.min(plan.frames().size(),index+8);i++){
            MotionState next=plan.frames().get(i).after();
            boxes.add(body.offset(next.x()-root.x(),next.y()-root.y(),next.z()-root.z()));
        }
        ProjectileDanger earliest=null;
        for(var track:tracks){
            if(!(track.entity() instanceof PersistentProjectileEntity arrow) || arrow.getOwner()==c.player
                    || arrow.isTouchingWater() || !ProjectileFusion.flying(arrow))continue;
            double tick=ProjectileFusion.hitForRoute(track,boxes);
            if(!Double.isFinite(tick))continue;
            var sample=ObservedArrowThreats.sample(arrow,c.player.age);
            if(tick>1 && j.index==0 && index<=12 && j.player.getPose().name().equals("STANDING")
                    && root.positionError(MotionCoordinator.capture(j.player))<=.02
                    && !track.segments().isEmpty() && track.segments().get(0).from().squaredDistanceTo(sample.position())<=.0001
                    && routeAlreadyModels(j,sample,index)){
                if(j.loggedCoveredArrows.add(sample.id()))log("fusion_projectile_already_modeled",j,Map.of(
                        "entity",sample.id().toString(),"frame",index,"impact_in_ticks",tick));
                continue;
            }
            if(earliest==null || tick<earliest.tick())earliest=new ProjectileDanger(sample,tick);
        }
        return earliest;
    }

    private static boolean routeAlreadyModels(Job j,RouteArrowSample sample,int frame){
        var phases=j.arrowCoverage.get(sample.id());
        if(phases==null)return false;
        // Only suppress a duplicate inside the conservative envelope already checked by search.
        // The 0.10-block search margin covers position, velocity drift over the 8-frame guard, and player error.
        return phases.stream().anyMatch(start->start.advance(frame).matches(sample,.025,.004));
    }

    private static void replanForEntity(MinecraftClient c,Job j,String reason){
        if(j.entityReplans>=MAX_ENTITY_REPLANS){finish(j,RuntimeGroundMotion.Status.FAILED,"FUSION_ENTITY_REPLAN_LIMIT");return;}
        j.entityReplans++;
        var obstacle=j.avoidBlocker;
        boolean brakeOverlap=j.brakeOverlap;
        j.brakeOverlap=false;
        j.observedBlocker=null;j.blockedTicks=0;j.stableBlockedTicks=0;j.unbrokenWait=0;j.resumeFrame=-1;
        restartFromCurrent(c,j,"fusion_entity_replan");
        log("fusion_entity_replan_reason",j,Map.of("reason",reason,"count",j.entityReplans,
                "entity",obstacle==null?"":obstacle.toString(),"brake_overlap",brakeOverlap,"grounded",j.player.isOnGround()));
    }

    private static void submit(MinecraftClient c,Job j){
        j.authorized=j.legs.get(j.index).motion();j.motionPending=true;
        if(!MotionCoordinator.submitForPath(j.authorized,result->{
            if(job!=j)return;j.authorized=null;j.motionPending=false;
            if("ENTITY_BLOCKER_REPLAN".equals(result.reason())){
                j.totalFrames+=result.completedFrames();
                if(j.pendingArrowReplan){
                    j.pendingArrowReplan=false;
                    UUID arrow=j.arrowTrigger.id();
                    int previous=j.replansByArrow.getOrDefault(arrow,0);
                    if(previous>=MAX_ARROW_REPLANS_PER_ARROW || j.arrowReplans>=MAX_ARROW_REPLANS_PER_ROUTE){
                        log("fusion_projectile_replan_limit",j,Map.of("entity",arrow.toString(),
                                "arrow_replans",previous,"route_replans",j.arrowReplans,
                                "scope",previous>=MAX_ARROW_REPLANS_PER_ARROW?"ARROW":"ROUTE"));
                        finish(j,RuntimeGroundMotion.Status.FAILED,"FUSION_ENTITY_PROJECTILE_REPLAN_LIMIT");return;
                    }
                    j.replansByArrow.put(arrow,previous+1);
                    j.arrowReplans++;j.avoidObservedArrows=true;
                    restartFromCurrent(c,j,"fusion_projectile_replan",Map.of("entity",arrow.toString(),
                            "arrow_replans",previous+1,"route_replans",j.arrowReplans,
                            "grounded",j.player.isOnGround()));
                    return;
                }
                if(j.pendingMeleeReplan){
                    j.pendingMeleeReplan=false;
                    j.avoidMelee=true;
                    if(j.meleeReplans>=2){finish(j,RuntimeGroundMotion.Status.FAILED,"FUSION_ENTITY_MELEE_REPLAN_LIMIT");return;}
                    j.meleeReplans++;restartFromCurrent(c,j,"fusion_melee_replan");return;
                }
                replanForEntity(c,j,result.reason());return;
            }
            if("ENTITY_BLOCKER_SETTLE_TIMEOUT".equals(result.reason())){
                finish(j,RuntimeGroundMotion.Status.FAILED,
                        j.pendingMeleeReplan?"FUSION_ENTITY_MELEE_AIR_WAIT_TIMEOUT":"FUSION_ENTITY_SETTLE_TIMEOUT");return;
            }
            if("STATE_DIVERGED".equals(result.reason()) && j.resumeFrame==result.completedFrames()){
                j.totalFrames+=result.completedFrames();j.avoidBlocker=null;replanForEntity(c,j,"ENTITY_CLEARED_PLAN_DRIFT");return;
            }
            if("STATE_DIVERGED".equals(result.reason()) && j.softContactWitness!=null
                    && j.player.age-j.softContactAge<=3 && j.softReplans<2){
                j.totalFrames+=result.completedFrames();j.softReplans++;
                j.softContactAge=Integer.MIN_VALUE;
                restartFromCurrent(c,j,"fusion_soft_body_replan");return;
            }
            if(result.phase()!=MotionSequence.Phase.COMPLETE){finish(j,RuntimeGroundMotion.Status.FAILED,"MOTION: "+result.reason());return;}
            j.resumeFrame=-1;
            j.totalFrames+=result.completedFrames();j.index++;
            if(j.partial && j.index>=j.legs.size())continueFromCheckpoint(c,j);
        })){j.motionPending=false;finish(j,RuntimeGroundMotion.Status.FAILED,"SUBMIT_REJECTED");}
    }
    private static void interaction(MinecraftClient c,Job j,FusionAgent.Edit e){
        if(j.lastEditAge==j.player.age)return;j.lastEditAge=j.player.age;
        if(j.editStart<0){
            if(MotionCoordinator.capture(j.player).positionError(e.initial())>.25
                    || (e.airbornePlacement() && (j.player.isTouchingWater() || j.player.getBoundingBox().intersects(new Box(e.pos()))))
                    || (e.hold()==null && (j.player.isTouchingWater() || !j.player.isOnGround()))
                    || j.world.getBlockState(e.pos())!=e.before()){
                finish(j,RuntimeGroundMotion.Status.FAILED,"EDIT_PRECONDITION");return;
            }
            j.saved=j.player.input;j.editInput=new PlannedInput();j.editInput.copyHistory(j.saved);j.player.input=j.editInput;
            j.editStart=j.player.age;log("fusion_edit_started",j,Map.of("kind",e.kind(),"pos",e.pos().toShortString(),"expected_ticks",e.ticks(),"mode",e.airbornePlacement()?"airborne_place":e.hold()==null?"dry":"upright_water"));
        }
        int elapsed=j.player.age-j.editStart;
        MotionState expected=e.hold()==null?e.initial():elapsed==0?e.hold().initial():e.hold().frames().get(Math.min(elapsed,e.ticks())-1).after();
        MotionState actual=MotionCoordinator.capture(j.player);
        if(j.player.input!=j.editInput || actual.positionError(expected)>.25 || actual.velocityError(expected)>.15
                || (e.hold()==null && (j.player.isTouchingWater() || !j.player.isOnGround()))
                || (e.hold()!=null && (actual.grounded()!=expected.grounded() || j.player.isSubmergedInWater()
                || !j.player.getPose().name().equals("STANDING")))){
            finish(j,RuntimeGroundMotion.Status.FAILED,"EDIT_STATE_CHANGED");return;
        }
        if(e.hold()!=null){
            var input=e.hold().frames().get(Math.min(elapsed,e.ticks()-1)).input();j.editInput.setFrame(input);
            j.player.yaw=input.yaw();j.player.pitch=input.pitch();
        }
        if(j.world.getBlockState(e.pos())==e.after()){
            // Keep at least the planned interaction duration; the next motion starts from its predicted boundary.
            if(j.player.age-j.editStart<e.ticks())return;
            log("fusion_edit_confirmed",j,Map.of("kind",e.kind(),"pos",e.pos().toShortString()));
            restore(j);c.interactionManager.cancelBlockBreaking();j.index++;j.editStart=-1;return;
        }
        if((e.hold()!=null && elapsed>=e.ticks()) || j.player.age-j.editStart>e.ticks()+40){finish(j,RuntimeGroundMotion.Status.FAILED,"EDIT_CONFIRM_TIMEOUT");return;}
        if(e.airbornePlacement() && elapsed>0)return;
        float[] look=FusionAgent.look(j.player,e.hit().getPos());j.player.yaw=look[0];j.player.pitch=look[1];
        if(e.item()!=null){
            if(!InventoryHelper.moveItemToHotbar(c,j.player,e.item(),7)){finish(j,RuntimeGroundMotion.Status.FAILED,"EDIT_ITEM_MISSING");return;}
            j.player.inventory.selectedSlot=7;
        }else{
            int empty=-1;for(int i=0;i<9;i++)if(j.player.inventory.main.get(i).isEmpty()){empty=i;break;}
            if(empty<0){finish(j,RuntimeGroundMotion.Status.FAILED,"NO_EMPTY_HAND_SLOT");return;}j.player.inventory.selectedSlot=empty;
        }
        Vec3d eye=new Vec3d(j.player.getX(),j.player.getEyeY(),j.player.getZ()),point=e.hit().getPos();
        Vec3d end=new Vec3d(point.x+(point.x-eye.x)*.005,point.y+(point.y-eye.y)*.005,point.z+(point.z-eye.z)*.005);
        BlockHitResult hit=j.world.rayTrace(new RayTraceContext(eye,end,RayTraceContext.ShapeType.OUTLINE,RayTraceContext.FluidHandling.NONE,j.player));
        if(hit.getType()!=HitResult.Type.BLOCK || !hit.getBlockPos().equals(e.hit().getBlockPos()) || eye.squaredDistanceTo(hit.getPos())>20.25){
            finish(j,RuntimeGroundMotion.Status.FAILED,"EDIT_RAY_CHANGED");return;
        }
        if(e.kind().equals("BREAK"))c.interactionManager.updateBlockBreakingProgress(e.pos(),hit.getSide());
        else if(hit.getBlockPos().offset(hit.getSide()).equals(e.pos()))c.interactionManager.interactBlock(j.player,j.world,Hand.MAIN_HAND,hit);
        j.player.swingHand(Hand.MAIN_HAND);
    }
    private static void restore(Job j){if(j.editInput!=null && j.player.input==j.editInput)j.player.input=j.saved;j.editInput=null;j.saved=null;}
    public static void cancel(String reason){Job j=job;if(j!=null)finish(j,RuntimeGroundMotion.Status.CANCELLED,reason);}
    private static void finish(Job j,RuntimeGroundMotion.Status status,String reason){
        if(job!=j)return;job=null;monitor=null;if(j.search!=null && !j.search.finished())j.search.cancel();restore(j);
        MinecraftClient c=MinecraftClient.getInstance();if(c.interactionManager!=null)c.interactionManager.cancelBlockBreaking();
        if(status==RuntimeGroundMotion.Status.COMPLETE)MotionDebug.finish(null);else MotionDebug.begin(c.world,null);
        if(j.pause!=null && c.currentScreen==j.pause)c.openScreen(null);
        if(status==RuntimeGroundMotion.Status.FAILED && !reason.startsWith("FUSION_ENTITY_")){
            if(j.meleeSearch || j.meleeReplans>0 || j.pendingMeleeReplan)reason="FUSION_ENTITY_MELEE_ROUTE_FAILED: "+reason;
            else if(j.avoidBlocker!=null)reason="FUSION_ENTITY_DETOUR_FAILED: "+reason;
        }
        log("fusion_finished",j,Map.of("status",status.name(),"reason",reason));
        j.callback.accept(new RuntimeGroundMotion.Outcome(status,reason,j.totalFrames));
    }
    private static void log(String event,Job j,Map<String,Object> extra){
        Map<String,Object> data=new HashMap<>(extra);data.put("phase",j.phase);data.put("goal",j.goal.toString());
        data.put("continuation",j.continuations);data.put("pos",j.player.getPos().toString());data.put("pose",j.player.getPose().name());data.put("leg",j.index);
        GlobalStateLogger.logCustomEvent(event,data);
        if(testOwns(MinecraftClient.getInstance(),j.goal))CreativeWorldTestRunner.productionFusionEvent(event,data);
        if(!event.equals("fusion_progress"))LOGGER.info("[Fusion] {} {}",event,data);
        publish(j);
    }
    /** Client thread only: publish immutable counters, never expose live world reads to the heartbeat. */
    private static void publish(Job j){
        if(job!=j)return;
        Map<String,Object> metrics=j.search==null?Map.of():Map.copyOf(j.search.metrics());
        if(j.search!=null)j.summary=" 扩展="+metrics.get("expanded")+" 状态="+metrics.get("known")
                +" 距目标="+String.format(Locale.ROOT,"%.1f",((Number)metrics.get("best_goal_distance")).doubleValue());
        monitor=new Monitor(j.started,System.currentTimeMillis(),Thread.currentThread(),j.phase,j.goal.toString(),metrics,j.search);
    }
    /** This daemon reads immutable Java snapshots and a volatile operation marker, never Minecraft state. */
    private static void heartbeat(){
        try{
            Monitor m=monitor;if(m==null)return;long now=System.currentTimeMillis();
            FusionSearch.Operation operation=m.search()==null?null:m.search().operation();
            LOGGER.info("[Fusion] heartbeat phase={} elapsed_ms={} goal={} metrics={} operation={} operation_ms={} snapshot_age_ms={}",
                    m.phase(),now-m.started(),m.goal(),m.metrics(),operation==null?"none":operation.name(),
                    operation==null?0:now-operation.since(),now-m.updated());
            boolean stuckOperation=m.phase().equals("SEARCHING") && operation!=null && now-operation.since()>5000;
            if((now-m.updated()>5000 || stuckOperation) && now-lastStaleWarning>10000 && monitor==m){
                lastStaleWarning=now;
                LOGGER.warn("[Fusion] client snapshot stale {}ms; owner_stack={}",now-m.updated(),
                        Arrays.stream(m.owner().getStackTrace()).limit(12).map(Object::toString).toList());
            }
        }catch(RuntimeException failure){LOGGER.warn("[Fusion] heartbeat error: {}",failure.toString());}
    }
}
