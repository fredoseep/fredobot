package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.map;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.Map;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.mob.SkeletonEntity;
import net.minecraft.network.packet.c2s.play.PlayerInteractEntityC2SPacket;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.math.Box;

/** Compare walking and passage knockback in the shadow world without altering the source. */
public final class CombatObjectiveRoutes {
    static final String SCHEMA="fredobot-objective-routes/5";
    private static final int HOLD_TICKS=6;
    private static final double GOAL_RADIUS=.65;
    private static final double MOB_CLEARANCE=1.5;

    private CombatObjectiveRoutes(){}

    public record Route(String id,List<Vec3d> waypoints){
        public Route{
            if(id==null || id.isBlank() || id.length()>64)throw new IllegalArgumentException("OBJECTIVE_ROUTE_ID");
            waypoints=List.copyOf(waypoints);
            if(waypoints.size()>8)throw new IllegalArgumentException("OBJECTIVE_ROUTE_WAYPOINTS");
            for(Vec3d point:waypoints)checkPoint(point);
        }
    }

    public enum Profile { CAPTURED, PINNED_PASSAGE, CLEARANCE_PASSAGE, DYNAMIC_PASSAGE, DUAL_FUSION_PASSAGE, LIVE_ADVISORY }
    private static final Box FIXTURE_GATE=new Box(1.65,4,0.2,2.25,5.8,.8);
    private static final double WAIT_X=1.25;
    public static final Vec3d DYNAMIC_START=new Vec3d(.5,4,.5);
    public static final Vec3d DYNAMIC_BLOCKER=new Vec3d(2.45,4,.5);
    public static final Vec3d DYNAMIC_GOAL=new Vec3d(7.5,4,.5);
    public static final String FUSION_DETOUR="FUSION_DETOUR";
    public static final String FUSION_LEFT="FUSION_LEFT",FUSION_RIGHT="FUSION_RIGHT";
    private static final int FOLLOW_TICKS=6;
    private static final double PUSH_REACH=2.9;
    private static final double BASE_LOOKAHEAD=.65;
    private static final double BODY_MARGIN=.045;
    public record Request(Vec3d goal,List<Route> routes,Profile profile){
        public Request(Vec3d goal,List<Route> routes){this(goal,routes,Profile.CAPTURED);}
        public static Request passageFixture(){
            return new Request(new Vec3d(7.5,4,.5),List.of(new Route("AISLE",List.of()),
                    new Route("SIDE_EXIT",List.of(new Vec3d(3.7,4,.5),new Vec3d(5.5,4,-1.5)))),Profile.CLEARANCE_PASSAGE);
        }
        public static Request dynamicPassageFixture(){
            return dynamicPassageFixture(new Route("DETOUR",List.of(new Vec3d(.5,4,-2),new Vec3d(4.5,4,-2))));
        }
        public static Request dynamicPassageFixture(Route detour){
            if(detour.waypoints().isEmpty())throw new IllegalArgumentException("OBJECTIVE_EMPTY_DETOUR");
            return new Request(DYNAMIC_GOAL,List.of(new Route("DIRECT",List.of()),detour),Profile.DYNAMIC_PASSAGE);
        }
        public static Request dualFusionPassage(List<Vec3d> left,List<Vec3d> right){
            return new Request(DYNAMIC_GOAL,List.of(new Route("DIRECT",List.of()),
                    new Route(FUSION_LEFT,left),new Route(FUSION_RIGHT,right)),Profile.DUAL_FUSION_PASSAGE);
        }
        public Request{
            checkPoint(goal);
            Objects.requireNonNull(profile);
            routes=List.copyOf(routes);
            if(routes.isEmpty() || routes.size()>4)throw new IllegalArgumentException("OBJECTIVE_ROUTE_COUNT");
            var ids=new HashSet<String>();
            for(Route route:routes)if(!ids.add(route.id()))throw new IllegalArgumentException("OBJECTIVE_ROUTE_DUPLICATE_ID");
            if(profile==Profile.DUAL_FUSION_PASSAGE && (!goal.equals(DYNAMIC_GOAL) || routes.size()!=3
                    || !routes.get(0).id().equals("DIRECT") || !routes.get(0).waypoints().isEmpty()
                    || !routes.get(1).id().equals(FUSION_LEFT) || routes.get(1).waypoints().isEmpty()
                    || !routes.get(2).id().equals(FUSION_RIGHT) || routes.get(2).waypoints().isEmpty()))
                throw new IllegalArgumentException("OBJECTIVE_DUAL_FUSION_ROUTES");
        }

