package com.fredoseep.combat.sandbox;
import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.entity.MovementType;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.GameMode;
import net.minecraft.world.level.ServerWorldProperties;

/** Per-call motion kernel verification, not complete networking or a continuous rollout. */
public final class CombatMovementReplay {
    private CombatMovementReplay(){}
    public static Map<String,Object> verify(Map<String,Object> snapshot)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw new IllegalStateException("MOVEMENT_WORKER_REQUIRED");Map<String,Object> journal=map(snapshot.getOrDefault("movement",CombatMovementReport.empty()));Map<String,Object> report=CombatMovementReport.expected(journal);
        Map<String,List<Map<String,Object>>> groups=new LinkedHashMap<>();for(String key:List.of("clientTravel","serverMoves"))for(Object raw:(List<?>)journal.get(key)){Map<String,Object> frame=map(raw);groups.computeIfAbsent(CombatSnapshotIO.hash(map(frame.get("terrain"))),ignored->new ArrayList<>()).add(frame);}
        for(List<Map<String,Object>> frames:groups.values()){Map<String,Object> first=frames.get(0);CombatShadowTerrain terrain=CombatShadowTerrain.restore(map(first.get("terrain")));try(CombatShadowServerWorld world=new CombatShadowServerWorld(Map.of("dimension",first.get("dimension"),"worldTick",first.get("worldTick")),terrain)){
            for(Map<String,Object> frame:frames){Map<String,Object> actual=world.runObservedMovement(frame);if(!CombatSnapshotIO.hash(actual).equals(CombatSnapshotIO.hash(map(frame.get("after")))))throw new IllegalStateException("MOVEMENT_STATE_MISMATCH kind="+frame.get("kind")+" clientAge="+frame.get("clientAge")+" packet="+frame.get("packetSequence")+" diff="+CombatArrowStepReplay.differences(frame.get("after"),actual));}
        }}
        System.err.println("[FredoShadow] movement kernels verified client="+report.get("clientTravelCount")+" server="+report.get("serverMoveCount")+" acceptedCoordinateLinks="+report.get("acceptedPositionMatchCount")+"; per-frame restore, no full networking/rollout claim");return report;
    }
    static Map<String,Object> runInWorld(ServerWorld world,Map<String,Object> frame)throws Exception{
        ((ServerWorldProperties)world.getLevelProperties()).setTime(((Number)frame.get("worldTick")).longValue());((ServerWorldProperties)world.getLevelProperties()).setTimeOfDay(((Number)frame.get("worldTimeOfDay")).longValue());
        Map<String,Object> before=map(frame.get("before")),motion=map(before.get("motion"));List<?> pos=(List<?>)motion.get("position");double x=CombatArrowStepState.f64(pos.get(0)),y=CombatArrowStepState.f64(pos.get(1)),z=CombatArrowStepState.f64(pos.get(2));world.setSpawnPos(new BlockPos(x,y,z));boolean clientTravel="CLIENT_TRAVEL".equals(frame.get("kind"));ServerPlayerEntity player=clientTravel?CombatShadowPlayer.createTravel(world,UUID.fromString((String)frame.get("uuid")),GameMode.SURVIVAL):CombatShadowPlayer.create(world,UUID.fromString((String)frame.get("uuid")),GameMode.SURVIVAL);player.refreshPositionAndAngles(x,y,z,0,0);
        try(CombatShadowPlayer.Registration registration=CombatShadowPlayer.register(world,player)){CombatPlayerMotionState.restore(world,player,before);if("CLIENT_TRAVEL".equals(frame.get("kind")))player.travel(CombatPlayerMotionState.vector(frame.get("input")));else if("SERVER_COLLISION_MOVE".equals(frame.get("kind")))player.move(MovementType.PLAYER,CombatPlayerMotionState.vector(frame.get("input")));else throw new IllegalStateException("MOVEMENT_FRAME_KIND");return CombatPlayerMotionState.motion(player);}
    }
}
