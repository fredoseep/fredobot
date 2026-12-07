package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.GameMode;
import net.minecraft.world.level.ServerWorldProperties;

/** Restore once, carry the same owned player's motion through all recorded dry travel calls. */
public final class CombatMovementChainReplay {
    private CombatMovementChainReplay(){}
    public static Map<String,Object> verify(Map<String,Object> snapshot)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw new IllegalStateException("MOVEMENT_CHAIN_WORKER_REQUIRED");
        Map<String,Object> journal=map(snapshot.getOrDefault("movement",CombatMovementReport.empty())),report=CombatMovementChain.expected(journal);List<?> frames=(List<?>)journal.get("clientTravel");if(frames.isEmpty())return report;
        Map<String,Object> first=map(frames.get(0));CombatShadowTerrain terrain=CombatShadowTerrain.restore(map(first.get("terrain")));
        try(CombatShadowServerWorld world=new CombatShadowServerWorld(Map.of("dimension",first.get("dimension"),"worldTick",first.get("worldTick")),terrain)){world.runObservedTravelChain(frames,journal);}
        System.err.println("[FredoShadow] consecutive source travel verified frames="+frames.size()+" initialRestores=1 interFrameRestores=0 deadzoneTransitions="+report.get("deadzoneTransitions")+"; full client tick and coupled AI remain unverified");return report;
    }
    static void runInWorld(CombatShadowServerWorld owner,ServerWorld world,List<?> frames,Map<String,Object> journal)throws Exception{
        Map<String,Object> first=map(frames.get(0)),before=map(first.get("before"));List<?> position=(List<?>)map(before.get("motion")).get("position");double x=CombatArrowStepState.f64(position.get(0)),y=CombatArrowStepState.f64(position.get(1)),z=CombatArrowStepState.f64(position.get(2));world.setSpawnPos(new BlockPos(x,y,z));
        ServerPlayerEntity player=CombatShadowPlayer.createTravel(world,UUID.fromString((String)first.get("uuid")),GameMode.SURVIVAL);player.refreshPositionAndAngles(x,y,z,0,0);
        try(var registration=CombatShadowPlayer.register(world,player)){
            CombatPlayerMotionState.restore(world,player,before);boolean initial=true;String terrainHash=CombatSnapshotIO.hash(map(first.get("terrain")));
            boolean sender=CombatClientPacketPolicy.enabled(journal);Map<String,Object> senderState=sender?map(map(((List<?>)journal.get("clientSends")).get(0)).get("before")):Map.of();int frameIndex=0;
            for(Object raw:frames){Map<String,Object> frame=map(raw);String nextTerrainHash=CombatSnapshotIO.hash(map(frame.get("terrain")));if(!nextTerrainHash.equals(terrainHash)){owner.installObservedMovementTerrain(map(frame.get("terrain")));terrainHash=nextTerrainHash;}
                ((ServerWorldProperties)world.getLevelProperties()).setTime(((Number)frame.get("worldTick")).longValue());((ServerWorldProperties)world.getLevelProperties()).setTimeOfDay(((Number)frame.get("worldTimeOfDay")).longValue());
                if(!initial){Vec3d v=player.getVelocity();player.setVelocity(CombatMovementChain.deadzone(v.x),CombatMovementChain.deadzone(v.y),CombatMovementChain.deadzone(v.z));}initial=false;
                compare("BEFORE",frame,map(map(frame.get("before")).get("motion")),CombatPlayerMotionState.motion(player));
                player.travel(CombatPlayerMotionState.vector(frame.get("input")));
                compare("AFTER",frame,map(frame.get("after")),CombatPlayerMotionState.motion(player));
                if(sender){Map<String,Object> send=map(((List<?>)journal.get("clientSends")).get(frameIndex)),input=map(send.get("input"));CombatClientPacketPolicy.compare("NATIVE_SENDER_BEFORE",map(send.get("before")),senderState);Map<String,Object> generated=CombatClientPacketPolicy.step(senderState,CombatClientPacketPolicy.input(CombatPlayerMotionState.motion(player),(Boolean)input.get("sprinting"),(Boolean)input.get("sneaking")));CombatClientPacketPolicy.compare("NATIVE_TRAVEL_GENERATED_PACKETS age="+frame.get("clientAge"),Map.of("state",send.get("after"),"packets",send.get("packets")),generated);senderState=map(generated.get("state"));}frameIndex++;

            }
        }
    }
    private static void compare(String boundary,Map<String,Object> frame,Map<String,Object> expected,Map<String,Object> actual){if(!CombatSnapshotIO.hash(expected).equals(CombatSnapshotIO.hash(actual)))throw new IllegalStateException("MOVEMENT_CHAIN_STATE_MISMATCH boundary="+boundary+" clientAge="+frame.get("clientAge")+" diff="+CombatArrowStepReplay.differences(expected,actual));}
}