        public Map<String,Object> encode(){
            return Map.of("goal",vec(goal),"profile",profile.name(),"routes",routes.stream().map(route->
                    Map.of("id",route.id(),"waypoints",route.waypoints().stream().map(CombatObjectiveRoutes::vec).toList())).toList());
        }

        static Request decode(Map<String,Object> wire){
            if(!(wire.get("routes") instanceof List<?> rows) || rows.isEmpty() || rows.size()>4)
                throw new IllegalArgumentException("OBJECTIVE_ROUTE_COUNT");
            List<Route> routes=new ArrayList<>();
            for(Object raw:rows){
                var row=map(raw);
                if(!(row.get("id") instanceof String id) || !(row.get("waypoints") instanceof List<?> points) || points.size()>8)
                    throw new IllegalArgumentException("OBJECTIVE_ROUTE_WAYPOINTS");
                routes.add(new Route(id,points.stream().map(CombatObjectiveRoutes::point).toList()));
            }
            return new Request(point(wire.get("goal")),routes,Profile.valueOf((String)wire.get("profile")));
        }
    }

    /** Uses the shadow walking controller with live observations, without issuing attacks. */
    public static final class AdvisoryWalk {
        private final Walking walking;

        public AdvisoryWalk(Route route,Vec3d goal){
            walking=new Walking(route,goal,Push.NONE,Profile.LIVE_ADVISORY);
        }

        public float input(PlayerEntity player,List<SkeletonEntity> actors){
            walking.actors=actors;
            return (float)walking.input(player).z;
        }

        public int waypoint(){return walking.index;}
        public Vec3d nextPoint(){return walking.path.get(walking.index);}

        public SkeletonEntity blockerAhead(PlayerEntity player,List<SkeletonEntity> actors,double lookahead){
            walking.actors=actors;
            var toward=nextPoint().subtract(player.getPos());
            return walking.blockingActor(player,toward,Math.min(lookahead,Math.hypot(toward.x,toward.z)));
        }
        public boolean waitingForBlocker(){
            return walking.frameDecision!=null && walking.frameDecision.blocker()!=null;
        }
    }

    public static boolean withinGoal(Vec3d position,Vec3d goal){
        return reached(position,goal,GOAL_RADIUS);
    }

    enum Push { NONE, CHARGED, BURST }

    static final class Walking {
        private final Push push;
        private final Profile profile;
        private SkeletonEntity observedTarget,fixtureBlocker;
        private List<SkeletonEntity> actors=List.of();
        private final List<Map<String,Object>> corridorTrace=new ArrayList<>();
        private Corridor frameDecision;

        private record Corridor(int waypoint,double lookahead,SkeletonEntity blocker,String action) {}
        private final List<Map<String,Object>> passageTrace=new ArrayList<>();
        private boolean fixtureGateCleared;
        private int waitingTicks;
        private Vec3d beforePosition;
        private Map<String,Object> lastStrike;
        private final List<Map<String,Object>> attempts=new ArrayList<>();
        private long lastAttempt=Long.MIN_VALUE;
        private final List<Vec3d> path;
        private int index;
        Walking(Route route,Vec3d goal,Push push,Profile profile){
            this.push=push;
            this.profile=profile;
            var points=new ArrayList<>(route.waypoints());
            points.add(goal);
            path=List.copyOf(points);
        }
        CombatShadowTerrain terrain(CombatShadowTerrain source){
            return dynamic()?source:source.passageFixture();
        }

