package com.fredoseep.testing.combat;

import com.fredoseep.combat.sandbox.CombatObjectiveRoutes;
import com.fredoseep.combat.sandbox.CombatLiveWalkTelemetry;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.input.Input;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.mob.SkeletonEntity;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** The title-screen fixture's client executor. Server access is limited to telemetry. */
final class LiveAdvisoryWalk implements AutoCloseable {
    private final ClientWorld world;
    private final ClientPlayerEntity player;
    private final List<UUID> skeletons;
    private final CombatObjectiveRoutes.AdvisoryWalk walk;
    private final LiveBlockerGate blockerGate=new LiveBlockerGate();
    private UUID observedBlockerId;
    private int recoveredBlockerFrames;
    private final List<Vec3d> path;
    private int placementStep=-1,placementWaypoint=-1;
    private Vec3d plannedBlocker,observedBlocker;
    private long brakingTick=-1;
    private int settled;
    private final Vec3d goal,start;
    private final String route;
    private final int horizon,holdTicks,predictedArrival;
    private final double predictedLoss;
    private final Input saved;
    private final WalkInput input=new WalkInput();
    private final List<Map<String,Object>> trace=new ArrayList<>();
    private final long deadline=System.nanoTime()+15_000_000_000L;
    private final CombatLiveWalkTelemetry telemetry;
    private CombatLiveWalkTelemetry.Frame previous;
    private final long snapshotTick;
    private long startTick=-1;
    private int steps,hold,arrival=-1,firstGoalStep=-1,waiting;
    private boolean closed,installed,previouslySprinting;
    private double loss,closest=Double.POSITIVE_INFINITY;

    LiveAdvisoryWalk(MinecraftClient client,Map<String,Object> output,List<UUID> skeletons){
        this.world=client.world;
        this.player=client.player;
        this.skeletons=List.copyOf(skeletons);
        saved=player.input;
        var report=(Map<?,?>)output.get("report");
        var request=(Map<?,?>)output.get("request");
        var context=(Map<?,?>)output.get("snapshotContext");
        snapshotTick=((Number)output.get("snapshotTick")).longValue();
        goal=pos(request.get("goal"));
        start=pos(context.get("position"));
        route=(String)report.get("selectedRoute");
        var row=find((List<?>)report.get("candidates"),"route",route,"push","NONE");
        var geometry=find((List<?>)request.get("routes"),"id",route,null,null);
        var waypoints=((List<?>)geometry.get("waypoints")).stream().map(LiveAdvisoryWalk::pos).toList();
        var legs=new ArrayList<>(waypoints);
        legs.add(goal);
        path=List.copyOf(legs);
        walk=new CombatObjectiveRoutes.AdvisoryWalk(new CombatObjectiveRoutes.Route(route,waypoints),goal);
        horizon=((Number)report.get("horizonTicks")).intValue();
        holdTicks=((Number)report.get("goalHoldTicks")).intValue();
        predictedArrival=((Number)row.get("worstArrivalStep")).intValue();
        predictedLoss=((Number)row.get("worstLoss")).doubleValue();
        telemetry=new CombatLiveWalkTelemetry(client.getServer(),player.getUuid());
    }

    Map<String,Object> tick(MinecraftClient client){
        if(client.world!=world || client.player!=player || client.getServer()==null || client.getServer().isRemote())
            return finish("WORLD_CHANGED");
        if(System.nanoTime()>deadline)return finish("TELEMETRY_TIMEOUT");
        if(client.currentScreen!=null || client.getCameraEntity()!=player || player.input!=(installed?input:saved))
            return finish("CONTROL_INTERRUPTED");
        if(client.isPaused())return null; // The fixture just closed the pause screen.

        if(telemetry.overflowed())return finish("TELEMETRY_OVERFLOW");
        CombatLiveWalkTelemetry.Frame frame;
        while((frame=telemetry.poll())!=null){
            if(!installed){
                if(!frame.alive() || !player.isOnGround() || frame.position().squaredDistanceTo(start)>.04
                        || player.getPos().squaredDistanceTo(start)>.04 || actors().size()!=skeletons.size())
                    return finish("STALE_START");
                previous=frame;
                startTick=frame.tick();
                previouslySprinting=player.isSprinting();
                player.input=input;
                installed=true;
            }else if(frame.tick()>previous.tick()){
                long interval=frame.tick()-previous.tick();
                steps+=(int)interval;
                loss+=Math.max(0,previous.vitality()-frame.vitality());
                closest=Math.min(closest,frame.position().distanceTo(goal));
                boolean atGoal=CombatObjectiveRoutes.withinGoal(frame.position(),goal)
                        && CombatObjectiveRoutes.withinGoal(player.getPos(),goal);
                if(atGoal){
                    if(hold==0 || interval!=1){firstGoalStep=steps;hold=1;}
                    else hold++;
                }else hold=0;
                trace.add(Map.of("step",steps,"serverTick",frame.tick(),"server",vec(frame.position()),
                        "client",vec(player.getPos()),"health",frame.health(),"loss",loss,
                        "waypoint",walk.waypoint(),"held",hold,"waitingForBlocker",blockerGate.waiting() || walk.waitingForBlocker()));
                double moved=frame.position().squaredDistanceTo(previous.position());
                previous=frame;
                if(!frame.alive())return finish("DIED");
                if(Math.abs(frame.position().y-goal.y)>1.2)return finish("LEFT_TEST_ELEVATION");
                if(blockerGate.confirmed()){
                    var v=player.getVelocity();
                    boolean stationary=player.isOnGround() && moved<.0016 && Math.hypot(v.x,v.z)<.035
                            && frame.position().squaredDistanceTo(player.getPos())<.0064;
                    settled=stationary && interval==1?settled+1:0;
                    if(settled>=3)return finish("BLOCKER_STOPPED");
                }
                if(hold>=holdTicks){arrival=firstGoalStep;return finish("ARRIVED");}
                // A few extra ticks allow the real client/server boundary to settle; timing is reported separately.
                if(steps>=horizon+12)return finish("NOT_REACHED");
            }
        }
        return null;
    }

