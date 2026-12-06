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
        Bootstrap.initialize();Map<String,Object> actual=fingerprint();
        if(!(request.get("nativeLaunch") instanceof Map<?,?> launch) || !(launch.get("expected") instanceof Map<?,?> expected))throw new IOException("NATIVE_EXPECTATIONS_MISSING");
        if(!CombatSnapshotIO.hash(actual).equals(hash(expected)))throw new IOException("NATIVE_FINGERPRINT_MISMATCH expected="+expected+" actual="+actual);
        Map<String,Object> reply=new LinkedHashMap<>(CombatShadowMain.analyze(request));
        Map<String,Object> snapshot=snapshot(request);CombatShadowTerrain terrain=CombatShadowTerrain.restore(snapshot);Map<String,Object> terrainFingerprint=terrain.fingerprint();
        if(!(snapshot.get("terrainFingerprint") instanceof Map<?,?> expectedTerrain) || !CombatSnapshotIO.hash(terrainFingerprint).equals(hash(expectedTerrain)))throw new IOException("SHADOW_TERRAIN_FINGERPRINT_MISMATCH");
        reply.put("terrainFingerprint",terrainFingerprint);reply.put("terrainFingerprintHash",CombatSnapshotIO.hash(terrainFingerprint));reply.put("terrainViewInitialized",true);reply.put("terrainVerified",true);
        reply.put("status","SHADOW_TERRAIN_VALIDATED");reply.put("nativeRuntimeLoaded",true);reply.put("nativeFingerprint",actual);reply.put("nativeFingerprintHash",CombatSnapshotIO.hash(actual));
        Map<String,Object> worldReport,actorReport,goalReport,navigationReport,motionReport,actionReport,randomReport,damageReport,attributeCallbackReport,attributeRuntimeReport,brainReport,trialReport,launchReport;
        Map<String,Object> impactReport=CombatArrowImpactReplay.verify(snapshot);reply.put("arrowImpactReport",impactReport);reply.put("arrowImpactReportHash",CombatSnapshotIO.hash(impactReport));
        Map<String,Object> stepReport=CombatArrowStepReplay.verify(snapshot);reply.put("arrowStepReport",stepReport);reply.put("arrowStepReportHash",CombatSnapshotIO.hash(stepReport));
        CombatShadowServerWorld world=new CombatShadowServerWorld(snapshot,terrain);
        try(world){worldReport=world.validate(terrain);world.restoreClockState(snapshot);actorReport=world.restoreActorBases(snapshot);navigationReport=world.restoreNavigationState(snapshot);motionReport=world.restoreMotionState(snapshot);randomReport=world.restoreRandomState(snapshot);goalReport=world.restoreGoalState(snapshot);actionReport=world.restoreActionState(snapshot);damageReport=world.restoreDamageState(snapshot);attributeRuntimeReport=world.restoreAttributeRuntime(snapshot);attributeCallbackReport=world.verifyAttributeCallbacks(snapshot);brainReport=world.restoreBrainState(snapshot);launchReport=world.verifyArrowLaunches(snapshot);world.verifyRandomState();trialReport=world.runNativeTickTrial(snapshot);}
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
        reply.put("worldReport",worldReport);reply.put("worldReportHash",CombatSnapshotIO.hash(worldReport));reply.put("worldBootstrapVerified",true);reply.put("status","SHADOW_ARROW_IMPACT_VALIDATED");
        reply.put("worldInitialized",true);reply.put("worldClosedAfterValidation",true);reply.put("snapshotRestored",false);reply.put("entrypointsInvoked","PRELAUNCH_ONLY");return Map.copyOf(reply);
    }
    private static Map<String,Object> snapshot(Map<String,Object> request)throws IOException{
        if(!(request.get("snapshot") instanceof Map<?,?> map))throw new IOException("SHADOW_SNAPSHOT_MISSING");
        @SuppressWarnings("unchecked") Map<String,Object> snapshot=(Map<String,Object>)map;return snapshot;
    }
    private static String hash(Map<?,?> map){
        @SuppressWarnings("unchecked") Map<String,Object> typed=(Map<String,Object>)map;return CombatSnapshotIO.hash(typed);
    }
}
