package com.fredoseep.combat.sandbox;

import static com.fredoseep.combat.sandbox.CombatRuntimeGraph.*;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.mob.SkeletonEntity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.level.ServerWorldProperties;

/** Worker-owned experiment after an observed hit. Explicit method schedule, NOT a
 * reproduction of the real client's movement packets or a complete player/world tick. */
public final class CombatPlayerContinuation {
    private CombatPlayerContinuation(){}
    public static final int TICKS=24;
    public static final String SCHEDULE="SERVER_PLAYER_TICK_BASE_TICK_ZERO_INPUT_TRAVEL";
    static Map<String,Object> run(ServerWorld world,SkeletonEntity owner,ServerPlayerEntity player,Map<String,Object> sample,Map<String,Object> afterFirst)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native") || player.world!=world || world.getEntity(player.getUuid())!=player || !CombatShadowPlayer.channelAbsent(player))throw fail("OWNERSHIP");
        long start=world.getTime();List<Object> steps=new ArrayList<>();List<ArrowEntity> shots=new ArrayList<>();boolean earlyAccepted=false,lateAccepted=false;
        try{
            for(int tick=1;tick<=TICKS;tick++){
                ((ServerWorldProperties)world.getLevelProperties()).setTime(start+tick);player.age++;
                // ServerPlayer.tick owns its hurt-resistance countdown. baseTick explicitly
                // skips decrementing that countdown for ServerPlayerEntity in vanilla 1.16.1.
                player.tick();player.baseTick();player.travel(Vec3d.ZERO);
                if(tick==1 || tick==12){ArrowEntity arrow=new ArrowEntity(EntityType.ARROW,world);arrow.setUuid(UUID.nameUUIDFromBytes((sample.get("projectile")+"/continuation/"+tick).getBytes(StandardCharsets.UTF_8)));CombatArrowStepState.restore(arrow,owner,map(map(sample.get("before")).get("arrow")));if(!world.spawnEntity(arrow))throw fail("SHOT_REGISTER");shots.add(arrow);float health=player.getHealth(),absorption=player.getAbsorptionAmount();CombatArrowImpactReplay.invoke(arrow,new EntityHitResult(player));boolean accepted=player.getHealth()<health || player.getAbsorptionAmount()<absorption;if(tick==1)earlyAccepted=accepted;else lateAccepted=accepted;}
                if(!player.isAlive())throw fail("LETHAL_UNSUPPORTED");Map<String,Object> state=CombatImpactActorState.capture(player);
                steps.add(Map.ofEntries(Map.entry("tick",tick),Map.entry("position",state.get("position")),Map.entry("velocity",state.get("velocity")),Map.entry("health",state.get("health")),Map.entry("absorption",state.get("absorption")),Map.entry("hurtTime",player.hurtTime),Map.entry("timeUntilRegen",player.timeUntilRegen),Map.entry("stateHash",CombatSnapshotIO.hash(state)),Map.entry("rngHash",CombatSnapshotIO.hash(map(state.get("rng"))))));
            }
            System.err.println("[FredoShadow] player continuation ticks="+TICKS+" earlyHitAccepted="+earlyAccepted+" lateHitAccepted="+lateAccepted+" position="+player.getPos()+" health="+player.getHealth()+"; source future movement NOT compared");
            if(earlyAccepted || !lateAccepted)throw fail("REPEAT_HIT_BRANCHES early="+earlyAccepted+" late="+lateAccepted);
            Map<String,Object> trace=Map.of("steps",steps);
            return Map.ofEntries(Map.entry("schema","fredobot-player-continuation/1"),Map.entry("case",sample.get("case")),Map.entry("inputHash",CombatSnapshotIO.hash(sample)),Map.entry("afterObservedImpactHash",CombatSnapshotIO.hash(afterFirst)),Map.entry("schedule",SCHEDULE),Map.entry("ticks",TICKS),Map.entry("nativePlayerTickCalls",TICKS),Map.entry("nativeBaseTickCalls",TICKS),Map.entry("nativeTravelCalls",TICKS),Map.entry("repeatImpactCalls",2),Map.entry("earlyHitAccepted",false),Map.entry("lateHitAccepted",true),Map.entry("steps",steps),Map.entry("traceHash",CombatSnapshotIO.hash(trace)),Map.entry("shotInputRngReusedFromObservedSample",true),Map.entry("clientMovementPacketsReplayed",false),Map.entry("sourceFutureTicksCompared",false),Map.entry("fullPlayerTickReplayed",false),Map.entry("fullWorldTickReplayed",false),Map.entry("futureShotRngPredicted",false),Map.entry("nativeReplayReady",false));
        }finally{for(ArrowEntity arrow:shots)world.removeEntity(arrow);for(ArrowEntity arrow:shots)if(world.getEntity(arrow.getUuid())!=null)throw fail("SHOT_CLEANUP");}
    }
    private static IllegalStateException fail(String reason){return new IllegalStateException("PLAYER_CONTINUATION_"+reason);}
}