    boolean confirmedBlocker(UUID id){
        return blockerGate.confirmed() && id.equals(blockerGate.blocker());
    }

    /** Arm the scripted intruder on the remaining route, regardless of how it was split. */
    Vec3d takeBlockerPlacement(){
        if(!installed || plannedBlocker!=null || steps<4)return null;
        int waypoint=walk.waypoint();
        plannedBlocker=LiveBlockerPlacement.ahead(start,player.getPos(),path,waypoint);
        if(plannedBlocker!=null){
            placementStep=steps;
            placementWaypoint=waypoint;
        }
        return plannedBlocker;
    }

    private List<SkeletonEntity> actors(){
        return world.getEntities(SkeletonEntity.class,new Box(start,goal).expand(24),
                mob->skeletons.contains(mob.getUuid()));
    }

    private final class WalkInput extends Input {
        private int age=Integer.MIN_VALUE;
        @Override public void tick(boolean slow){
            if(closed || player.age==age)return;
            age=player.age;
            movementSideways=0;
            var mobs=actors();
            // Advance the waypoint before probing its corridor so the probe follows real turns.
            movementForward=walk.input(player,mobs);
            var blocker=walk.blockerAhead(player,mobs,1.75);
            var before=blockerGate.blocker();
            boolean confirmedBefore=blockerGate.confirmed();
            UUID id=blocker==null?null:blocker.getUuid();
            blockerGate.observe(id);
            if(!Objects.equals(before,id)){
                settled=0;
                brakingTick=-1;
            }
            if(before!=null && id==null)recoveredBlockerFrames++;
            if(blockerGate.confirmed() && (!confirmedBefore || !id.equals(before)))brakingTick=previous.tick();
            observedBlockerId=id;
            observedBlocker=blocker==null?null:blocker.getPos();
            if(blockerGate.waiting()){
                player.setSprinting(false);
                movementForward=0;
            }
            if(slow)movementForward*=.3f;
            pressingForward=movementForward>0;
            pressingBack=pressingLeft=pressingRight=jumping=sneaking=false;
            if(blockerGate.waiting() || walk.waitingForBlocker())waiting++;
        }
    }

    private Map<String,Object> finish(String status){
        close();
        var out=new LinkedHashMap<String,Object>();
        out.put("status",status);
        out.put("matched",arrival>=0 && arrival+holdTicks-1<=horizon && loss<=predictedLoss+.05);
        out.put("route",route);
        out.put("selectedPush","NONE");
        out.put("predictedWorstArrivalStep",predictedArrival);
        out.put("actualArrivalStep",arrival);
        out.put("arrivalDelta",arrival<0?-1:arrival-predictedArrival);
        out.put("predictedWorstLoss",predictedLoss);
        out.put("actualLoss",loss);
        out.put("steps",steps);
        out.put("snapshotTick",snapshotTick);
        out.put("executionStartServerTick",startTick);
        out.put("ticksAfterSnapshotAtStart",startTick<0?-1:startTick-snapshotTick);
        out.put("closestGoalDistance",Double.isFinite(closest)?closest:-1);
        out.put("inputWaitingTicks",waiting);
        out.put("trace",List.copyOf(trace));
        out.put("blockerBrake",blockerGate.confirmed());
        out.put("observedBlockerId",observedBlockerId==null?"":observedBlockerId.toString());
        out.put("blockerClearEvents",recoveredBlockerFrames);
        out.put("lastServerTickAtBrake",brakingTick);
        out.put("observedBlockerPosition",observedBlocker==null?List.of():vec(observedBlocker));
        out.put("blockerPlacementStep",placementStep);
        out.put("blockerPlacementWaypoint",placementWaypoint);
        out.put("blockerPlacement",plannedBlocker==null?List.of():vec(plannedBlocker));
        out.put("stopPosition",previous==null?List.of():vec(previous.position()));
        return out;
    }

    @Override public void close(){
        if(closed)return;
        closed=true;
        telemetry.close();
        if(installed && player.input==input){
            player.input=saved;
            player.setSprinting(previouslySprinting);
        }
    }

    private static Map<?,?> find(List<?> rows,String key,String expected,String second,String value){
        return rows.stream().map(row->(Map<?,?>)row).filter(row->expected.equals(row.get(key))
                && (second==null || value.equals(row.get(second)))).findFirst().orElseThrow();
    }
    private static Vec3d pos(Object value){
        List<?> v=(List<?>)value;
        return new Vec3d(((Number)v.get(0)).doubleValue(),((Number)v.get(1)).doubleValue(),((Number)v.get(2)).doubleValue());
    }
    private static List<Double> vec(Vec3d point){return List.of(point.x,point.y,point.z);}
}
