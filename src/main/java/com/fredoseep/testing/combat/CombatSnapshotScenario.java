package com.fredoseep.testing.combat;

import com.fredoseep.combat.sandbox.ReadOnlyPredicateComposition;
import com.fredoseep.combat.sandbox.CombatMovementCapture;
import com.fredoseep.combat.sandbox.CombatObservedMobCapture;
import com.fredoseep.combat.sandbox.CombatArrowImpactCapture;
import com.fredoseep.combat.sandbox.CombatArrowLaunchCapture;
import com.fredoseep.combat.sandbox.CombatArrowStepCapture;

import com.fredoseep.combat.sandbox.CombatSnapshotCapture;
import com.fredoseep.combat.sandbox.CombatSnapshotIO;
import com.fredoseep.combat.sandbox.CombatShadowWorker;
import com.fredoseep.combat.sandbox.CombatNativeLaunch;
import com.fredoseep.testing.CreativeTestContext;
import com.fredoseep.testing.CreativeWorldScenario;
import com.fredoseep.testing.TestBatch;
import net.minecraft.client.gui.screen.GameMenuScreen;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.world.World;
import net.minecraft.server.MinecraftServer;
import com.fredoseep.combat.sandbox.CombatObjectiveRoutes;
import java.util.List;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Controlled native sandbox contracts and repeatability, not source-world replay equivalence.
 * Commands create the fixture; authoritative observers only read gameplay state. */