        void prepareFixture(ServerPlayerEntity player,List<SkeletonEntity> mobs){
            actors=List.copyOf(mobs);
            if(profile==Profile.CAPTURED || profile==Profile.LIVE_ADVISORY)return;
            if(!reached(player.getPos(),DYNAMIC_START,.05))
                throw new IllegalStateException("OBJECTIVE_PASSAGE_FIXTURE_START");
            // Only the sandbox branch is staged. No source-world entity is relocated or frozen.
            var blocker=mobs.get(0);
            Vec3d at=stagedBlocker()?DYNAMIC_BLOCKER:new Vec3d(1.95,4,.5);
            blocker.refreshPositionAndAngles(at.x,at.y,at.z,90,0);
            blocker.setVelocity(Vec3d.ZERO);
            blocker.setAiDisabled(profile==Profile.PINNED_PASSAGE);
            if(profile==Profile.CLEARANCE_PASSAGE || stagedBlocker()){
                if(!dynamic())fixtureBlocker=blocker;
                // Remove voluntary locomotion without skipping vanilla travel/knockback.
                Objects.requireNonNull(blocker.getAttributeInstance(EntityAttributes.GENERIC_MOVEMENT_SPEED)).setBaseValue(0);
            }
        }

        Vec3d input(PlayerEntity player){
            if(fixtureBlocker!=null && !fixtureGateCleared && player.getX()>=WAIT_X){
                player.setSprinting(false);
                waitingTicks++;
                return Vec3d.ZERO;
            }
            while(index<path.size()-1 && reached(player.getPos(),path.get(index),.7))index++;
            var delta=path.get(index).subtract(player.getPos());
            double distance=Math.hypot(delta.x,delta.z);
            player.setSprinting(false);
            if(distance<.2){
                if(dynamic())frameDecision=new Corridor(index,0,null,"AT_WAYPOINT");
                return Vec3d.ZERO;
            }
            if(dynamic()){
                double lookahead=Math.min(distance,BASE_LOOKAHEAD+2.5*Math.hypot(player.getVelocity().x,player.getVelocity().z));
                var blocker=blockingActor(player,delta,lookahead);
                frameDecision=new Corridor(index,lookahead,blocker,blocker==null?"WALK":"WAIT_BLOCKER");
                if(blocker!=null)return Vec3d.ZERO;
            }
            player.yaw=(float)Math.toDegrees(Math.atan2(-delta.x,delta.z));
            player.setSprinting(distance>1.1);
            return new Vec3d(0,0,Math.min(1,distance/.75));
        }
        void tryPush(ServerPlayerEntity player,List<SkeletonEntity> mobs,long tick){
            if(push==Push.NONE || attempts.size()>=4 || (!attempts.isEmpty() && tick-lastAttempt<2)
                    || reached(player.getPos(),path.get(path.size()-1),GOAL_RADIUS))return;
            var next=path.get(index).subtract(player.getPos());
            double heightless=Math.hypot(next.x,next.z);
            if(heightless<.2)return;
            double dx=next.x/heightless,dz=next.z/heightless;
            var target=dynamic()?(frameDecision==null?null:frameDecision.blocker()):mobs.stream().filter(mob->{
                if(!mob.isAlive() || !player.canSee(mob))return false;
                var off=mob.getPos().subtract(player.getPos());
                double along=off.x*dx+off.z*dz;
                return along>.1 && along<=Math.min(heightless+.5,2.9) && Math.abs(off.x*dz-off.z*dx)<1.15
                        && Math.abs(off.y)<.9 && off.lengthSquared()<=2.9*2.9;
            }).min(Comparator.comparingDouble(player::squaredDistanceTo)).orElse(null);
            if(target==null || (dynamic() && (!target.isAlive() || !player.canSee(target)
                    || player.squaredDistanceTo(target)>PUSH_REACH*PUSH_REACH)))return;
            float cooldown=player.getAttackCooldownProgress(.5f);
            if(push==Push.CHARGED && cooldown<.99f)return;
            var before=target.getVelocity();
            beforePosition=target.getPos();
            float hp=target.getHealth();
            boolean oldSprint=player.isSprinting();
            var off=target.getPos().subtract(player.getPos());
            float oldYaw=player.yaw;
            try{
                // Same outward sprint-hit setup for either cadence. Vanilla decides whether this packet has an effect.
                if(dynamic()){
                    // Prefer pushing across the route, toward the edge the model already overlaps least.
                    double sign=off.x*(-dz)+off.z*dx>=-1e-6?1:-1;
                    player.yaw=(float)Math.toDegrees(Math.atan2(sign*dz,sign*dx));
                }else player.yaw=(float)Math.toDegrees(Math.atan2(-off.x,off.z));
                player.setSprinting(true);
                player.networkHandler.onPlayerInteractEntity(new PlayerInteractEntityC2SPacket(target,player.isSneaking()));
            }finally{
                player.yaw=oldYaw;
                player.setSprinting(oldSprint);
            }
            lastAttempt=tick;
            var delta=target.getVelocity().subtract(before);
            observedTarget=target;
            lastStrike=Map.ofEntries(Map.entry("tick",tick),Map.entry("target",target.getUuid().toString()),Map.entry("cooldown",cooldown),
                    Map.entry("damage",Math.max(0,hp-target.getHealth())),Map.entry("velocityDelta",vec(delta)),
                    Map.entry("horizontalImpulse",Math.hypot(delta.x,delta.z)),Map.entry("range",off.length()),
                    Map.entry("lateralImpulse",delta.x*dz-delta.z*dx));
        }
        void recordMovementAfterPush(ServerPlayerEntity player,long tick){
            if(observedTarget!=null){
                var row=new LinkedHashMap<>(lastStrike);
                var travel=observedTarget.getPos().subtract(beforePosition);
                row.put("targetTravelThisTick",vec(travel));
                attempts.add(Map.copyOf(row));
                observedTarget=null;
            }
            if(frameDecision!=null){
                var blocker=frameDecision.blocker();
                var hit=observedThisTick(tick);
                corridorTrace.add(Map.of("tick",tick,"waypoint",frameDecision.waypoint(),"lookahead",frameDecision.lookahead(),
                        "action",frameDecision.action(),"blocker",blocker==null?"":blocker.getUuid().toString(),
                        "blockerBoxAfterTick",blocker==null?List.of():box(blocker.getBoundingBox()),
                        "hit",hit,"player",vec(player.getPos())));
                frameDecision=null;
            }
            if(fixtureBlocker!=null){
                boolean clear=!fixtureBlocker.isAlive() || !FIXTURE_GATE.intersects(fixtureBlocker.getBoundingBox());
                fixtureGateCleared|=clear;
                var box=fixtureBlocker.getBoundingBox();
                passageTrace.add(Map.of("tick",tick,"blocker",fixtureBlocker.getUuid().toString(),
                        "position",vec(fixtureBlocker.getPos()),"velocity",vec(fixtureBlocker.getVelocity()),
                        "box",box(box),
                        "gateClear",clear,"playerX",player.getX(),"waitingTicks",waitingTicks));
            }
        }
        private String observedThisTick(long tick){
            return lastAttempt==tick?(String)lastStrike.get("target"):"";
        }
        private boolean stagedBlocker(){return profile==Profile.DYNAMIC_PASSAGE || profile==Profile.DUAL_FUSION_PASSAGE;}
        private boolean dynamic(){return stagedBlocker() || profile==Profile.CAPTURED || profile==Profile.LIVE_ADVISORY;}

