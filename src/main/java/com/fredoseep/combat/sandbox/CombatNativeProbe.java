package com.fredoseep.combat.sandbox;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.registry.Registry;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;

/** Native registry bootstrap is called ONLY in the isolated worker; fingerprint() reads existing
 * registries in the real game. The isolated path now creates a bootstrap world and a NoAI fixture;
 * base/loadout state is restored and indexed, but the full AI runtime is not restored. Mod main entrypoints are not invoked. */
public final class CombatNativeProbe {
    private CombatNativeProbe(){}
    public static Map<String,Object> fingerprint(){
        var loader=FabricLoader.getInstance();Map<String,String> mods=new TreeMap<>();
        for(var mod:loader.getAllMods())mods.put(mod.getMetadata().getId(),mod.getMetadata().getVersion().getFriendlyString());
        Map<String,Object> registries=new TreeMap<>();
        registries.put("block",ids(Registry.BLOCK));registries.put("item",ids(Registry.ITEM));registries.put("entity_type",ids(Registry.ENTITY_TYPE));
        registries.put("attribute",ids(Registry.ATTRIBUTE));registries.put("mob_effect",ids(Registry.STATUS_EFFECT));registries.put("activity",ids(Registry.ACTIVITY));registries.put("fluid",ids(Registry.FLUID));
        return Map.of("minecraft",SharedConstants.getGameVersion().getName(),"namespace",loader.getMappingResolver().getCurrentRuntimeNamespace(),
                "environment",loader.getEnvironmentType().name(),"mods",Map.copyOf(mods),"registryIdsHash",CombatSnapshotIO.hash(registries));
    }
    private static Object ids(Registry<?> registry){return registry.getIds().stream().map(Object::toString).sorted().toList();}
    public static Map<String,Object> analyze(Map<String,Object> request)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw new IOException("NATIVE_PROBE_REQUIRES_WORKER");
        if(MinecraftServer.class.getClassLoader()!=CombatNativeProbe.class.getClassLoader())throw new IOException("NATIVE_GAME_OUTSIDE_TARGET_LOADER");
        String id=String.valueOf(request.get("id"));Map<String,Object> actual=phase(id,"REGISTRIES",()->{Bootstrap.initialize();return fingerprint();});
        if(!(request.get("nativeLaunch") instanceof Map<?,?> launch) || !(launch.get("expected") instanceof Map<?,?> expected))throw new IOException("NATIVE_EXPECTATIONS_MISSING");
        if(!CombatSnapshotIO.hash(actual).equals(hash(expected)))throw new IOException("NATIVE_FINGERPRINT_MISMATCH expected="+expected+" actual="+actual);
        Map<String,Object> reply=new LinkedHashMap<>(CombatShadowMain.analyze(request));
        if(request.get("objectiveRoutes") instanceof Map<?,?>){
            var checkpoint=CombatRuntimeGraph.map(snapshot(request).get("observedMobTrace"));
            var query=CombatObjectiveRoutes.Request.decode(CombatRuntimeGraph.map(request.get("objectiveRoutes")));
            var report=phase(id,"OBJECTIVE_ROUTES",()->CombatObjectiveRoutes.evaluate(checkpoint,query));
            reply.put("status","SHADOW_OBJECTIVE_ROUTES_COMPLETE");
            reply.put("nativeFingerprintHash",CombatSnapshotIO.hash(actual));
            reply.put("objectiveRouteReport",report);
            reply.put("objectiveRouteReportHash",CombatSnapshotIO.hash(report));
            return Map.copyOf(reply);
        }
        if(Boolean.TRUE.equals(request.get("dodgeSweepOnly"))){
            var checkpoint=CombatRuntimeGraph.map(snapshot(request).get("observedMobTrace"));
            Object seedValue=request.get("dodgeSweepSeed");
            if(!(seedValue instanceof Integer || seedValue instanceof Long))throw new IOException("DODGE_SWEEP_SEED_REQUIRED");
            long seedBatch=((Number)seedValue).longValue();
            var sweep=phase(id,"DODGE_SWEEP",()->CombatDodgeSweep.evaluateSeed(checkpoint,seedBatch,(action,seed)->
                    System.err.println("[FredoShadowPhase] SAMPLE id="+id+" stage=DODGE_SWEEP action="+action+" seed="+seed+heap())));
            reply.put("status","SHADOW_DODGE_SWEEP_COMPLETE");
            reply.put("nativeFingerprintHash",CombatSnapshotIO.hash(actual));
            reply.put("dodgeSweepReport",sweep);
            reply.put("dodgeSweepReportHash",CombatSnapshotIO.hash(sweep));
            return Map.copyOf(reply);
        }
        Map<String,Object> snapshot=snapshot(request);CombatShadowTerrain terrain=CombatShadowTerrain.restore(snapshot);Map<String,Object> terrainFingerprint=terrain.fingerprint();
        if(!(snapshot.get("terrainFingerprint") instanceof Map<?,?> expectedTerrain) || !CombatSnapshotIO.hash(terrainFingerprint).equals(hash(expectedTerrain)))throw new IOException("SHADOW_TERRAIN_FINGERPRINT_MISMATCH");
        reply.put("terrainFingerprint",terrainFingerprint);reply.put("terrainFingerprintHash",CombatSnapshotIO.hash(terrainFingerprint));reply.put("terrainViewInitialized",true);reply.put("terrainVerified",true);
        reply.put("status","SHADOW_TERRAIN_VALIDATED");reply.put("nativeRuntimeLoaded",true);reply.put("nativeFingerprint",actual);reply.put("nativeFingerprintHash",CombatSnapshotIO.hash(actual));
        Map<String,Object> worldReport,actorReport,goalReport,navigationReport,motionReport,actionReport,randomReport,damageReport,attributeCallbackReport,attributeRuntimeReport,brainReport,trialReport,launchReport;
        Map<String,Object> observedMobs=phase(id,"OBSERVED_MOB_CALLS",()->CombatObservedMobReplay.verify(snapshot));reply.put("observedMobReport",observedMobs);reply.put("observedMobReportHash",CombatSnapshotIO.hash(observedMobs));
        Map<String,Object> scripted=phase(id,"SCRIPTED_COMBAT_PREDICTION",()->CombatScriptedTrial.verify(snapshot));
        reply.put("scriptedCombatReport",scripted);reply.put("scriptedCombatReportHash",CombatSnapshotIO.hash(scripted));
        Map<String,Object> comparison=new LinkedHashMap<>(CombatScriptedComparison.compare(snapshot,scripted));
        if(!comparison.isEmpty()){
            Map<String,Object> diagnostic;
            try{
                diagnostic=phase(id,"SCRIPTED_OBSERVED_LAUNCH_REPLAY",()->CombatObservedLaunchReplay.compare(snapshot,comparison));
            }catch(RuntimeException e){
                // Keep the independent prediction available; the phase log records the underlying exception.
                diagnostic=Map.of("status","REPLAY_ERROR","diagnosticOnly",true,"errorType",e.getClass().getSimpleName());
            }
            comparison.put("sameLaunchVelocityReplay",diagnostic);
        }
        reply.put("scriptedActualComparison",comparison);reply.put("scriptedActualComparisonHash",CombatSnapshotIO.hash(comparison));
        Map<String,Object> coupled=phase(id,"COUPLED_CONTROLLED_TRIAL",CombatCoupledTrial::verify);reply.put("coupledTrialReport",coupled);reply.put("coupledTrialReportHash",CombatSnapshotIO.hash(coupled));
        Map<String,Object> chain=phase(id,"CONTINUOUS_TRAVEL",()->CombatMovementChainReplay.verify(snapshot));reply.put("movementChainReport",chain);reply.put("movementChainReportHash",CombatSnapshotIO.hash(chain));
        Map<String,Object> movementReport=phase(id,"PER_CALL_MOVEMENT",()->CombatMovementReplay.verify(snapshot));reply.put("movementReport",movementReport);reply.put("movementReportHash",CombatSnapshotIO.hash(movementReport));
        Map<String,Object> impactReport=phase(id,"ARROW_IMPACTS",()->CombatArrowImpactReplay.verify(snapshot));reply.put("arrowImpactReport",impactReport);reply.put("arrowImpactReportHash",CombatSnapshotIO.hash(impactReport));
        Map<String,Object> stepReport=phase(id,"ARROW_STEPS",()->CombatArrowStepReplay.verify(snapshot));reply.put("arrowStepReport",stepReport);reply.put("arrowStepReportHash",CombatSnapshotIO.hash(stepReport));
        CombatShadowServerWorld world=phase(id,"MAIN_WORLD_CREATE",()->new CombatShadowServerWorld(snapshot,terrain));
        try(AutoCloseable closing=()->{phase(id,"MAIN_WORLD_CLOSE",()->{world.close();return null;});}){worldReport=phase(id,"MAIN_WORLD_VALIDATE",()->world.validate(terrain));phase(id,"CLOCK_RESTORE",()->{world.restoreClockState(snapshot);return null;});actorReport=phase(id,"ACTOR_RESTORE",()->world.restoreActorBases(snapshot));navigationReport=phase(id,"NAVIGATION_RESTORE",()->world.restoreNavigationState(snapshot));motionReport=phase(id,"MOTION_RESTORE",()->world.restoreMotionState(snapshot));randomReport=phase(id,"RNG_RESTORE",()->world.restoreRandomState(snapshot));goalReport=phase(id,"GOAL_RESTORE",()->world.restoreGoalState(snapshot));actionReport=phase(id,"ACTION_RESTORE",()->world.restoreActionState(snapshot));damageReport=phase(id,"DAMAGE_RESTORE",()->world.restoreDamageState(snapshot));attributeRuntimeReport=phase(id,"ATTRIBUTE_RESTORE",()->world.restoreAttributeRuntime(snapshot));attributeCallbackReport=phase(id,"ATTRIBUTE_CALLBACKS",()->world.verifyAttributeCallbacks(snapshot));brainReport=phase(id,"BRAIN_RESTORE",()->world.restoreBrainState(snapshot));launchReport=phase(id,"ARROW_LAUNCHES",()->world.verifyArrowLaunches(snapshot));phase(id,"RNG_FINAL_VERIFY",()->{world.verifyRandomState();return null;});trialReport=phase(id,"NATIVE_TICK_TRIAL",()->world.runNativeTickTrial(snapshot));}
        reply.put("arrowLaunchReport",launchReport);reply.put("arrowLaunchReportHash",CombatSnapshotIO.hash(launchReport));
        reply.put("nativeTickTrialReport",trialReport);reply.put("nativeTickTrialReportHash",CombatSnapshotIO.hash(trialReport));reply.put("restoreReportsScope","BEFORE_NATIVE_TICK_TRIAL");
        reply.put("brainStateReport",brainReport);reply.put("brainStateReportHash",CombatSnapshotIO.hash(brainReport));
        reply.put("attributeRuntimeReport",attributeRuntimeReport);reply.put("attributeRuntimeReportHash",CombatSnapshotIO.hash(attributeRuntimeReport));
        reply.put("attributeCallbackReport",attributeCallbackReport);reply.put("attributeCallbackReportHash",CombatSnapshotIO.hash(attributeCallbackReport));
        reply.put("damageStateReport",damageReport);reply.put("damageStateReportHash",CombatSnapshotIO.hash(damageReport));
        Map<String,Object> clockReport=world.clockStateReport();reply.put("clockStateReport",clockReport);reply.put("clockStateReportHash",CombatSnapshotIO.hash(clockReport));
        reply.put("randomStateReport",randomReport);reply.put("randomStateReportHash",CombatSnapshotIO.hash(randomReport));
        reply.put("actionStateReport",actionReport);reply.put("actionStateReportHash",CombatSnapshotIO.hash(actionReport));
        reply.put("motionStateReport",motionReport);reply.put("motionStateReportHash",CombatSnapshotIO.hash(motionReport));
        reply.put("navigationStateReport",navigationReport);reply.put("navigationStateReportHash",CombatSnapshotIO.hash(navigationReport));
        reply.put("goalStateReport",goalReport);reply.put("goalStateReportHash",CombatSnapshotIO.hash(goalReport));
        Map<String,Object> indexReport=world.actorIndexReport();reply.put("actorIndexReport",indexReport);reply.put("actorIndexReportHash",CombatSnapshotIO.hash(indexReport));
        reply.put("actorBaseReport",actorReport);reply.put("actorBaseReportHash",CombatSnapshotIO.hash(actorReport));reply.put("actorBaseVerified",true);
        reply.put("worldReport",worldReport);reply.put("worldReportHash",CombatSnapshotIO.hash(worldReport));reply.put("worldBootstrapVerified",true);reply.put("status","SHADOW_OBSERVED_MOB_SEQUENCE_VALIDATED");
        reply.put("worldInitialized",true);reply.put("worldClosedAfterValidation",true);reply.put("snapshotRestored",false);reply.put("entrypointsInvoked","PRELAUNCH_ONLY");return Map.copyOf(reply);
    }
    private static <T> T phase(String id,String name,Callable<T> operation)throws Exception{
        long started=System.nanoTime();System.err.println("[FredoShadowPhase] START id="+id+" stage="+name+heap());
        try{T result=operation.call();System.err.println("[FredoShadowPhase] END id="+id+" stage="+name+" elapsedMs="+(System.nanoTime()-started)/1_000_000L+heap());return result;}
        catch(Exception | Error error){System.err.println("[FredoShadowPhase] FAIL id="+id+" stage="+name+" elapsedMs="+(System.nanoTime()-started)/1_000_000L+" error="+error);throw error;}
    }
    private static String heap(){Runtime runtime=Runtime.getRuntime();return " heapMiB="+((runtime.totalMemory()-runtime.freeMemory())/(1024*1024))+"/"+(runtime.maxMemory()/(1024*1024));}
    private static Map<String,Object> snapshot(Map<String,Object> request)throws IOException{
        if(!(request.get("snapshot") instanceof Map<?,?> map))throw new IOException("SHADOW_SNAPSHOT_MISSING");
        @SuppressWarnings("unchecked") Map<String,Object> snapshot=(Map<String,Object>)map;return snapshot;
    }
    private static String hash(Map<?,?> map){
        @SuppressWarnings("unchecked") Map<String,Object> typed=(Map<String,Object>)map;return CombatSnapshotIO.hash(typed);
    }
}