public final class CombatSnapshotScenario implements CreativeWorldScenario {
    private final boolean objectiveRoute;
    public CombatSnapshotScenario(){this(false);}
    public CombatSnapshotScenario(boolean objectiveRoute){this.objectiveRoute=objectiveRoute;}
    private final List<UUID> mobs=List.of(UUID.randomUUID(),UUID.randomUUID());
    private List<CombatArrowImpactCapture.Case> impactCases=List.of("normal","critical","armor","absorption","invulnerable").stream().map(name->new CombatArrowImpactCapture.Case(name,UUID.randomUUID(),UUID.randomUUID())).toList();
    private int phase,enteredAge,retries,lastSpawnAge,checks;
    private int lastArrowOwners=-1;
    private MinecraftServer observedServer;
    private long deadline,pauseAt;
    private boolean closed;
    private GameMenuScreen pause;
    private CompletableFuture<Boolean> ready;
    private CompletableFuture<Map<String,Object>> pending;
    private Map<String,Object> first;
    private CombatShadowWorker worker;
    private CompletableFuture<Map<String,Object>> shadowPending;
    private CompletableFuture<Void> analysisWorkerExit;
    private CombatPassageFixturePlanner passagePlanner;
    private Map<String,Object> nativeLaunch;
    private Map<String,Object> savedDetails,firstWorkerReply;
    @Override public String name(){return objectiveRoute?"combat_route":"combat_snapshot";}
    @Override public boolean tickWhilePaused(){return true;}
    @Override public void start(CreativeTestContext c){
        List<CombatArrowImpactCapture.Case> expanded=new ArrayList<>(impactCases);expanded.add(new CombatArrowImpactCapture.Case("player_armor_absorption",mobs.get(0),c.client.player.getUuid()));impactCases=List.copyOf(expanded);
        c.command("/difficulty normal");c.command("/gamerule doMobSpawning false");c.command("/time set midnight");c.command("/gamerule doDaylightCycle false");
        c.command("/fill -16 3 -16 16 3 16 minecraft:stone");c.command("/fill -16 4 -16 16 10 16 minecraft:air");c.command("/tp @s 0.5 4 0.5 0 0");
        c.command("/effect give @s minecraft:resistance 120 3 true");
        c.command("/replaceitem entity @s hotbar.2 minecraft:stone_axe{Damage:7,Enchantments:[{id:\"minecraft:efficiency\",lvl:2s}]} 1");
        c.command("/replaceitem entity @s inventory.0 minecraft:cobblestone 37");
        // The movement capture starts on the velocity packet. The client's armor update can
        // arrive a tick later, so the player fixture uses armor that still mitigates but cannot wear.
        c.command("/replaceitem entity @s armor.chest minecraft:iron_chestplate{Unbreakable:1b} 1");
        c.command("/attribute @s minecraft:generic.max_health base set 24");
        // Fixed terrain cases are away from the combat warmup; retain native partial/fluid shapes.
        c.command("/setblock 7 4 -7 minecraft:oak_slab[type=bottom,waterlogged=false]");
        c.command("/setblock 8 4 -7 minecraft:oak_slab[type=top,waterlogged=false]");
        c.command("/setblock 9 4 -7 minecraft:oak_stairs[facing=north,half=bottom,shape=straight,waterlogged=false]");
        c.command("/setblock 7 4 -9 minecraft:oak_fence");
        c.command("/setblock 8 4 -9 minecraft:stone");
        c.command("/setblock 10 3 -7 minecraft:water[level=0]");
        spawn(c);enteredAge=lastSpawnAge=c.client.player.age;deadline=System.nanoTime()+20_000_000_000L;c.phase("沙箱阶段 1：等待测试生物生成");
    }
    private void spawn(CreativeTestContext c){
        for(int i=0;i<mobs.size();i++)c.command("/summon minecraft:skeleton "+(i==0?-4.5:5.5)+" 4 7.5 {UUID:"+PacketCombatScenario.uuidNbt(mobs.get(i))+",NoAI:1b,PersistenceRequired:1b,HandItems:[{id:\"minecraft:bow\",Count:1b},{}]}");
    }
    @Override public void tick(CreativeTestContext c){
        if(closed || c.done())return;
        if(System.nanoTime()>deadline){
            if(phase==7 && savedDetails!=null){
                savedDetails.put("dodgeSweepError","SNAPSHOT_STAGE_TIMEOUT");
                finish(c,TestBatch.Outcome.ERROR,objectiveRoute?"OBJECTIVE_ROUTE_ERROR":"DODGE_SWEEP_ERROR",savedDetails);
            }else finish(c,TestBatch.Outcome.ERROR,"SNAPSHOT_STAGE_TIMEOUT",Map.of("phase",phase,"paused",c.client.isPaused()));
            return;
        }
        try{
            if(phase==0){
                if(c.client.player.age-enteredAge<30)return;
                if(ready==null){ready=new CompletableFuture<>();var promise=ready;var server=c.client.getServer();server.execute(()->{
                    try{var w=server.getWorld(World.OVERWORLD);promise.complete(mobs.stream().allMatch(id->w.getEntity(id) instanceof MobEntity));}catch(Exception error){promise.completeExceptionally(error);}
                });return;}
                if(!ready.isDone())return;boolean found=ready.join();ready=null;
                if(!found){if(c.client.player.age-lastSpawnAge>=20 && retries++<3){spawn(c);lastSpawnAge=c.client.player.age;}return;}
                observedServer=c.client.getServer();CombatMovementCapture.arm(observedServer,c.client.player.getUuid());CombatArrowImpactCapture.arm(observedServer,impactCases);spawnImpactFixtures(c);enteredAge=c.client.player.age;phase=4;c.phase("沙箱阶段 26：准备骷髅与玩家命中用例");return;
            }
            if(phase==4){
                if(c.client.player.age-enteredAge<80)return;launchImpactFixtures(c);enteredAge=c.client.player.age;phase=5;c.phase("沙箱阶段 27：等待真实命中、客户端运动与服务端移动包");return;
            }
            if(phase==5){
                if(CombatArrowImpactCapture.completed(observedServer)<impactCases.size()){if(c.client.player.age-enteredAge>80)throw new IllegalStateException("IMPACT_FIXTURE_NOT_OBSERVED "+CombatArrowImpactCapture.diagnostics(observedServer));return;}
                if(!CombatMovementCapture.ready(observedServer)){if(c.client.player.age-enteredAge>100)throw new IllegalStateException("REAL_MOVEMENT_NOT_OBSERVED "+CombatMovementCapture.diagnostics(observedServer));return;}
                c.command("/kill @e[tag=fredo_impact]");c.command("/effect clear @s");c.command("/effect give @s minecraft:instant_health 1 2 true");c.command("/effect give @s minecraft:resistance 120 3 true");c.command("/tp @s 0.5 4 0.5 0 0");enteredAge=c.client.player.age;phase=6;c.phase("沙箱阶段 26：清理命中用例并准备 AI 测试");return;
            }
            if(phase==6){
                if(c.client.player.age-enteredAge<30)return;UUID observedPlayer=c.client.player.getUuid();MinecraftServer mobServer=observedServer;CombatObservedMobCapture.armScriptedDuplexFeedback(mobServer,observedPlayer,mobs,()->CombatSnapshotCapture.captureInitialMobTrace(mobServer,observedPlayer));CombatArrowLaunchCapture.arm(observedServer,mobs);CombatArrowStepCapture.arm(observedServer,mobs);c.command("/gamemode survival");for(UUID id:mobs)c.command("/data merge entity "+id+" {NoAI:0b}");enteredAge=c.client.player.age;phase=1;c.phase("沙箱阶段 1：采集骷髅连续 40 tick 与射箭");return;
            }
            if(phase==1){
                if(c.client.player.age-enteredAge<40 || c.client.currentScreen!=null)return;
                int observedOwners=Math.min(CombatArrowLaunchCapture.ownerCount(observedServer,mobs),CombatArrowStepCapture.ownerCount(observedServer,mobs));if(observedOwners<mobs.size()){if(observedOwners!=lastArrowOwners){lastArrowOwners=observedOwners;c.phase("沙箱阶段 1：等待原版射箭及飞行样本 "+observedOwners+"/"+mobs.size());}if(c.client.player.age-enteredAge>120)throw new IllegalStateException("ARROW_STEP_NOT_OBSERVED_FOR_BOTH_SKELETONS "+CombatArrowStepCapture.diagnostics(observedServer));return;}
                if(!CombatObservedMobCapture.ready(observedServer)){Map<String,Object> progress=CombatObservedMobCapture.diagnostics(observedServer);if(!((List<?>)progress.get("issues")).isEmpty() || c.client.player.age-enteredAge>120)throw new IllegalStateException("OBSERVED_MOB_TRACE_NOT_READY "+progress);return;}
                pause=new GameMenuScreen(false);c.client.openScreen(pause);pauseAt=System.nanoTime();phase=2;c.phase("沙箱阶段 1：暂停读取服务端状态");return;
            }
            if(c.client.currentScreen!=pause){finish(c,TestBatch.Outcome.ERROR,"SNAPSHOT_OWNED_PAUSE_CLOSED",Map.of());return;}
            if(!c.client.isPaused() || System.nanoTime()-pauseAt<250_000_000L)return;
            if(phase==3){
                if(!shadowPending.isDone())return;
                Map<String,Object> reply=shadowPending.join();
                if(firstWorkerReply==null){
                    firstWorkerReply=reply;shadowPending=worker.analyze(first);return;
                }
                if(!firstWorkerReply.get("observedMobReportHash").equals(reply.get("observedMobReportHash")) || !firstWorkerReply.get("coupledTrialReportHash").equals(reply.get("coupledTrialReportHash")) || !firstWorkerReply.get("movementChainReportHash").equals(reply.get("movementChainReportHash")) || !firstWorkerReply.get("movementReportHash").equals(reply.get("movementReportHash")) || !firstWorkerReply.get("arrowImpactReportHash").equals(reply.get("arrowImpactReportHash")) || !firstWorkerReply.get("arrowStepReportHash").equals(reply.get("arrowStepReportHash")) || !firstWorkerReply.get("arrowLaunchReportHash").equals(reply.get("arrowLaunchReportHash")) || !firstWorkerReply.get("nativeTickTrialReportHash").equals(reply.get("nativeTickTrialReportHash")) || !firstWorkerReply.get("brainStateReportHash").equals(reply.get("brainStateReportHash")) || !firstWorkerReply.get("attributeRuntimeReportHash").equals(reply.get("attributeRuntimeReportHash")) || !firstWorkerReply.get("attributeCallbackReportHash").equals(reply.get("attributeCallbackReportHash")) || !firstWorkerReply.get("damageStateReportHash").equals(reply.get("damageStateReportHash")) || !firstWorkerReply.get("workerPid").equals(reply.get("workerPid")) || !firstWorkerReply.get("snapshotHash").equals(reply.get("snapshotHash")) || !firstWorkerReply.get("worldReportHash").equals(reply.get("worldReportHash")) || !firstWorkerReply.get("actorBaseReportHash").equals(reply.get("actorBaseReportHash")) || !firstWorkerReply.get("actorIndexReportHash").equals(reply.get("actorIndexReportHash")) || !firstWorkerReply.get("goalStateReportHash").equals(reply.get("goalStateReportHash")) || !firstWorkerReply.get("navigationStateReportHash").equals(reply.get("navigationStateReportHash")) || !firstWorkerReply.get("motionStateReportHash").equals(reply.get("motionStateReportHash")) || !firstWorkerReply.get("actionStateReportHash").equals(reply.get("actionStateReportHash")) || !firstWorkerReply.get("randomStateReportHash").equals(reply.get("randomStateReportHash")) || !firstWorkerReply.get("clockStateReportHash").equals(reply.get("clockStateReportHash")))throw new IllegalStateException("SHADOW_REUSE_MISMATCH");
                if(!(reply.get("scriptedCombatReport") instanceof Map<?,?> prediction)
                        || !"fredobot-scripted-combat/1".equals(prediction.get("schema"))
                        || !Objects.equals(firstWorkerReply.get("scriptedCombatReportHash"),reply.get("scriptedCombatReportHash"))
                        || !(prediction.get("nativeArrowBirths") instanceof Number births) || births.intValue()<0
                        || !(prediction.get("generatedMovePackets") instanceof Number moves) || moves.intValue()<1
                        || !(prediction.get("steps") instanceof Number predictedSteps) || predictedSteps.intValue()<20)
                    throw new IllegalStateException("SHADOW_SCRIPTED_COMBAT_COVERAGE "+reply.get("scriptedCombatReport"));
                savedDetails.put("scriptedCombatReport",prediction);savedDetails.put("scriptedCombatRepeatable",true);
                if(!(reply.get("scriptedActualComparison") instanceof Map<?,?> comparison)
                        || !Boolean.TRUE.equals(comparison.get("scriptInputVerified"))
                        || !Boolean.TRUE.equals(comparison.get("initialMobPhaseAligned"))
                        || !Objects.equals(firstWorkerReply.get("scriptedActualComparisonHash"),reply.get("scriptedActualComparisonHash")))
                    throw new IllegalStateException("SHADOW_SCRIPT_INPUT_OR_PHASE_NOT_VERIFIED "+reply.get("scriptedActualComparison"));
                savedDetails.put("scriptedActualComparison",comparison);
                Map<?,?> observedMobs=(Map<?,?>)reply.get("observedMobReport");if(!(observedMobs.get("nativeMobTickCalls") instanceof Number observedCalls) || observedCalls.intValue()!=80 || !Boolean.TRUE.equals(observedMobs.get("sourceMobCallsCompared")) || ((Number)observedMobs.get("interCallMobStateRestores")).intValue()!=0)throw new IllegalStateException("OBSERVED_MOB_COVERAGE "+observedMobs);if(!Boolean.TRUE.equals(observedMobs.get("arrowEmissionCountsCompared"))
                        || !(observedMobs.get("shooters") instanceof List<?> shooters)
                        || shooters.stream().distinct().count()!=shooters.size()
                        || !mobs.stream().map(UUID::toString).toList().containsAll(shooters)
                        || !(observedMobs.get("sourceArrowEmissions") instanceof Number emissions)
                        || emissions.intValue()<shooters.size() || shooters.isEmpty()!=(emissions.intValue()==0))
                    throw new IllegalStateException("OBSERVED_MOB_SHOT_COVERAGE shooters="+observedMobs.get("shooters")+" emissions="+observedMobs.get("sourceArrowEmissions"));
                if(!Boolean.TRUE.equals(observedMobs.get("linkedProjectilesCompared"))
                        || !Boolean.FALSE.equals(observedMobs.get("recordedOwnerCallbacksApplied"))
                        || !(observedMobs.get("nativeArrowTickCalls") instanceof Number arrowCalls) || arrowCalls.intValue()<0
                        || !(observedMobs.get("sourceArrowBirthFixtures") instanceof Number sourceBirths)
                        || sourceBirths.intValue()!=emissions.intValue()
                        || ((Number)observedMobs.get("interCallArrowStateRestores")).intValue()!=0)
                    throw new IllegalStateException("LINKED_PROJECTILE_COVERAGE emissions="+emissions+" births="+observedMobs.get("sourceArrowBirthFixtures")+" calls="+observedMobs.get("nativeArrowTickCalls"));
                savedDetails.put("sameWindowActualShooters",List.copyOf(shooters));
                savedDetails.put("sameWindowSilentMobCount",mobs.size()-shooters.size());
                savedDetails.put("sameWindowSourceArrowBirths",sourceBirths.intValue());
                if(arrowCalls.intValue()==0){
                    finish(c,TestBatch.Outcome.SKIP,"SHADOW_NO_LINKED_ARROW_TICKS_IN_WINDOW",savedDetails);
                    return;
                }
                if(!Boolean.TRUE.equals(observedMobs.get("playerCombatChainCompared")) || ((Number)observedMobs.get("nativePlayerWorldTickCalls")).intValue()<38 || ((Number)observedMobs.get("nativePlayerLivingTickCalls")).intValue()<38 || ((Number)observedMobs.get("interCallPlayerCombatRestores")).intValue()!=0 || ((Number)observedMobs.get("initialPlayerCombatRestoreCount")).intValue()!=1)throw new IllegalStateException("PLAYER_COMBAT_CHAIN_COVERAGE "+observedMobs);if(!Boolean.TRUE.equals(observedMobs.get("hungerChainCompared")) || !Boolean.FALSE.equals(observedMobs.get("playerHungerRecordedInput")) || ((Number)observedMobs.get("interCallHungerStateRestores")).intValue()!=0 || ((Number)observedMobs.get("initialHungerRestoreCount")).intValue()!=1)throw new IllegalStateException("PLAYER_HUNGER_CHAIN_COVERAGE "+observedMobs);if(!Boolean.TRUE.equals(observedMobs.get("serverPacketChainCompared")) || ((Number)observedMobs.get("nativePlayerNetworkTickCalls")).intValue()<38 || ((Number)observedMobs.get("nativePlayerMovePacketCalls")).intValue()<1 || ((Number)observedMobs.get("interCallPlayerKinematicRestores")).intValue()!=0 || ((Number)observedMobs.get("interCallHandlerRestores")).intValue()!=0)throw new IllegalStateException("PLAYER_PACKET_CHAIN_COVERAGE "+observedMobs);if(!"CAPTURED".equals(observedMobs.get("initialPlayerMetadataSource")) || !"FIFO_BEFORE_NEXT_CLIENT_TRAVEL".equals(observedMobs.get("feedbackDeliveryPolicy")) || !Boolean.FALSE.equals(observedMobs.get("recordedFeedbackDeliveryOrder")) || !Boolean.TRUE.equals(observedMobs.get("velocityFeedbackPredictedFromServer")) || ((Number)observedMobs.get("nativePlayerTrackingCalls")).intValue()<20 || !Boolean.TRUE.equals(observedMobs.get("sameWindowDuplexCompared")) || ((Number)observedMobs.get("duplexClientTravelCalls")).intValue()<20 || ((Number)observedMobs.get("serverPacketsFromGeneratedClient")).intValue()<1)throw new IllegalStateException("NATIVE_FEEDBACK_COVERAGE "+observedMobs);savedDetails.put("observedMobReport",observedMobs);savedDetails.put("observedMobCallsRepeatable",true);
                savedDetails.put("coupledTrialReport",reply.get("coupledTrialReport"));savedDetails.put("controlledCoupledTrialRepeatable",true);
                Map<?,?> chain=(Map<?,?>)reply.get("movementChainReport");if(!(chain.get("clientTravelCount") instanceof Number chainCount) || chainCount.intValue()!=24 || !Integer.valueOf(1).equals(((Number)chain.get("initialRestoreCount")).intValue()) || ((Number)chain.get("interFrameStateRestores")).intValue()!=0 || !Boolean.TRUE.equals(chain.get("sourceTravelChainCompared")))throw new IllegalStateException("CONTINUOUS_TRAVEL_COVERAGE "+chain);if(!Boolean.TRUE.equals(chain.get("sourceClientPacketsCompared")) || !Boolean.TRUE.equals(chain.get("packetCoordinatesFromSimulatedTravel")) || ((Number)chain.get("clientSendCalls")).intValue()!=24 || ((Number)chain.get("generatedAcceptedPositionLinks")).intValue()<8 || ((Number)chain.get("interFrameClientSenderRestores")).intValue()!=0)throw new IllegalStateException("CLIENT_PACKET_POLICY_COVERAGE "+chain);savedDetails.put("movementChainReport",chain);savedDetails.put("observedTravelChainRepeatable",true);
                Map<?,?> movement=(Map<?,?>)reply.get("movementReport");if(!(movement.get("clientTravelCount") instanceof Number clientMoves) || clientMoves.intValue()!=24 || !(movement.get("serverMoveCount") instanceof Number serverMoves) || serverMoves.intValue()<8 || !(movement.get("acceptedPositionMatchCount") instanceof Number links) || links.intValue()<8 || !(movement.get("matchedClientFrameCount") instanceof Number matchedFrames) || matchedFrames.intValue()<8)throw new IllegalStateException("REAL_MOVEMENT_COVERAGE "+movement);savedDetails.put("movementReport",movement);savedDetails.put("observedMovementKernelsRepeatable",true);savedDetails.put("sourceMovementKernelsCompared",true);
                Map<?,?> impacts=(Map<?,?>)reply.get("arrowImpactReport");List<String> expectedCases=impactCases.stream().map(CombatArrowImpactCapture.Case::name).sorted().toList();if(!(impacts.get("continuationCount") instanceof Number continuationCount) || continuationCount.intValue()!=1)throw new IllegalStateException("PLAYER_CONTINUATION_COVERAGE");savedDetails.put("controlledContinuationRepeatable",true);savedDetails.put("sourceFutureTicksCompared",false);if(!(impacts.get("sampleCount") instanceof Number impactCount) || impactCount.intValue()!=impactCases.size() || !expectedCases.equals(impacts.get("cases")))throw new IllegalStateException("ARROW_IMPACT_SAMPLE_COVERAGE");savedDetails.put("arrowImpactReport",impacts);savedDetails.put("arrowImpactCasesExercised",true);
                Map<?,?> steps=(Map<?,?>)reply.get("arrowStepReport");if(!(steps.get("sampleCount") instanceof Number stepCount) || stepCount.intValue()<mobs.size() || !(steps.get("ownersObserved") instanceof List<?> stepOwners) || stepOwners.size()!=mobs.size())throw new IllegalStateException("ARROW_STEP_SAMPLE_COVERAGE");savedDetails.put("arrowStepReport",steps);savedDetails.put("arrowStepSamplesExercised",true);
                Map<?,?> launches=(Map<?,?>)reply.get("arrowLaunchReport");if(!(launches.get("sampleCount") instanceof Number sampleCount) || sampleCount.intValue()<mobs.size() || !(launches.get("ownersObserved") instanceof List<?> owners) || owners.size()!=mobs.size())throw new IllegalStateException("ARROW_LAUNCH_SAMPLE_COVERAGE");savedDetails.put("arrowLaunchReport",launches);savedDetails.put("arrowLaunchSamplesExercised",true);
                Map<?,?> tickTrial=(Map<?,?>)reply.get("nativeTickTrialReport");if(!(tickTrial.get("mobEntityTicks") instanceof Number mobTicks) || mobTicks.intValue()!=((Number)first.get("mobCount")).intValue() || mobTicks.intValue()==0)throw new IllegalStateException("NATIVE_TICK_TRIAL_EXPECTED_WARMED_MOBS");savedDetails.put("nativeTickTrialExercised",true);
                Map<?,?> damage=(Map<?,?>)reply.get("damageStateReport");
                savedDetails.put("historicalArrowCaseExercised",damage.get("historyEntityClonesCreated") instanceof Number historyCount && historyCount.intValue()>0);savedDetails.put("nonemptyDamageRecordsExercised",damage.get("recordCount") instanceof Number damageRecords && damageRecords.intValue()>0);
                savedDetails.put("nativeTickTrialReport",reply.get("nativeTickTrialReport"));savedDetails.put("restoreReportsScope",reply.get("restoreReportsScope"));savedDetails.put("brainStateReport",reply.get("brainStateReport"));savedDetails.put("damageStateReport",damage);savedDetails.put("attributeRuntimeReport",reply.get("attributeRuntimeReport"));savedDetails.put("attributeCallbackReport",reply.get("attributeCallbackReport"));savedDetails.put("stage","SHADOW_SCRIPTED_COMBAT");savedDetails.put("workerPid",reply.get("workerPid"));savedDetails.put("parentPid",ProcessHandle.current().pid());
                savedDetails.put("workerRequests",2);savedDetails.put("workerHash",reply.get("snapshotHash"));savedDetails.put("nativeRuntimeLoaded",true);savedDetails.put("worldInitialized",true);savedDetails.put("worldBootstrapVerified",true);savedDetails.put("worldClosedAfterValidation",true);savedDetails.put("worldReport",reply.get("worldReport"));savedDetails.put("actorBaseVerified",true);savedDetails.put("actorBaseReport",reply.get("actorBaseReport"));savedDetails.put("actorIndexReport",reply.get("actorIndexReport"));savedDetails.put("goalStateReport",reply.get("goalStateReport"));savedDetails.put("navigationStateReport",reply.get("navigationStateReport"));savedDetails.put("motionStateReport",reply.get("motionStateReport"));savedDetails.put("actionStateReport",reply.get("actionStateReport"));savedDetails.put("randomStateReport",reply.get("randomStateReport"));savedDetails.put("clockStateReport",reply.get("clockStateReport"));savedDetails.put("snapshotRestored",false);savedDetails.put("nativeFingerprint",reply.get("nativeFingerprint"));savedDetails.put("terrainFingerprint",reply.get("terrainFingerprint"));savedDetails.put("terrainViewInitialized",true);savedDetails.put("terrainVerified",true);
                phase=7;
                deadline=System.nanoTime()+(CombatShadowWorker.DODGE_REQUEST_TIMEOUT_SECONDS+15L)*1_000_000_000L;
                c.phase(objectiveRoute?"沙箱阶段 37：Fusion 分别搜索左右绕路":"沙箱阶段 37：比较基线与分阶段战术组合");
                analysisWorkerExit=worker.closeAndAwaitExit();
                shadowPending=null;
                return;
            }
            if(phase==7){
                if(shadowPending==null){
                    if(!analysisWorkerExit.isDone())return;
                    analysisWorkerExit.join();
                    CombatObjectiveRoutes.Request routeRequest=null;
                    if(objectiveRoute){
                        if(passagePlanner==null)passagePlanner=new CombatPassageFixturePlanner(c.client);
                        boolean ready;
                        try{ready=passagePlanner.tick();}
                        catch(RuntimeException failure){
                            savedDetails.put("fusionRouteMetrics",passagePlanner.metrics());
                            throw failure;
                        }
                        if(!ready)return;
                        savedDetails.put("fusionRouteMetrics",passagePlanner.metrics());
                        routeRequest=passagePlanner.request();
                        savedDetails.put("objectiveRouteRequest",routeRequest.encode());
                        c.event("objective_fusion_route_ready",Map.of("request",routeRequest.encode(),"metrics",passagePlanner.metrics()));
                        c.phase("沙箱阶段 38：比较左右绕路、直走等待与击退");
                    }
                    worker=CombatShadowWorker.forDodgeSweep(c.client.runDirectory.toPath(),nativeLaunch);
                    shadowPending=objectiveRoute?worker.objectiveRoutes(first,routeRequest):worker.dodgeSweep(first);
                    return;
                }
                if(!shadowPending.isDone())return;
                var reply=shadowPending.join();
                if(objectiveRoute){
                    var report=(Map<?,?>)reply.get("objectiveRouteReport");
                    savedDetails.put("objectiveRouteReport",report);
                    savedDetails.put("workerRequests",3);
                    savedDetails.put("objectiveWorkerPid",reply.get("workerPid"));
                    boolean compared=CombatObjectiveRoutes.demonstratesDualFusionPassage(report);
                    finish(c,compared?TestBatch.Outcome.PASS:TestBatch.Outcome.ERROR,
                            compared?"SHADOW_OBJECTIVE_DUAL_FUSION_PASSAGE_COMPARED":"SHADOW_OBJECTIVE_DUAL_FUSION_PASSAGE_NOT_DEMONSTRATED",savedDetails);
                    return;
                }
                var dodgePids=(List<?>)reply.get("workerPids");
                savedDetails.put("workerRequests",2+dodgePids.size());
                savedDetails.put("dodgeWorkerPid",reply.get("workerPid"));
                savedDetails.put("dodgeWorkerPids",dodgePids);
                savedDetails.put("dodgeSweepReport",reply.get("dodgeSweepReport"));
                finish(c,TestBatch.Outcome.PASS,"SHADOW_SCRIPTED_COMBAT_AND_DODGE_SWEEP_COMPARED",savedDetails);
                return;
            }
            if(pending==null){pending=CombatSnapshotCapture.request(c.client.getServer(),c.client.player.getUuid());return;}
            if(!pending.isDone())return;Map<String,Object> snapshot=pending.join();pending=null;
            if(((Number)snapshot.get("mobCount")).intValue()<2)throw new IllegalStateException("SNAPSHOT_FIXTURE_MISSING");
            if(first==null){first=snapshot;return;}
            String a=CombatSnapshotIO.stabilityHash(first),b=CombatSnapshotIO.stabilityHash(snapshot);checks++;
            if(!a.equals(b)){
                c.event("snapshot_stability_retry",Map.of("attempt",checks,"firstTick",first.get("worldTick"),"secondTick",snapshot.get("worldTick"),"firstHash",a,"secondHash",b));
                if(checks>=3){var file=CombatSnapshotIO.saveLatest(c.client.runDirectory.toPath(),snapshot);finish(c,TestBatch.Outcome.MISMATCH,"PAUSED_SNAPSHOT_CHANGED",Map.of("attempts",checks,"snapshotFile",file.toString(),"firstTick",first.get("worldTick"),"secondTick",snapshot.get("worldTick"),"firstHash",a,"secondHash",b));return;}first=snapshot;return;
            }
            var file=CombatSnapshotIO.saveLatest(c.client.runDirectory.toPath(),snapshot);Map<?,?> runtime=(Map<?,?>)snapshot.get("runtime");
            Map<String,Object> details=new LinkedHashMap<>();details.put("stage","SNAPSHOT_ONLY");details.put("nativeReplayReady",false);details.put("worldTick",snapshot.get("worldTick"));details.put("mobCount",snapshot.get("mobCount"));details.put("hash",CombatSnapshotIO.hash(snapshot));details.put("stateHash",b);details.put("stabilityExcludedFields",List.of("captureClock"));details.put("snapshotFile",file.toString());details.put("runtimeNodes",((List<?>)runtime.get("nodes")).size());details.put("completeRuntimeRead",runtime.get("completeRead"));details.put("unsupported",runtime.get("issues"));details.put("issueCounts",runtime.get("issueCounts"));details.put("coreCoverage",snapshot.get("coreCoverage"));details.put("bindingAudit",snapshot.get("bindingAudit"));
            Map<?,?> core=(Map<?,?>)snapshot.get("coreCoverage");boolean captured=Boolean.TRUE.equals(core.get("allRootsPresent")) && !Boolean.TRUE.equals(core.get("limited"));
            if(!captured){finish(c,TestBatch.Outcome.MISMATCH,"SNAPSHOT_CORE_TRUNCATED",details);return;}
            Map<?,?> readIssues=(Map<?,?>)runtime.get("issueCounts");
            if(readIssues.keySet().stream().anyMatch(key->key instanceof String reason && reason.startsWith("PREDICATE_CAPTURE_ACCESS_REQUIRED"))){details.put("requiredVmArgument",ReadOnlyPredicateComposition.VM_ARGUMENT);finish(c,TestBatch.Outcome.SKIP,"PREDICATE_CAPTURE_ACCESS_REQUIRED",details);return;}
            first=snapshot;savedDetails=details;phase=3;deadline=System.nanoTime()+(2L*CombatShadowWorker.NATIVE_REQUEST_TIMEOUT_SECONDS+30L)*1_000_000_000L;
            c.phase("沙箱阶段 36：同脚本实跑与短程预测对照");
            nativeLaunch=CombatNativeLaunch.capture();
            worker=new CombatShadowWorker(c.client.runDirectory.toPath(),nativeLaunch);shadowPending=worker.analyze(snapshot);
        }catch(Exception error){
            if(phase==7 && savedDetails!=null){
                savedDetails.put("dodgeSweepError",error.toString());
                finish(c,TestBatch.Outcome.ERROR,objectiveRoute?"OBJECTIVE_ROUTE_ERROR":"DODGE_SWEEP_ERROR",savedDetails);
            }else finish(c,TestBatch.Outcome.ERROR,phase==3?"SHADOW_WORKER_ERROR":"SNAPSHOT_CAPTURE_ERROR",Map.of("error",error.toString(),"phase",phase));
        }
    }
    private void spawnImpactFixtures(CreativeTestContext c){
        c.command("/effect clear @s");c.command("/effect give @s minecraft:absorption 120 0 true");c.command("/gamemode survival");
        for(int i=0;i<impactCases.size();i++){var test=impactCases.get(i);if(test.name().equals("player_armor_absorption"))continue;double z=-10.5+i*3;
            for(boolean owner:List.of(true,false)){UUID id=owner?test.owner():test.target();c.command("/summon minecraft:skeleton "+(owner?-10.5:-6.5)+" 4 "+z+" {UUID:"+PacketCombatScenario.uuidNbt(id)+",NoAI:1b,PersistenceRequired:1b,Tags:[\"fredo_impact\"],DeathLootTable:\"minecraft:empty\"}");}
            if(test.name().equals("armor")){c.command("/replaceitem entity "+test.target()+" armor.chest minecraft:iron_chestplate 1");c.command("/data merge entity "+test.target()+" {ArmorDropChances:[0f,0f,0f,0f]}");}
            if(test.name().equals("absorption"))c.command("/data merge entity "+test.target()+" {AbsorptionAmount:4.0f}");
            if(test.name().equals("invulnerable"))c.command("/data merge entity "+test.target()+" {Invulnerable:1b}");
        }
    }
    private void launchImpactFixtures(CreativeTestContext c){
        for(int i=0;i<impactCases.size();i++){var test=impactCases.get(i);if(test.name().equals("player_armor_absorption")){c.command("/summon minecraft:arrow -1.2 5 0.5 {Owner:"+PacketCombatScenario.uuidNbt(test.owner())+",Motion:[1.5d,0.0d,0.0d],damage:4.0d,Tags:[\"fredo_impact\"]}");continue;}c.command("/summon minecraft:arrow -7.8 5 "+(-10.5+i*3)+" {Owner:"+PacketCombatScenario.uuidNbt(test.owner())+",Motion:[1.5d,0.0d,0.0d],damage:2.0d,crit:"+(test.name().equals("critical")?"1b":"0b")+",Tags:[\"fredo_impact\"]}");}
    }
    private void release(CreativeTestContext c){if(passagePlanner!=null){passagePlanner.close();passagePlanner=null;}CombatObservedMobCapture.stop(observedServer);CombatMovementCapture.stop(observedServer);CombatArrowImpactCapture.stop(observedServer);CombatArrowLaunchCapture.stop(observedServer);CombatArrowStepCapture.stop(observedServer);observedServer=null;if(worker!=null){worker.close();worker=null;}if(pause!=null && c.client.currentScreen==pause)c.client.openScreen(null);pause=null;}
    private void finish(CreativeTestContext c,TestBatch.Outcome result,String reason,Map<String,?> details){release(c);c.complete(result,reason,details);}
    @Override public void close(CreativeTestContext c){closed=true;release(c);}
}