        private SkeletonEntity blockingActor(PlayerEntity player,Vec3d toward,double length){
            double distance=Math.hypot(toward.x,toward.z);
            if(distance<1e-6 || length<=0)return null;
            double dx=toward.x/distance,dz=toward.z/distance;
            Box body=player.getBoundingBox();
            SkeletonEntity closest=null;
            double closestEntry=Double.POSITIVE_INFINITY;
            for(var actor:actors){
                if(!actor.isAlive())continue;
                Box other=actor.getBoundingBox();
                double along=(actor.getX()-player.getX())*dx+(actor.getZ()-player.getZ())*dz;
                // An existing overlap behind us must not stop us from moving out of it.
                if(along<=0)continue;
                double entry=sweepEntry(body,other,dx*length,dz*length);
                if(entry<closestEntry){
                    closestEntry=entry;
                    closest=actor;
                }
            }
            return closest;
        }
        List<Map<String,Object>> corridorTrace(){return List.copyOf(corridorTrace);}
        List<Map<String,Object>> passageTrace(){return List.copyOf(passageTrace);}
        List<Map<String,Object>> attempts(){return List.copyOf(attempts);}
    }

    // Time interval of overlap on both horizontal axes, with vertical overlap required.
    private static double sweepEntry(Box body,Box other,double dx,double dz){
        if(body.maxY<=other.minY || body.minY>=other.maxY)return Double.POSITIVE_INFINITY;
        double[] lead={other.minX-body.maxX-BODY_MARGIN,other.minZ-body.maxZ-BODY_MARGIN};
        double[] trail={other.maxX-body.minX+BODY_MARGIN,other.maxZ-body.minZ+BODY_MARGIN};
        double entry=0,exit=1;
        for(int axis=0;axis<2;axis++){
            double velocity=axis==0?dx:dz;
            if(Math.abs(velocity)<1e-9){
                if(lead[axis]>0 || trail[axis]<0)return Double.POSITIVE_INFINITY;
                continue;
            }
            double a=lead[axis]/velocity,b=trail[axis]/velocity;
            entry=Math.max(entry,Math.min(a,b));
            exit=Math.min(exit,Math.max(a,b));
            if(entry>exit)return Double.POSITIVE_INFINITY;
        }
        return entry;
    }

