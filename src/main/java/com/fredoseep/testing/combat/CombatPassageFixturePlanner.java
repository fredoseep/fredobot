package com.fredoseep.testing.combat;

import com.fredoseep.combat.sandbox.CombatObjectiveRoutes;
import com.fredoseep.mixin.MotionClientAccess;
import com.fredoseep.mixin.MotionLivingAccess;
import com.fredoseep.motion.CombatPassageSearch;
import com.fredoseep.motion.CombatPassageSearch.Side;
import com.fredoseep.motion.FusionSearch;
import com.fredoseep.motion.MotionInput;
import com.fredoseep.motion.MotionState;
import com.fredoseep.motion.sim.FusionWorld;
import com.fredoseep.motion.sim.GroundAgent;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

/** Plans on the paused fixture's terrain, with the same staged start/blocker as the shadow trial. */
final class CombatPassageFixturePlanner {
    private final MinecraftClient client;
    private final Vec3d start,goal;
    private final Box body;
    private final boolean fixture;
    private boolean done;
    private final Map<Side,List<Vec3d>> routes=new EnumMap<>(Side.class);
    private final Map<String,Object> finishedMetrics=new LinkedHashMap<>();
    private Side side=Side.LEFT;
    private CombatPassageSearch search;

    CombatPassageFixturePlanner(MinecraftClient client){
        this(client,CombatObjectiveRoutes.DYNAMIC_START,CombatObjectiveRoutes.DYNAMIC_GOAL,
                bodyAt(CombatObjectiveRoutes.DYNAMIC_BLOCKER),true);
    }
    CombatPassageFixturePlanner(MinecraftClient client,Vec3d start,Vec3d goal,Box body,boolean fixture){
        this.client=client;this.start=start;this.goal=goal;this.body=body;this.fixture=fixture;
        done=body==null;
    }
    static Box bodyAt(Vec3d at){return new Box(at.x-.3,at.y,at.z-.3,at.x+.3,at.y+2,at.z+.3);}
    boolean tick(){
        if(done)return true;
        return FusionWorld.in(client.world,Map.of(),()->{
            if(search==null){
                var ghost=GroundAgent.forCombatPrediction(client,client.player);
                ghost.refreshPositionAndAngles(start.x,start.y,start.z,fixture?90:client.player.yaw,0);
                // Include the vanilla downward velocity of a settled player on solid ground.
                ghost.setVelocity(new Vec3d(0,-.0784,0));
                ghost.setOnGround(true);
                ghost.setSprinting(false);
                ((MotionClientAccess)(Object)ghost).fredobot$setSprintWindow(0);
                ((MotionClientAccess)(Object)ghost).fredobot$setAutoJumpTicks(0);
                search=new CombatPassageSearch(new NativeWalk(ghost),goal,body,side);
            }
            long until=System.nanoTime()+4_000_000;
            do{search.step();}while(!search.finished() && System.nanoTime()<until);
            if(!search.finished())return false;
            finishedMetrics.put(side.name(),search.metrics());
            try{routes.put(side,search.waypoints());}
            catch(IllegalStateException unavailable){
                if(fixture)throw unavailable;
                finishedMetrics.put(side.name()+"_unavailable",unavailable.getMessage());
            }
            search=null;
            if(side==Side.RIGHT)return done=true;
            // Start the second side next tick with its own full wall-clock budget.
            side=Side.RIGHT;
            return false;
        });
    }
    CombatObjectiveRoutes.Request request(){
        if(!done)throw new IllegalStateException("ROUTE_SEARCH_NOT_FINISHED");
        if(fixture)return CombatObjectiveRoutes.Request.dualFusionPassage(routes.get(Side.LEFT),routes.get(Side.RIGHT));
        var candidates=new ArrayList<CombatObjectiveRoutes.Route>();
        candidates.add(new CombatObjectiveRoutes.Route("DIRECT",List.of()));
        if(routes.containsKey(Side.LEFT))candidates.add(new CombatObjectiveRoutes.Route(CombatObjectiveRoutes.FUSION_LEFT,routes.get(Side.LEFT)));
        if(routes.containsKey(Side.RIGHT))candidates.add(new CombatObjectiveRoutes.Route(CombatObjectiveRoutes.FUSION_RIGHT,routes.get(Side.RIGHT)));
        return new CombatObjectiveRoutes.Request(goal,candidates,CombatObjectiveRoutes.Profile.LIVE_ADVISORY);
    }
    Map<String,Object> metrics(){
        var metrics=new LinkedHashMap<>(finishedMetrics);
        if(search!=null)metrics.put(side.name(),search.metrics());
        return Map.copyOf(metrics);
    }
    void close(){if(search!=null && !search.finished())search.cancel();}

    private record NativeWalk(GroundAgent ghost) implements FusionSearch.Agent {
        @Override public NativeWalk copy(){return new NativeWalk(ghost.copy());}
        @Override public MotionState state(){return ghost.state();}
        @Override public boolean water(){return ghost.isTouchingWater() || ghost.isInLava();}
        @Override public boolean horizontalCollision(){return ghost.horizontalCollision();}
        @Override public Object contextKey(){
            return List.of(ghost.getPose(),ghost.isSprinting(),((MotionClientAccess)(Object)ghost).fredobot$getSprintWindow(),
                    ((MotionLivingAccess)(Object)ghost).fredobot$getJumpCooldown(),ghost.input.jumping,ghost.input.sneaking);
        }
        @Override public MotionState step(MotionInput input){return ghost.step(input);}
        @Override public List<? extends FusionSearch.Interaction> interactions(){return List.of();}
        @Override public FusionSearch.Agent apply(FusionSearch.Interaction edit){
            throw new IllegalArgumentException("OBJECTIVE_FUSION_EDITS_DISABLED");
        }
    }
}