    record TrialCase(Route route,Push push){}
    static List<TrialCase> trialCases(Request request){
        List<TrialCase> out=new ArrayList<>();
        for(Route route:request.routes())for(Push push:Push.values()){
            if((request.profile()==Profile.DUAL_FUSION_PASSAGE || request.profile()==Profile.LIVE_ADVISORY) && !route.id().equals("DIRECT") && push!=Push.NONE)continue;
            out.add(new TrialCase(route,push));
        }
        return List.copyOf(out);
    }

    public static Map<String,Object> evaluate(Map<String,Object> checkpoint,Request request)throws Exception{
        var initial=map(checkpoint.get("initial"));
        var bounds=(List<?>)initial.get("bounds");
        checkBounds(request.goal(),bounds);
        for(Route route:request.routes())for(Vec3d point:route.waypoints())checkBounds(point,bounds);
        var startHash=CombatSnapshotIO.hash(initial);
        var seeds=CombatDodgeSweep.sampleSeeds();
        List<Map<String,Object>> rows=new ArrayList<>();
        for(var trial:trialCases(request)){
            var route=trial.route();
            var push=trial.push();
            List<Map<String,Object>> samples=new ArrayList<>();
            for(long seed:seeds){
                if(Thread.currentThread().isInterrupted())throw new InterruptedException("OBJECTIVE_ROUTE_INTERRUPTED");
                var run=CombatScriptedTrial.predictObjectiveSample(checkpoint,seed,new Walking(route,request.goal(),push,request.profile()));
                if(!startHash.equals(run.get("initialHash")) || ((Number)run.get("futureObservationInputs")).intValue()!=0
                        || run.containsKey("meleeCounter"))throw new IllegalStateException("OBJECTIVE_ROUTE_SIMULATION_CONTRACT");
                samples.add(score(seed,request.goal(),run));
            }
            rows.add(candidate(route.id(),push.name(),samples));
        }
        var best=select(rows);
        return Map.ofEntries(Map.entry("schema",SCHEMA),Map.entry("initialHash",startHash),
                Map.entry("requestHash",CombatSnapshotIO.hash(request.encode())),Map.entry("goal",vec(request.goal())),
                Map.entry("status",best.isEmpty()?"NO_VIABLE_ROUTE_IN_WINDOW":"ROUTE_SELECTED"),
                Map.entry("selectedRoute",best.getOrDefault("route","")),Map.entry("selectedPush",best.getOrDefault("push","")),
                Map.entry("sharedSampleSeeds",seeds),Map.entry("horizonTicks",CombatDodgeSweep.HORIZON_TICKS),
                Map.entry("attackPolicy","PASSAGE_ONLY"),Map.entry("profile",request.profile().name()),Map.entry("goalHoldTicks",HOLD_TICKS),Map.entry("candidates",List.copyOf(rows)));
    }

    public static boolean hasRepeatedBurst(Map<?,?> report){
        if(!(report.get("candidates") instanceof List<?> rows))return false;
        for(Object raw:rows){
            var row=map(raw);
            if(!"BURST".equals(row.get("push")))continue;
            for(Object sample:(List<?>)row.get("samples")){
                var attempts=(List<?>)map(sample).get("pushAttempts");
                for(int i=1;i<attempts.size();i++){
                    var before=map(attempts.get(i-1));
                    var after=map(attempts.get(i));
                    if(Objects.equals(before.get("target"),after.get("target"))
                            && ((Number)after.get("cooldown")).doubleValue()<.99
                            && ((Number)after.get("tick")).longValue()-((Number)before.get("tick")).longValue()==2)
                        return true;
                }
            }
        }
        return false;
    }

    static Map<String,Object> select(List<Map<String,Object>> rows){
        return rows.stream().filter(row->Boolean.TRUE.equals(row.get("viableForAllSeeds")))
                .min(Comparator.<Map<String,Object>>comparingDouble(row->((Number)row.get("worstLoss")).doubleValue())
                        .thenComparingDouble(row->((Number)row.get("meanLoss")).doubleValue())
                        .thenComparingInt(row->((Number)row.get("totalAttempts")).intValue())
                        .thenComparingInt(row->((Number)row.get("worstArrivalStep")).intValue())).orElse(Map.of());
    }

    static Map<String,Object> candidate(String id,String push,List<Map<String,Object>> samples){
        boolean viable=samples.stream().allMatch(row->"ARRIVED".equals(row.get("status")));
        return Map.of("route",id,"push",push,"samples",List.copyOf(samples),"viableForAllSeeds",viable,
                "worstArrivalStep",viable?samples.stream().mapToInt(row->((Number)row.get("arrivalStep")).intValue()).max().orElseThrow():-1,
                "worstLoss",samples.stream().mapToDouble(row->((Number)row.get("loss")).doubleValue()).max().orElseThrow(),
                "meanLoss",samples.stream().mapToDouble(row->((Number)row.get("loss")).doubleValue()).average().orElseThrow(),
                "totalAttempts",samples.stream().mapToInt(row->((List<?>)row.get("pushAttempts")).size()).sum(),
                "effectivePushes",samples.stream().flatMap(row->((List<?>)row.get("pushAttempts")).stream())
                        .filter(row->((Number)map(row).get("horizontalImpulse")).doubleValue()>1e-6).count());
    }

    private static Map<String,Object> score(long seed,Vec3d goal,Map<String,Object> run){
        int protectedSteps=0,step=0;
        double closest=Double.POSITIVE_INFINITY,loss=0;
        long firstThreat=-1,lastTick=-1;
        int arrival=-1;
        String status="NOT_REACHED_IN_WINDOW";
        for(Object entry:(List<?>)run.get("trace")){
            var row=map(entry);
            step++;
            lastTick=((Number)row.get("tick")).longValue();
            double tickLoss=((Number)row.get("objectiveLoss")).doubleValue();
            loss+=tickLoss;
            Vec3d server=point(row.get("server")),client=point(row.get("client"));
            closest=Math.min(closest,server.distanceTo(goal));
            boolean nearMob=((List<?>)row.get("mobs")).stream().map(CombatObjectiveRoutes::point)
                    .anyMatch(mob->mob.squaredDistanceTo(server)<MOB_CLEARANCE*MOB_CLEARANCE);
            if((tickLoss>0 || nearMob) && firstThreat<0)firstThreat=lastTick;
            if(((Number)row.get("health")).doubleValue()<=0){status="DIED";break;}
            boolean atGoal=reached(server,goal,GOAL_RADIUS) && reached(client,goal,GOAL_RADIUS);
            protectedSteps=atGoal?protectedSteps+1:0;
            if(protectedSteps>=HOLD_TICKS){status="ARRIVED";arrival=step-HOLD_TICKS+1;break;}
        }
        long cutoff=lastTick;
        List<?> attempts=((List<?>)run.get("objectivePushAttempts")).stream()
                .filter(attempt->((Number)map(attempt).get("tick")).longValue()<=cutoff).toList();
        var passage=((List<?>)run.get("objectivePassageTrace")).stream().map(CombatRuntimeGraph::map)
                .filter(row->((Number)row.get("tick")).longValue()<=cutoff).toList();
        var corridor=((List<?>)run.get("objectiveCorridorTrace")).stream().map(CombatRuntimeGraph::map)
                .filter(row->((Number)row.get("tick")).longValue()<=cutoff).toList();
        return Map.of("seed",seed,"status",status,"arrivalStep",arrival,"observedSteps",step,
                "closestGoalDistance",closest,"firstThreatTick",firstThreat,"loss",loss,"pushAttempts",attempts,
                "passage",summarizePassage(passage,attempts),"corridor",summarizeCorridor(corridor));
    }
    private static Map<String,Object> summarizeCorridor(List<Map<String,Object>> trace){
        if(trace.isEmpty())return Map.of();
        List<Map<String,Object>> changes=new ArrayList<>();
        Map<String,Object> previous=Map.of();
        for(var row:trace){
            if(!Objects.equals(previous.get("action"),row.get("action"))
                    || !Objects.equals(previous.get("blocker"),row.get("blocker"))
                    || !Objects.equals(previous.get("waypoint"),row.get("waypoint"))
                    || !"".equals(row.get("hit")))changes.add(row);
            previous=row;
        }
        return Map.of("waitingTicks",trace.stream().filter(row->"WAIT_BLOCKER".equals(row.get("action"))).count(),
                "transitions",List.copyOf(changes));
    }

    public static boolean demonstratesDynamicPassage(Map<?,?> report){
        return demonstratesDynamicPassage(report,"DETOUR");
    }

    public static boolean demonstratesDualFusionPassage(Map<?,?> report){
        if(!"DUAL_FUSION_PASSAGE".equals(report.get("profile")) || !(report.get("candidates") instanceof List<?> rows))return false;
        // An evaluated side can lose or be blocked. At least one must demonstrate a clean bypass.
        for(String side:List.of(FUSION_LEFT,FUSION_RIGHT)){
            if(rows.stream().map(CombatRuntimeGraph::map).noneMatch(row->side.equals(row.get("route")) && "NONE".equals(row.get("push"))))
                return false;
        }
        return demonstratesDynamicPassage(report,FUSION_LEFT) || demonstratesDynamicPassage(report,FUSION_RIGHT);
    }

    public static boolean demonstratesDynamicPassage(Map<?,?> report,String detourId){
        if(!(report.get("candidates") instanceof List<?> rows)
                || !List.of("DYNAMIC_PASSAGE","DUAL_FUSION_PASSAGE").contains(report.get("profile")))return false;
        boolean waited=false,detoured=false,pushed=false;
        for(Object raw:rows){
            var row=map(raw);
            var samples=((List<?>)row.get("samples")).stream().map(CombatRuntimeGraph::map).toList();
            if(samples.size()!=CombatDodgeSweep.sampleSeeds().size())continue;
            if("DIRECT".equals(row.get("route")) && "NONE".equals(row.get("push")))waited=samples.stream().allMatch(sample->
                    ((Number)map(sample.get("corridor")).get("waitingTicks")).intValue()>0
                            && ((List<?>)sample.get("pushAttempts")).isEmpty());
            if(detourId.equals(row.get("route")) && "NONE".equals(row.get("push")))detoured=samples.stream().allMatch(sample->
                    "ARRIVED".equals(sample.get("status"))
                            && ((Number)map(sample.get("corridor")).get("waitingTicks")).intValue()==0);
            if("DIRECT".equals(row.get("route")) && "CHARGED".equals(row.get("push")))pushed=samples.stream()
                    .allMatch(CombatObjectiveRoutes::arrivedAfterClearingBlocker);
        }
        return waited && detoured && pushed;
    }

    private static Map<String,Object> summarizePassage(List<Map<String,Object>> trace,List<?> attempts){
        if(trace.isEmpty())return Map.of();
        long clearTick=trace.stream().filter(row->Boolean.TRUE.equals(row.get("gateClear")))
                .mapToLong(row->((Number)row.get("tick")).longValue()).findFirst().orElse(-1);
        List<Map<String,Object>> windows=new ArrayList<>();
        for(Object raw:attempts){
            var attempt=map(raw);
            long tick=((Number)attempt.get("tick")).longValue();
            var frames=trace.stream().filter(row->attempt.get("target").equals(row.get("blocker")))
                    .filter(row->{long t=((Number)row.get("tick")).longValue();return t>=tick && t<=tick+FOLLOW_TICKS;}).toList();
            if(!frames.isEmpty())windows.add(Map.of("hitTick",tick,"frames",frames));
        }
        return Map.of("firstClearTick",clearTick,"initial",trace.get(0),"last",trace.get(trace.size()-1),
                "postHitWindows",List.copyOf(windows));
    }

    private static boolean arrivedAfterClearingBlocker(Map<String,Object> sample){
        if(!"ARRIVED".equals(sample.get("status")))return false;
        var transitions=((List<?>)map(sample.get("corridor")).get("transitions")).stream().map(CombatRuntimeGraph::map).toList();
        for(Object raw:(List<?>)sample.get("pushAttempts")){
            var hit=map(raw);
            if(((Number)hit.get("horizontalImpulse")).doubleValue()<=1e-6)continue;
            long tick=((Number)hit.get("tick")).longValue();
            for(int i=0;i+1<transitions.size();i++){
                var atHit=transitions.get(i);
                var next=transitions.get(i+1);
                if(((Number)atHit.get("tick")).longValue()==tick && "WAIT_BLOCKER".equals(atHit.get("action"))
                        && hit.get("target").equals(atHit.get("blocker")) && "WALK".equals(next.get("action"))
                        && atHit.get("waypoint").equals(next.get("waypoint"))
                        && ((Number)next.get("tick")).longValue()-tick<=FOLLOW_TICKS)return true;
            }
        }
        return false;
    }

    public static boolean demonstratesClearance(Map<?,?> report){
        if(!"CLEARANCE_PASSAGE".equals(report.get("profile")) || !(report.get("candidates") instanceof List<?> rows))return false;
        boolean blocked=false,passed=false;
        for(Object raw:rows){
            var row=map(raw);
            if(!"AISLE".equals(row.get("route")))continue;
            var samples=(List<?>)row.get("samples");
            if(samples.size()!=CombatDodgeSweep.sampleSeeds().size())continue;
            if("NONE".equals(row.get("push")))blocked=samples.stream().map(CombatRuntimeGraph::map).allMatch(sample->{
                var passage=map(sample.get("passage"));
                return "NOT_REACHED_IN_WINDOW".equals(sample.get("status"))
                        && ((Number)passage.get("firstClearTick")).longValue()==-1
                        && ((Number)map(passage.get("last")).get("waitingTicks")).intValue()>0;
            });
            if("CHARGED".equals(row.get("push")))passed=samples.stream().map(CombatRuntimeGraph::map).allMatch(sample->{
                if(!"ARRIVED".equals(sample.get("status")))return false;
                var passage=map(sample.get("passage"));
                long clear=((Number)passage.get("firstClearTick")).longValue();
                return ((List<?>)passage.get("postHitWindows")).stream().map(CombatRuntimeGraph::map).anyMatch(window->
                        ((Number)window.get("hitTick")).longValue()<=clear && ((List<?>)window.get("frames")).stream()
                                .map(CombatRuntimeGraph::map).anyMatch(frame->((Number)frame.get("tick")).longValue()==clear));
            });
        }
        return blocked && passed;
    }

    private static boolean reached(Vec3d at,Vec3d target,double radius){
        return Math.abs(at.y-target.y)<=.5 && Math.hypot(at.x-target.x,at.z-target.z)<=radius;
    }
    private static void checkPoint(Vec3d p){
        if(p==null || !Double.isFinite(p.x) || !Double.isFinite(p.y) || !Double.isFinite(p.z))
            throw new IllegalArgumentException("OBJECTIVE_ROUTE_BAD_POINT");
    }
    private static void checkBounds(Vec3d point,List<?> bounds){
        double[] xyz={point.x,point.y,point.z};
        for(int i=0;i<3;i++)if(xyz[i]<((Number)bounds.get(i)).intValue()+1 || xyz[i]>=((Number)bounds.get(i+3)).intValue())
            throw new IllegalArgumentException("OBJECTIVE_ROUTE_OUTSIDE_SNAPSHOT "+point);
    }
    private static Vec3d point(Object raw){
        if(!(raw instanceof List<?> xyz) || xyz.size()!=3)throw new IllegalArgumentException("OBJECTIVE_ROUTE_BAD_POINT");
        return new Vec3d(((Number)xyz.get(0)).doubleValue(),((Number)xyz.get(1)).doubleValue(),((Number)xyz.get(2)).doubleValue());
    }
    private static List<Double> box(Box b){return List.of(b.minX,b.minY,b.minZ,b.maxX,b.maxY,b.maxZ);}
    private static List<Double> vec(Vec3d p){return List.of(p.x,p.y,p.z);}
}
