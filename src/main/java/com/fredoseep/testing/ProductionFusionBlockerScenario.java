package com.fredoseep.testing;

import com.fredoseep.combat.ArrowTickCollision;
import com.fredoseep.combat.MobAvoidance;
import com.fredoseep.combat.RouteBodyPolicy;
import com.fredoseep.combat.RouteMeleeObservation;
import com.fredoseep.excutor.BotEngine;
import com.fredoseep.excutor.PathExecutor;
import com.fredoseep.mixin.LiveDodgePlayerReadAccess;
import com.fredoseep.motion.MotionDebug;
import com.fredoseep.motion.MotionState;
import com.fredoseep.motion.sim.FusionRuntime;
import com.fredoseep.motion.sim.RuntimeGroundMotion;
import net.minecraft.block.Blocks;
import net.minecraft.entity.mob.HostileEntity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RayTraceContext;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Sets up real terrain/entities with vanilla commands, then observes the ordinary route executor. */
public final class ProductionFusionBlockerScenario implements CreativeWorldScenario {
    private enum Phase { LOAD, BUILD, ROUTE }
    private enum Layout { OPEN_FLOOR, SEALED_CORRIDOR, AIRBORNE_STEP, ARMED_ARCHER_CORRIDOR, ACTIVE_MELEE_DETOUR, LIVE_ARROW_CROSSING }
    private enum ArrowProfile {
        BASELINE(7, 0, 4.25, 6),
        NEAR_OPPOSITE(5, 0, -2.75, 6),
        FAR_CROSSING(10, 0, 7.25, 9),
        FRONT_DIAGONAL(8, 3.5, -4.25, 6);

        final int flightTicks, arenaHalfWidth;
        final double forwardOffset, sideOffset;

        ArrowProfile(int flightTicks, double forwardOffset, double sideOffset, int arenaHalfWidth) {
            this.flightTicks = flightTicks;
            this.forwardOffset = forwardOffset;
            this.sideOffset = sideOffset;
            this.arenaHalfWidth = arenaHalfWidth;
        }
    }
    private static final ArrowProfile[] ARROW_PROFILES = ArrowProfile.values();
    private ArrowProfile arrowProfile = ArrowProfile.BASELINE;
    private enum ArrowSequence {
        SINGLE(null, 0), OVERLAP(ArrowProfile.NEAR_OPPOSITE, 3), STAGGERED(ArrowProfile.FRONT_DIAGONAL, 11);
        final ArrowProfile followUp;
        final int firstDodgeFrames;

        ArrowSequence(ArrowProfile followUp, int firstDodgeFrames) {
            this.followUp = followUp;
            this.firstDodgeFrames = firstDodgeFrames;
        }
    }
    private enum ArrowTerrain { OPEN, CHOKE, STEP }
    private int chokeStart = 3, chokeEnd = 10, chokeHalfWidth = 1, stepRiseX = STEP_X;
    private int secondShotEarliestFrame = -1;
    private boolean mirrorShot, noServerSnapshot, sawUnconfirmedArrowPlan, allowAirborneFirstShot;
    private final Map<String, Integer> firstShotRejects = new LinkedHashMap<>();
    private final Map<String, Integer> secondShotRejects = new LinkedHashMap<>();
    private ArrowSequence arrowSequence = ArrowSequence.SINGLE;
    private ArrowTerrain arrowTerrain = ArrowTerrain.OPEN;
    private int firstShotWindows, secondShotWindows;
    private boolean traversedArrowTerrain;
    private int stepAimWindows;
    private double secondShotX;
    private record ArrowShot(Vec3d origin, Vec3d velocity, List<Double> impacts, int threateningPhases) {}
    private static final int REPLAY_X = -250, REPLAY_Z = -122;
    private final boolean arrowReplay;
    private final Layout[] layouts;
    private static final int Y = 230, GOAL_X = 13, BLOCKER_X = 6, STEP_X = 5;
    private static final int STEP_REPLAY_GOAL_X = 25;
    private record StepWindow(int firstFrame, int landingFrame) {
        boolean contains(int frame) { return frame >= firstFrame && frame <= landingFrame; }
    }
    private static final long CASE_TIMEOUT_NS = 120_000_000_000L;
    private final List<Map<String, Object>> results = new ArrayList<>();
    private final List<Map<String, Object>> events = new ArrayList<>();
    private PathExecutor path;
    private Phase phase;
    private BlockPos goal;
    private int x, z, trial, logged;
    private UUID blocker;
    private long deadline, failureSerial;
    private boolean ownsRoute, policyChanged, spawnSent, sawBlocker, overlapSeen, verifiedGroundedBrake;
    private String status, reason, rejection;
    private int waits, replans, airborneWaits, airborneSamples;
    private boolean blockerBurning, softBodyPass;
    private int meleeThreatsSeen, meleeReplans, meleePlanRejects;
    private boolean meleeFixtureModeled, currentPlanModelsFixture;
    private RouteMeleeObservation fixtureMelee;
    private int arrowReplans, arrowPlanRejects;
    private boolean sawArrow, arrowThreatDetected, arrowFixtureModeled, currentPlanModelsArrow, arrowPlanComplete;
    private double arrowImpactTicks;
    private UUID secondArrow;
    private boolean secondArrowLaunched, secondArrowThreat, secondArrowModeled;
    private int replansAtSecondLaunch;
    private boolean secondArrowReplanned, secondArrowThreatAirborne;
    private record ArrowReadiness(long serverTick, int joinProtectionTicks, int damageCooldownTicks) {}
    private CompletableFuture<ArrowReadiness> arrowReadinessQuery;
    private ArrowReadiness arrowReadiness;
    private CompletableFuture<Boolean> arrowVerdictFence;
    private boolean waitingForArrowReadiness;
    private Vec3d blockerPosition;
    private boolean airborneWaitPending, verifiedAirborneRecovery;
    private boolean productionStarted, productionBlocked, usedFallback;
    private float initialHealth;
    private double maxSide;

    public ProductionFusionBlockerScenario() { this(false); }

    ProductionFusionBlockerScenario(boolean arrowReplay) {
        this.arrowReplay = arrowReplay;
        layouts = arrowReplay ? new Layout[]{Layout.LIVE_ARROW_CROSSING} : Layout.values();
    }

    @Override public String name() {
        return arrowReplay ? CreativeWorldTestRunner.FUSION_ARROW_REPLAY : "fusion_blocker";
    }
    @Override public boolean tickWhilePaused() { return true; }

    @Override public void start(CreativeTestContext c) {
        path = BotEngine.getInstance().getModule(PathExecutor.class);
        if (path == null || !PathExecutor.USE_ACTION_PLANNER || !RuntimeGroundMotion.enabled() || !FusionRuntime.enabled()) {
            c.complete(TestBatch.Outcome.ERROR, "PRODUCTION_FUSION_DISABLED", Map.of());
            return;
        }
        if (!MobAvoidance.isEnabled()) {
            MobAvoidance.setEnabled(true);
            policyChanged = true;
        }
        if (arrowReplay) {
            int testIndex = c.round - 1;
            if (testIndex < ARROW_PROFILES.length) {
                arrowProfile = ARROW_PROFILES[testIndex];
            } else if (testIndex < 10) {
                arrowSequence = testIndex % 2 == 0 ? ArrowSequence.OVERLAP : ArrowSequence.STAGGERED;
                if (testIndex >= 6) arrowTerrain = testIndex < 8 ? ArrowTerrain.CHOKE : ArrowTerrain.STEP;
            } else if (testIndex == 10) {
                arrowTerrain = ArrowTerrain.CHOKE;
                arrowSequence = ArrowSequence.OVERLAP;
                chokeStart = 4;
                chokeEnd = 14;
                chokeHalfWidth = 2;
                secondShotEarliestFrame = 6;
                mirrorShot = true;
                allowAirborneFirstShot = true;
            } else if (testIndex == 11) {
                arrowTerrain = ArrowTerrain.STEP;
                arrowSequence = ArrowSequence.STAGGERED;
                stepRiseX = 7;
                secondShotEarliestFrame = 8;
                mirrorShot = true;
            } else {
                noServerSnapshot = true;
            }
        }
        x = arrowReplay ? REPLAY_X : c.client.player.getBlockPos().getX();
        z = arrowReplay ? REPLAY_Z : c.client.player.getBlockPos().getZ();
        c.command("/gamerule doMobSpawning false");
        c.command("/gamerule naturalRegeneration false");
        c.command("/gamerule doDaylightCycle false");
        c.command("/time set midnight");
        c.command("/weather clear");
        c.command("/clear @s");
        if (arrowReplay) {
            c.event("production_fusion_arrow_replay", Map.of("blockX", x, "floorY", Y, "blockZ", z,
                    "arrowProfile", arrowProfile.name(), "arrowSequence", arrowSequence.name(),
                    "arrowTerrain", arrowTerrain.name(), "reference", "v259 arrow regression",
                    "secondShotEarliestFrame", secondShotFrame(), "mirrorShot", mirrorShot,
                    "withoutServerSnapshot", noServerSnapshot));
            // Load the same arena even if vanilla varies the first spawn point.
            c.command("/tp @s " + (x + .5) + " " + (Y + 8) + " " + (z + .5) + " -90 0");
        }
        prepare(c);
    }

    private void prepare(CreativeTestContext c) {
        phase = Phase.LOAD;
        deadline = System.nanoTime() + CASE_TIMEOUT_NS;
        blocker = UUID.randomUUID();
        events.clear();
        logged = waits = replans = airborneWaits = airborneSamples = 0;
        blockerBurning = softBodyPass = false;
        meleeThreatsSeen = meleeReplans = meleePlanRejects = 0;
        meleeFixtureModeled = currentPlanModelsFixture = false;
        fixtureMelee = layout() == Layout.ACTIVE_MELEE_DETOUR ? new RouteMeleeObservation() : null;
        blockerPosition = null;
        arrowReplans = arrowPlanRejects = 0;
        sawArrow = arrowThreatDetected = arrowFixtureModeled = currentPlanModelsArrow = arrowPlanComplete = false;
        arrowImpactTicks = -1;
        secondArrow = arrowSequence == ArrowSequence.SINGLE ? null : UUID.randomUUID();
        secondArrowLaunched = secondArrowThreat = secondArrowModeled = false;
        replansAtSecondLaunch = 0;
        secondArrowReplanned = secondArrowThreatAirborne = false;
        sawUnconfirmedArrowPlan = false;
        firstShotWindows = secondShotWindows = stepAimWindows = 0;
        firstShotRejects.clear();
        secondShotRejects.clear();
        traversedArrowTerrain = false;
        secondShotX = Double.NaN;
        arrowReadinessQuery = null;
        arrowReadiness = null;
        arrowVerdictFence = null;
        waitingForArrowReadiness = false;
        airborneWaitPending = verifiedAirborneRecovery = false;
        goal = new BlockPos(x + goalOffset(), floorY(goalOffset()), z);
        spawnSent = sawBlocker = productionStarted = productionBlocked = usedFallback = overlapSeen = verifiedGroundedBrake = false;
        status = reason = rejection = null;
        maxSide = 0;
        c.phase("Fusion 堵路：" + layout() + "，等待场地区块");
    }

    @Override public void tick(CreativeTestContext c) {
        flush(c);
        if (c.done() || !CreativeWorldTestRunner.isActive()) return;
        if (System.nanoTime() > deadline) {
            finishCase(c, TestBatch.Outcome.ERROR, "TIMEOUT_" + phase);
            return;
        }
        if (c.client.isPaused()) return;
        if (phase == Phase.LOAD) {
            if (!loaded(c)) return;
            build(c);
        } else if (phase == Phase.BUILD) {
            var player = c.client.player;
            if (player.abilities.creativeMode || !player.isOnGround()
                    || Math.abs(player.getX() - (x + .5)) > .25 || Math.abs(player.getY() - Y) > .1
                    || Math.abs(player.getZ() - (z + .5)) > .25
                    || !ready(c)) return;
            if (layout() == Layout.ARMED_ARCHER_CORRIDOR || layout() == Layout.ACTIVE_MELEE_DETOUR) {
                if (!spawnSent) {
                    summon(c, new Vec3d(x + BLOCKER_X + .5, Y, z + .5));
                    return;
                }
                if (blockers(c).stream().noneMatch(RouteBodyPolicy::softContact)) return;
                sawBlocker = true;
                if (fixtureMelee != null) {
                    var attacker = fixtureMelee.sample(c.client).stream().filter(e -> blocker.equals(e.id())).findFirst().orElse(null);
                    if (attacker == null) return;
                    c.event("production_fusion_melee_fixture", Map.of("entity", blocker.toString(),
                            "cooldown", attacker.meleeCooldown(), "reach", Math.sqrt(attacker.meleeReachSquared())));
                }
            }
            if (layout() == Layout.LIVE_ARROW_CROSSING && !arrowReady(c)) return;
            initialHealth = player.getHealth();
            failureSerial = path.getSearchFailureSerial();
            phase = Phase.ROUTE;
            ownsRoute = true;
            c.phase("Fusion 堵路：" + layout() + "，执行正式路线");
            if (!path.trySetGoal(goal, "production fusion blocker test")) {
                finishCase(c, TestBatch.Outcome.ERROR, "PRODUCTION_GOAL_REJECTED");
            }
        } else {
            runRoute(c);
        }
    }

    private boolean arrowReady(CreativeTestContext c) {
        var server = c.client.getServer();
        if (server == null) {
            finishCase(c, TestBatch.Outcome.ERROR, "ARROW_FIXTURE_REQUIRES_INTEGRATED_SERVER");
            return false;
        }
        if (!waitingForArrowReadiness) {
            waitingForArrowReadiness = true;
            c.phase("Fusion 堵路：等待服务端进服保护结束");
        }
        if (arrowReadinessQuery != null) {
            if (!arrowReadinessQuery.isDone()) return false;
            ArrowReadiness sample = arrowReadinessQuery.join();
            arrowReadinessQuery = null;
            if (sample != null && sample.joinProtectionTicks() <= 0 && sample.damageCooldownTicks() <= 0) {
                arrowReadiness = sample;
                c.event("production_fusion_arrow_ready", Map.of("serverWorldTick", sample.serverTick(),
                        "joinInvulnerabilityTicks", sample.joinProtectionTicks(), "damageCooldownTicks", sample.damageCooldownTicks()));
                return true;
            }
        }
        UUID id = c.client.player.getUuid();
        var dimension = c.world.getRegistryKey();
        arrowReadinessQuery = server.submit(() -> {
            var player = server.getPlayerManager().getPlayer(id);
            if (player == null || !player.world.getRegistryKey().equals(dimension)
                    || !player.isAlive() || player.abilities.invulnerable) return null;
            return new ArrowReadiness(player.world.getTime(),
                    ((LiveDodgePlayerReadAccess) player).fredobot$getJoinInvulnerabilityTicks(), player.timeUntilRegen);
        });
        return false;
    }

    private int arenaHalfWidth() { return layout() == Layout.LIVE_ARROW_CROSSING ? arrowProfile.arenaHalfWidth : 6; }

    private boolean loaded(CreativeTestContext c) {
        int halfWidth = arenaHalfWidth();
        for (int cx = (x - 3) >> 4; cx <= (x + arenaEndOffset()) >> 4; cx++) {
            for (int cz = (z - halfWidth) >> 4; cz <= (z + halfWidth) >> 4; cz++) {
                if (!c.world.getChunkManager().isChunkLoaded(cx, cz)) return false;
            }
        }
        return true;
    }

    private void build(CreativeTestContext c) {
        // High altitude isolates fixture collisions from normal terrain.
        int halfWidth = arenaHalfWidth();
        int arenaEnd = arenaEndOffset();
        fill(c, -3, -1, -halfWidth, arenaEnd, 6, halfWidth, "air");
        fill(c, -3, -1, -halfWidth, arenaEnd, -1, halfWidth, "bedrock");
        if (hasStep()) fill(c, stepRiseX, 0, -halfWidth, arenaEnd, 0, halfWidth, "bedrock");
        if (arrowTerrain == ArrowTerrain.CHOKE) {
            int wall = chokeHalfWidth + 1;
            fill(c, chokeStart, 0, -halfWidth, chokeEnd, 3, -wall, "bedrock");
            fill(c, chokeStart, 0, wall, chokeEnd, 3, halfWidth, "bedrock");
        }
        if (sealed()) {
            fill(c, -2, 0, -1, 15, 2, -1, "bedrock");
            fill(c, -2, 0, 1, 15, 2, 1, "bedrock");
            fill(c, -2, 2, 0, 15, 2, 0, "bedrock");
            fill(c, -2, 0, 0, -2, 1, 0, "bedrock");
            fill(c, 15, 0, 0, 15, 1, 0, "bedrock");
        }
        c.command("/gamemode survival");
        c.command("/tp @s " + (x + .5) + " " + Y + " " + (z + .5) + " -90 0");
        phase = Phase.BUILD;
        c.phase("Fusion 堵路：" + layout() + "，确认场地和落地");
    }

    private void fill(CreativeTestContext c,int ax,int ay,int az,int bx,int by,int bz,String block) {
        c.command("/fill " + (x + ax) + " " + (Y + ay) + " " + (z + az)
                + " " + (x + bx) + " " + (Y + by) + " " + (z + bz) + " minecraft:" + block);
    }

    private boolean ready(CreativeTestContext c) {
        for (int i = 0; i <= goalOffset(); i++) {
            BlockPos p = new BlockPos(x + i, floorY(i), z);
            if (!c.world.getBlockState(p.down()).isOf(Blocks.BEDROCK)
                    || !c.world.getBlockState(p).isAir() || !c.world.getBlockState(p.up()).isAir()) return false;
            if (arrowTerrain == ArrowTerrain.CHOKE && i >= chokeStart && i <= chokeEnd) {
                for (int side = -chokeHalfWidth; side <= chokeHalfWidth; side++) {
                    if (!c.world.getBlockState(p.add(0, 0, side)).isAir()
                            || !c.world.getBlockState(p.add(0, 1, side)).isAir()) return false;
                }
                for (int side : new int[]{-1, 1}) {
                    int wall = side * (chokeHalfWidth + 1);
                    if (!c.world.getBlockState(p.add(0, 0, wall)).isOf(Blocks.BEDROCK)
                            || !c.world.getBlockState(p.add(0, 3, wall)).isOf(Blocks.BEDROCK)) return false;
                }
            }
            if (sealed() && (!c.world.getBlockState(p.north()).isOf(Blocks.BEDROCK)
                    || !c.world.getBlockState(p.south()).isOf(Blocks.BEDROCK)
                    || !c.world.getBlockState(p.up(2)).isOf(Blocks.BEDROCK))) return false;
        }
        return true;
    }

    private void runRoute(CreativeTestContext c) {
        var player = c.client.player;
        maxSide = Math.max(maxSide, Math.abs(player.getZ() - (z + .5)));
        if (!spawnSent && productionStarted && status == null && !usedFallback) {
            if (layout() == Layout.LIVE_ARROW_CROSSING) {
                launchCrossingArrow(c, arrowProfile, blocker, false);
            } else if (layout() == Layout.AIRBORNE_STEP) {
                if (!player.isOnGround() && player.getY() > Y + .1 && MotionDebug.executing()) {
                    MotionState target = onStepAfterLanding(player.getX());
                    if (target == null && airborneSamples++ < 24) {
                        c.event("production_fusion_airborne_probe", Map.of(
                                "player", player.getPos().toString(), "velocity", player.getVelocity().toString(),
                                "frame", MotionDebug.index(), "planned", MotionDebug.frames().stream()
                                        .skip(MotionDebug.index()).limit(20).map(f -> f.after()).toList()));
                    }
                    if (target != null) {
                        c.event("production_fusion_airborne_fixture", Map.of(
                                "player", player.getPos().toString(), "velocity", player.getVelocity().toString(),
                                "frame", MotionDebug.index(), "predictedBlocker", target));
                        summon(c, new Vec3d(target.x(), Y + 1, target.z()));
                    }
                }
            } else if (player.getX() >= x + 1.25) {
                summon(c, new Vec3d(x + BLOCKER_X + .5, Y, z + .5));
            }
        }
        if (layout() == Layout.LIVE_ARROW_CROSSING) {
            switch (arrowTerrain) {
                case CHOKE -> traversedArrowTerrain |= player.getX() >= x + chokeStart + 1
                        && player.getX() <= x + chokeEnd && Math.abs(player.getZ() - (z + .5)) < chokeHalfWidth + .5
                        && Math.abs(player.getY() - Y) < 1.5;
                case STEP -> traversedArrowTerrain |= player.isOnGround() && player.getX() >= x + stepRiseX
                        && Math.abs(player.getY() - (Y + 1)) < .12;
                case OPEN -> { }
            }
            if (spawnSent && secondArrow != null && !secondArrowLaunched && arrowPlanComplete
                    && status == null && !usedFallback && MotionDebug.index() >= secondShotFrame()) {
                launchCrossingArrow(c, arrowSequence.followUp, secondArrow, true);
            }
            if (spawnSent && !sawArrow) {
                var arrows = c.world.getEntities(ArrowEntity.class,
                        player.getBoundingBox().expand(24), e -> blocker.equals(e.getUuid()));
                if (!arrows.isEmpty()) {
                    var arrow = arrows.get(0);
                    sawArrow = true;
                    c.event("production_fusion_arrow_seen", Map.of("entity", blocker.toString(),
                            "position", arrow.getPos().toString(), "velocity", arrow.getVelocity().toString()));
                }
            }
        } else if (spawnSent) {
            for (var mob : blockers(c)) {
                sawBlocker = true;
                blockerBurning |= mob.isOnFire();
                overlapSeen |= player.getBoundingBox().intersects(mob.getBoundingBox());
            }
        }
        boolean liveArrow = layout() == Layout.LIVE_ARROW_CROSSING;
        if (liveArrow && (FusionArrowTimingProbe.serverContactTick(blocker) >= 0
                || FusionArrowTimingProbe.serverContactTick(secondArrow) >= 0)) {
            // Let the usual result arrive so the trace can include knockback, damage and route status.
            // A fallback already ends this attempt.
            if (status != null || usedFallback) {
                finishCase(c, TestBatch.Outcome.MISMATCH,
                        FusionArrowTimingProbe.serverContactTick(blocker) >= 0
                                ? "ARROW_FIXTURE_SERVER_CONTACT" : "SECOND_ARROW_SERVER_CONTACT");
                return;
            }
        }
        if (usedFallback) {
            finishCase(c, TestBatch.Outcome.MISMATCH, "UNEXPECTED_BACKEND_FALLBACK");
            return;
        }
        if (status == null) return;
        if (liveArrow && "COMPLETE".equals(status) && spawnSent) {
            // Let the server finish outstanding work before declaring no contact.
            if (arrowVerdictFence == null) {
                arrowVerdictFence = c.client.getServer().submit(() -> Boolean.TRUE);
                return;
            }
            if (!arrowVerdictFence.isDone()) return;
            arrowVerdictFence.join();
        }
        boolean observed = productionStarted && spawnSent && sawBlocker && waits > 0 && replans > 0;
        boolean nearGoal = Math.abs(player.getY() - goal.getY()) < .25
                && Math.hypot(player.getX() - (goal.getX() + .5), player.getZ() - (goal.getZ() + .5)) < .85;
        boolean cleanNoRoute = rejection != null && switch (rejection) {
            case "FUSION_ENTITY_DETOUR_FAILED: EXHAUSTED",
                 "FUSION_ENTITY_DETOUR_FAILED: STATE_LIMIT",
                 "FUSION_ENTITY_DETOUR_FAILED: TIME_LIMIT" -> true;
            default -> false;
        };
        boolean pass = layout() == Layout.ARMED_ARCHER_CORRIDOR
                ? productionStarted && sawBlocker && softBodyPass && waits == 0 && replans == 0
                    && "COMPLETE".equals(status) && nearGoal && player.getHealth() >= initialHealth && !blockerBurning
                : layout() == Layout.ACTIVE_MELEE_DETOUR
                    ? productionStarted && sawBlocker && (meleeFixtureModeled && meleePlanRejects > 0
                            || meleeThreatsSeen > 0 && meleeReplans > 0)
                        && waits == 0 && "COMPLETE".equals(status) && nearGoal && maxSide > .75
                        && player.getHealth() >= initialHealth
                : layout() == Layout.LIVE_ARROW_CROSSING
                    ? productionStarted && spawnSent && sawArrow && arrowThreatDetected && arrowReplans > 0
                        && arrowFixtureModeled && arrowPlanComplete && arrowReadiness != null
                        && FusionArrowTimingProbe.sawServerArrow(blocker)
                        && FusionArrowTimingProbe.serverContactTick(blocker) < 0 && secondArrowPassed()
                        && (arrowTerrain == ArrowTerrain.OPEN || traversedArrowTerrain)
                        && (!noServerSnapshot || sawUnconfirmedArrowPlan)
                        && "COMPLETE".equals(status) && nearGoal && player.getHealth() >= initialHealth
                : observed && !overlapSeen && verifiedGroundedBrake && switch (layout()) {
            case OPEN_FLOOR -> "COMPLETE".equals(status) && nearGoal && maxSide > .55;
            case SEALED_CORRIDOR -> "FAILED".equals(status) && productionBlocked && !nearGoal
                    && cleanNoRoute && path.getSearchFailureSerial() > failureSerial && !path.isBusy();
            case AIRBORNE_STEP -> verifiedAirborneRecovery && "COMPLETE".equals(status) && nearGoal;
            case ARMED_ARCHER_CORRIDOR, ACTIVE_MELEE_DETOUR, LIVE_ARROW_CROSSING -> false;
        };
        String result = pass ? switch (layout()) {
            case OPEN_FLOOR -> "PRODUCTION_FUSION_DETOURED";
            case SEALED_CORRIDOR -> "PRODUCTION_FUSION_STOPPED_NO_BYPASS";
            case AIRBORNE_STEP -> "PRODUCTION_FUSION_AIRBORNE_RECOVERED";
            case ARMED_ARCHER_CORRIDOR -> "ARMED_ARCHER_PASSED_WITHOUT_BODY_BLOCK";
            case ACTIVE_MELEE_DETOUR -> "MELEE_REACH_DETOURED";
            case LIVE_ARROW_CROSSING -> noServerSnapshot ? "UNCONFIRMED_ARROW_REPLANNED_WITHOUT_DAMAGE"
                    : secondArrow == null ? "LIVE_ARROW_REPLANNED_WITHOUT_DAMAGE"
                    : "TWO_LIVE_ARROWS_REPLANNED_WITHOUT_DAMAGE";
        } : layout() == Layout.ARMED_ARCHER_CORRIDOR ? "ARMED_ARCHER_PASS_EXPECTATION_NOT_MET"
                : layout() == Layout.ACTIVE_MELEE_DETOUR ? "MELEE_REACH_EXPECTATION_NOT_MET"
                : layout() == Layout.LIVE_ARROW_CROSSING ? arrowFailure(c)
                : overlapSeen ? "PRODUCTION_FUSION_BLOCKER_OVERLAP"
                : layout() == Layout.AIRBORNE_STEP && !spawnSent ? "AIRBORNE_FIXTURE_NOT_TRIGGERED"
                : layout() == Layout.AIRBORNE_STEP && airborneWaits == 0 ? "BLOCKER_NOT_DETECTED_IN_AIR"
                : "PRODUCTION_FUSION_EXPECTATION_NOT_MET";
        finishCase(c, pass ? TestBatch.Outcome.PASS : TestBatch.Outcome.MISMATCH, result);
    }

    private void launchCrossingArrow(CreativeTestContext c, ArrowProfile profile, UUID arrow, boolean followUp) {
        var player = c.client.player;
        double minLaunchX = arrowTerrain == ArrowTerrain.CHOKE ? chokeStart - 1.25 : 1.25;
        boolean firstStepShot = arrowTerrain == ArrowTerrain.STEP && !followUp;
        // Wide choke routes can already be sprint-jumping when the shot window opens.
        boolean requireGrounded = !followUp && !firstStepShot && !allowAirborneFirstShot;
        if (!MotionDebug.executing()) {
            rejectShot(followUp, "MOTION_NOT_EXECUTING");
            return;
        }
        if ((firstStepShot && traversedArrowTerrain) || player.getX() < x + minLaunchX
                || player.getX() > x + goalOffset() - (arrowTerrain == ArrowTerrain.OPEN ? 4 : 2)) {
            rejectShot(followUp, "OUTSIDE_LAUNCH_RANGE");
            return;
        }
        if (requireGrounded && !player.isOnGround()) {
            rejectShot(followUp, "PLAYER_AIRBORNE");
            return;
        }
        var frames = MotionDebug.frames();
        int index = MotionDebug.index();
        int flightTicks = profile.flightTicks;
        int firstAim = index + flightTicks - 2, lastAim = index + flightTicks + 1;
        if (index < 0 || firstAim < 0 || lastAim + 1 >= frames.size()) {
            rejectShot(followUp, "INSUFFICIENT_AIM_FRAMES");
            return;
        }
        if (requireGrounded && !frames.get(index).after().grounded()) {
            rejectShot(followUp, "ROUTE_FRAME_AIRBORNE");
            return;
        }
        StepWindow stepWindow = null;
        if (firstStepShot) {
            stepWindow = upcomingStepWindow(index);
            if (stepWindow == null) {
                rejectShot(followUp, "STEP_WINDOW_MISSING");
                return;
            }
            firstAim = Math.max(firstAim, stepWindow.firstFrame());
            lastAim = Math.min(lastAim, stepWindow.landingFrame());
            if (firstAim > lastAim) {
                rejectShot(followUp, "STEP_WINDOW_OUTSIDE_AIM_FRAMES");
                return;
            }
            stepAimWindows++;
        }
        // Allow for command delivery by aiming between the nearby planned player frames.
        MotionState early = frames.get(firstAim).after(), late = frames.get(lastAim).after();
        double minFeet = Double.POSITIVE_INFINITY, maxFeet = Double.NEGATIVE_INFINITY;
        for (int i = firstAim; i <= lastAim; i++) {
            double y = frames.get(i).after().y();
            minFeet = Math.min(minFeet, y);
            maxFeet = Math.max(maxFeet, y);
        }
        if (maxFeet - minFeet > 1.3) {
            rejectShot(followUp, "AIM_HEIGHT_SPAN");
            return;
        }
        if (arrowTerrain == ArrowTerrain.OPEN && !followUp
                && (Math.abs(early.z() - (z + .5)) > .6 || Math.abs(late.z() - (z + .5)) > .6)) {
            rejectShot(followUp, "AIM_OFF_CENTER");
            return;
        }
        double aimX = (early.x() + late.x()) * .5, aimZ = (early.z() + late.z()) * .5;
        if (arrowTerrain == ArrowTerrain.CHOKE && (aimX < x + chokeStart || aimX >= x + chokeEnd + 1)) {
            rejectShot(followUp, "AIM_OUTSIDE_CHOKE");
            return;
        }
        double vx = firstAim == lastAim ? late.vx() : (late.x() - early.x()) / (lastAim - firstAim);
        double travel = 0, drag = 1;
        for (int i = 0; i < flightTicks; i++) { travel += drag; drag *= .99F; }
        Vec3d origin = new Vec3d(aimX - vx * travel + profile.forwardOffset,
                (minFeet + maxFeet) * .5 + .9, aimZ + profile.sideOffset);
        Vec3d velocity = new Vec3d(vx - profile.forwardOffset / travel, 0, -profile.sideOffset / travel);
        List<Double> nominalImpacts;
        if (arrowTerrain != ArrowTerrain.OPEN) {
            if (followUp) secondShotWindows++; else firstShotWindows++;
            boolean requireApproach = followUp && arrowTerrain == ArrowTerrain.STEP
                    && arrowSequence == ArrowSequence.OVERLAP;
            ArrowShot shot = terrainShot(c, aimX, origin.y, aimZ, vx, travel, profile, index, stepWindow, requireApproach);
            if (shot == null) {
                rejectShot(followUp, "NO_TERRAIN_SHOT");
                return;
            }
            origin = shot.origin();
            velocity = shot.velocity();
            nominalImpacts = shot.impacts();
        } else {
            if (!c.world.getBlockState(new BlockPos(origin.x, origin.y, origin.z)).isAir()) {
                rejectShot(followUp, "ORIGIN_OBSTRUCTED");
                return;
            }
            nominalImpacts = routeImpacts(c, origin, velocity, index, null);
            // Preserve the flat regression setup, including the original baseline shot.
            if (profile != ArrowProfile.BASELINE && nominalImpacts.stream().noneMatch(t -> t >= 0)) {
                rejectShot(followUp, "NO_ROUTE_INTERCEPT");
                return;
            }
        }
        if (followUp) {
            secondArrowLaunched = true;
            secondShotX = player.getX();
            replansAtSecondLaunch = arrowReplans;
        } else {
            spawnSent = true;
            blockerPosition = origin;
        }
        c.event("production_fusion_arrow_launch", Map.ofEntries(
                Map.entry("entity", arrow.toString()), Map.entry("ordinal", followUp ? 2 : 1),
                Map.entry("frame", index), Map.entry("replansAtLaunch", arrowReplans),
                Map.entry("origin", origin.toString()), Map.entry("velocity", velocity.toString()),
                Map.entry("targetX", aimX), Map.entry("targetY", origin.y), Map.entry("targetZ", aimZ),
                Map.entry("arrowTerrain", arrowTerrain.name()),
                Map.entry("player", player.getPos().toString()), Map.entry("grounded", player.isOnGround()),
                Map.entry("arrowProfile", profile.name()), Map.entry("aimFlightTicks", flightTicks),
                Map.entry("distanceToPlayer", Math.sqrt(origin.squaredDistanceTo(player.getPos()))),
                Map.entry("routeImpactByDelay0To2", nominalImpacts),
                Map.entry("stepContactWindow", stepWindow == null ? List.of()
                        : List.of(stepWindow.firstFrame(), stepWindow.landingFrame())),
                Map.entry("remainingRouteFrames", frames.size() - index)));
        FusionArrowTimingProbe.arm(arrow, player.getUuid());
        c.command("/summon minecraft:arrow " + origin.x + " " + origin.y + " " + origin.z
                + " {UUID:[I;" + uuidInts(arrow) + "],NoGravity:1b,Motion:["
                + velocity.x + "d,0.0d," + velocity.z + "d],damage:3.0d}");
    }

    private void rejectShot(boolean followUp, String reason) {
        (followUp ? secondShotRejects : firstShotRejects).merge(reason, 1, Integer::sum);
    }

    private StepWindow upcomingStepWindow(int index) {
        var frames = MotionDebug.frames();
        int airborneStart = -1;
        for (int i = index; i < Math.min(frames.size(), index + 20); i++) {
            MotionState state = frames.get(i).after();
            if (!state.grounded()) {
                if (airborneStart < 0) airborneStart = i;
            } else {
                if (state.x() >= x + stepRiseX - .30 && Math.abs(state.y() - (Y + 1)) < .12)
                    return airborneStart < 0 ? null : new StepWindow(airborneStart, i);
                airborneStart = -1;
            }
        }
        return null;
    }

    /** Pick a launch position with a clear shot at the current route across command delivery phases. */
    private ArrowShot terrainShot(CreativeTestContext c, double aimX, double aimY, double aimZ,
                                  double routeVx, double travel, ArrowProfile profile, int index, StepWindow stepWindow,
                                  boolean requireApproach) {
        double side = Math.copySign(1.30, profile.sideOffset) * (mirrorShot ? -1 : 1);
        double[] sides = requireApproach ? new double[]{side, -side, side * 2, -side * 2, side * 3, -side * 3}
                : new double[]{side, -side, side * .55, -side * .55};
        ArrowShot best = null;
        for (double forward : new double[]{profile.forwardOffset, 3.25, -2.75, 0}) {
            for (double sideOffset : sides) {
                double sourceZ = aimZ + sideOffset;
                if (arrowTerrain == ArrowTerrain.CHOKE)
                    sourceZ = Math.max(z - chokeHalfWidth + .22, Math.min(z + chokeHalfWidth + .78, sourceZ));
                Vec3d origin = new Vec3d(aimX - routeVx * travel + forward, aimY, sourceZ);
                if (origin.x < x - 2 || origin.x >= x + arenaEndOffset()
                        || origin.squaredDistanceTo(c.client.player.getPos()) < 1.6 * 1.6
                        || !c.world.getBlockState(new BlockPos(origin.x, origin.y, origin.z)).isAir()) continue;
                Vec3d velocity = new Vec3d((aimX - origin.x) / travel, 0, (aimZ - sourceZ) / travel);
                // Trace along the straight, gravity-free shot once. Contact after a wall doesn't count.
                Vec3d end = origin.add(velocity.multiply(16));
                var wall = c.world.rayTrace(new RayTraceContext(origin, end, RayTraceContext.ShapeType.COLLIDER,
                        RayTraceContext.FluidHandling.NONE, c.client.player));
                Vec3d wallPoint = wall.getType() == HitResult.Type.BLOCK ? wall.getPos() : null;
                List<Double> impacts = routeImpacts(c, origin, velocity, index, wallPoint);
                int threats = (int)impacts.stream().filter(t -> t >= 0).count();
                // Accept a transition shot only if its earliest contact in each threatening
                // command phase is in the same jump onto the upper floor.
                if (stepWindow != null && (threats < 2 || impacts.stream().anyMatch(
                        t -> t >= 0 && !stepWindow.contains(index + (int)Math.floor(t))))) continue;
                // These times include the command delay. Require two actual flight
                // ticks before contact, and a threat under at least two launch phases.
                if (requireApproach && (threats < 2 || !hasFlightLead(impacts))) continue;
                if (threats == 3) return new ArrowShot(origin, velocity, impacts, threats);
                if (threats > 0 && (best == null || threats > best.threateningPhases()))
                    best = new ArrowShot(origin, velocity, impacts, threats);
            }
        }
        return best;
    }

    private static boolean hasFlightLead(List<Double> impacts) {
        for (int delay = 0; delay < impacts.size(); delay++) {
            double impact = impacts.get(delay);
            if (impact >= 0 && impact - delay < 2.0) return false;
        }
        return true;
    }

    private static List<Double> routeImpacts(CreativeTestContext c, Vec3d origin, Vec3d velocity,
                                             int index, Vec3d wallPoint) {
        var player = c.client.player;
        double wallDistance = wallPoint == null ? Double.POSITIVE_INFINITY : origin.squaredDistanceTo(wallPoint);
        List<Double> impacts = new ArrayList<>(3);
        for (int delay = 0; delay <= 2; delay++)
            impacts.add(unmodifiedRouteImpact(player.getBoundingBox(), player.getPos(), origin, velocity,
                    index, delay, wallDistance));
        return impacts;
    }

    /** Diagnostic expectation against the still-unmodified route. -1 means no contact before terrain. */
    private static double unmodifiedRouteImpact(Box box, Vec3d player, Vec3d origin, Vec3d velocity,
                                                 int index, int delay, double wallDistance) {
        Vec3d source = origin;
        var frames = MotionDebug.frames();
        for (int tick = 0; tick < 16 && index + delay + tick < frames.size(); tick++) {
            int frame = index + delay + tick;
            MotionState after = frames.get(frame).after();
            Box beforeBox = frame == index ? box : routeBox(box, player, frames.get(frame - 1).after());
            Box afterBox = routeBox(box, player, after);
            Vec3d end = origin.add(velocity);
            double hit = ArrowTickCollision.firstHit(origin, end, beforeBox, afterBox);
            if (Double.isFinite(hit)
                    && source.squaredDistanceTo(origin.add(velocity.multiply(hit))) < wallDistance)
                return delay + tick + Math.min(hit, Math.nextDown(delay + tick + 1.0) - (delay + tick));
            if (source.squaredDistanceTo(end) >= wallDistance) break;
            origin = end;
            velocity = velocity.multiply(.99F);
        }
        return -1.0;
    }

    private static Box routeBox(Box box, Vec3d player, MotionState state) {
        return box.offset(state.x() - player.x, state.y() - player.y, state.z() - player.z);
    }

    private boolean secondArrowPassed() {
        return secondArrow == null || (secondArrowLaunched && secondArrowThreat && secondArrowModeled
                && secondArrowReplanned && FusionArrowTimingProbe.sawServerArrow(secondArrow)
                && FusionArrowTimingProbe.serverContactTick(secondArrow) < 0);
    }

    private String arrowFailure(CreativeTestContext c) {
        if (FusionArrowTimingProbe.serverContactTick(blocker) >= 0) return "ARROW_FIXTURE_SERVER_CONTACT";
        if (!spawnSent) return arrowTerrain == ArrowTerrain.STEP
                ? "STEP_TRANSITION_FIRST_ARROW_NOT_LAUNCHED" : "ARROW_FIXTURE_NOT_LAUNCHED";
        if (!FusionArrowTimingProbe.sawServerArrow(blocker)) return "ARROW_FIXTURE_NO_SERVER_SAMPLE";
        if (c.client.player.getHealth() < initialHealth) return "ARROW_FIXTURE_PLAYER_DAMAGED";
        if (!sawArrow) return "ARROW_FIXTURE_NOT_SEEN";
        if (!arrowThreatDetected) return "ARROW_FIXTURE_NOT_ON_PREDICTED_ROUTE";
        if (arrowReplans == 0) return "ARROW_REPLAN_NOT_REQUESTED";
        if (!arrowFixtureModeled) return "ARROW_REPLAN_SNAPSHOT_MISSING_FIXTURE";
        if (!arrowPlanComplete) return "ARROW_REPLAN_NO_COMPLETE_PATH";
        if (secondArrow != null) {
            if (FusionArrowTimingProbe.serverContactTick(secondArrow) >= 0) return "SECOND_ARROW_SERVER_CONTACT";
            if (!secondArrowLaunched) return "SECOND_ARROW_NOT_LAUNCHED";
            if (!FusionArrowTimingProbe.sawServerArrow(secondArrow)) return "SECOND_ARROW_NO_SERVER_SAMPLE";
            if (!secondArrowThreat) return "SECOND_ARROW_THREAT_NOT_TRIGGERED";
            if (!secondArrowReplanned) return "SECOND_ARROW_REPLAN_NOT_STARTED";
            if (!secondArrowModeled) return "SECOND_ARROW_NOT_IN_REPLAN";
        }
        if (noServerSnapshot && !sawUnconfirmedArrowPlan) return "ARROW_UNCONFIRMED_PLAN_NOT_OBSERVED";
        if ("COMPLETE".equals(status) && arrowTerrain != ArrowTerrain.OPEN && !traversedArrowTerrain)
            return "ARROW_TERRAIN_NOT_TRAVERSED";
        return "ARROW_REPLAN_EXECUTION_INCOMPLETE";
    }

    private static String uuidInts(UUID id) {
        long most = id.getMostSignificantBits(), least = id.getLeastSignificantBits();
        return (int)(most >>> 32) + "," + (int)most + "," + (int)(least >>> 32) + "," + (int)least;
    }

    /** Choose a point on the landing runout; a following hop does not disqualify it. */
    private MotionState onStepAfterLanding(double playerX) {
        var frames = MotionDebug.frames();
        int index = MotionDebug.index();
        for (int i = index; i < Math.min(frames.size(), index + 17); i++) {
            var landing = frames.get(i).after();
            if (!landing.grounded()) continue;
            // Wait for the jump that actually leads onto the upper floor.
            if (Math.abs(landing.y() - (Y + 1)) > .1) return null;
            for (int j = Math.min(i + 3, frames.size() - 1); j > i; j--) {
                var target = frames.get(j).after();
                if (target.y() < Y + .95 || target.y() > Y + 2.25
                        || target.x() < Math.max(x + STEP_X + .3, playerX + 1.4)
                        || target.x() > x + GOAL_X - 1 || Math.abs(target.z() - (z + .5)) > 3) continue;
                return target;
            }
            return null;
        }
        return null;
    }

    private void summon(CreativeTestContext c, Vec3d at) {
        spawnSent = true;
        blockerPosition = at;
        String ints = uuidInts(blocker);
        if(layout() == Layout.ACTIVE_MELEE_DETOUR){
            c.command("/summon minecraft:zombie " + at.x + " " + at.y + " " + at.z
                    + " {UUID:[I;" + ints + "],IsBaby:0b,Silent:1b,PersistenceRequired:1b,Attributes:[{Name:\"minecraft:generic.movement_speed\",Base:0.0d}]}");
            return;
        }
        String hand = layout() == Layout.ARMED_ARCHER_CORRIDOR ? "{id:\"minecraft:bow\",Count:1b}" : "{}";
        c.command("/summon minecraft:skeleton " + at.x + " " + at.y + " " + at.z
                + " {UUID:[I;" + ints + "],NoAI:1b,Silent:1b,PersistenceRequired:1b,HandItems:[" + hand + ",{}]}");
    }

    private List<HostileEntity> blockers(CreativeTestContext c) {
        Box area = new Box(new BlockPos(blockerPosition.x, blockerPosition.y, blockerPosition.z)).expand(2);
        return c.world.getEntities(HostileEntity.class, area, e -> e.isAlive() && blocker.equals(e.getUuid()));
    }

    boolean ownsGoal(double gx, double gy, double gz) {
        return ownsRoute && goal != null && gx == goal.getX() + .5 && gy == goal.getY() && gz == goal.getZ() + .5;
    }

    boolean omitsServerArrowSnapshot() { return noServerSnapshot; }

    void observe(String event, Map<String, ?> data) {
        if (!ownsRoute) return;
        switch (event) {
            case "fusion_started" -> productionStarted = true;
            case "fusion_entity_wait" -> {
                if (blocker.toString().equals(data.get("entity"))) {
                    waits++;
                    airborneWaitPending = Boolean.FALSE.equals(data.get("grounded"));
                    if (airborneWaitPending) airborneWaits++;
                    overlapSeen |= Boolean.TRUE.equals(data.get("overlap"));
                }
            }
            case "fusion_entity_replan_reason" -> {
                if (blocker.toString().equals(data.get("entity"))) {
                    replans++;
                    overlapSeen |= Boolean.TRUE.equals(data.get("brake_overlap"));
                    boolean stoppedOnGround = Boolean.FALSE.equals(data.get("brake_overlap"))
                            && Boolean.TRUE.equals(data.get("grounded"));
                    verifiedGroundedBrake |= stoppedOnGround;
                    verifiedAirborneRecovery |= airborneWaitPending && stoppedOnGround;
                    airborneWaitPending = false;
                }
            }
            case "fusion_finished" -> { status = String.valueOf(data.get("status")); reason = String.valueOf(data.get("reason")); }
            case "entity_route_blocked" -> { productionBlocked = true; rejection = String.valueOf(data.get("reason")); }
            case "route_backend_selected" -> usedFallback |= !"FUSION_SIMULATION".equals(data.get("backend"));
            case "fusion_entity_clear" -> {
                if (blocker.toString().equals(data.get("entity"))) airborneWaitPending = false;
            }
            case "fusion_melee_threat" -> {
                if (blocker.toString().equals(data.get("entity"))) meleeThreatsSeen++;
            }
            case "fusion_melee_replan" -> meleeReplans++;
            case "fusion_melee_plan" -> {
                currentPlanModelsFixture = data.get("enemies") instanceof List<?> ids && ids.contains(blocker.toString());
                meleeFixtureModeled |= currentPlanModelsFixture;
            }
            case "fusion_melee_plan_result" -> {
                if(currentPlanModelsFixture && data.get("melee_rejected") instanceof Number count)
                    meleePlanRejects += count.intValue();
                currentPlanModelsFixture = false;
            }
            case "fusion_soft_body_pass" -> softBodyPass |= blocker.toString().equals(data.get("entity"));
            case "fusion_projectile_threat" -> {
                if (layout() == Layout.LIVE_ARROW_CROSSING && blocker.toString().equals(data.get("entity"))) {
                    sawArrow = arrowThreatDetected = true;
                    if (data.get("impact_in_ticks") instanceof Number tick) arrowImpactTicks = tick.doubleValue();
                }
                if (secondArrow != null && secondArrow.toString().equals(data.get("entity"))) {
                    secondArrowThreat = true;
                    secondArrowThreatAirborne |= Boolean.FALSE.equals(data.get("grounded"));
                }
            }
            case "fusion_projectile_replan" -> {
                arrowReplans++;
                secondArrowReplanned |= secondArrow != null && secondArrow.toString().equals(data.get("entity"));
            }
            case "fusion_projectile_plan" -> {
                currentPlanModelsArrow = layout() == Layout.LIVE_ARROW_CROSSING
                        && data.get("sources") instanceof List<?> ids && ids.contains(blocker.toString());
                arrowFixtureModeled |= currentPlanModelsArrow;
                sawUnconfirmedArrowPlan |= currentPlanModelsArrow && "UNCONFIRMED".equals(data.get("server_snapshot"))
                        && data.get("server_aligned") instanceof List<?> aligned && aligned.isEmpty()
                        && data.get("phases") instanceof Number count && count.intValue() >= 2;
                if (secondArrow != null && data.get("sources") instanceof List<?> ids)
                    secondArrowModeled |= ids.contains(secondArrow.toString());
            }
            case "fusion_projectile_plan_result" -> {
                if (currentPlanModelsArrow) {
                    if (data.get("projectile_rejected") instanceof Number count) arrowPlanRejects += count.intValue();
                    arrowPlanComplete |= Boolean.TRUE.equals(data.get("complete"));
                }
                currentPlanModelsArrow = false;
            }
            case "fusion_projectile_already_modeled", "fusion_projectile_replan_limit", "fusion_soft_body_replan", "fusion_route_ready", "fusion_search_done", "fusion_checkpoint_reached" -> { }
            default -> { return; }
        }
        events.add(Map.of("layout", layout().name(), "sourceEvent", event, "data", Map.copyOf(data)));
    }

    private void flush(CreativeTestContext c) {
        while (CreativeWorldTestRunner.isActive() && logged < events.size()) c.event("production_fusion_event", events.get(logged++));
        if (layout() == Layout.LIVE_ARROW_CROSSING && CreativeWorldTestRunner.isActive()) {
            FusionArrowTimingProbe.drain(blocker, c);
            FusionArrowTimingProbe.drain(secondArrow, c);
        }
    }

    private boolean sealed() { return layout() == Layout.SEALED_CORRIDOR || layout() == Layout.ARMED_ARCHER_CORRIDOR; }
    private Layout layout() { return layouts[trial]; }
    private boolean hasStep() { return layout() == Layout.AIRBORNE_STEP || arrowTerrain == ArrowTerrain.STEP; }

    private int secondShotFrame() {
        return secondShotEarliestFrame >= 0 ? secondShotEarliestFrame : arrowSequence.firstDodgeFrames;
    }
    private int goalOffset() {
        if (arrowTerrain == ArrowTerrain.STEP) return STEP_REPLAY_GOAL_X;
        return chokeHalfWidth > 1 ? 19 : GOAL_X;
    }
    private int arenaEndOffset() { return goalOffset() + 3; }

    private int floorY(int dx) { return hasStep() && dx >= stepRiseX ? Y + 1 : Y; }

    private void finishCase(CreativeTestContext c, TestBatch.Outcome outcome, String result) {
        flush(c);
        if (!CreativeWorldTestRunner.isActive()) return;
        if (ownsRoute) {
            ownsRoute = false;
            path.stopAndForgetGoal();
        }
        long serverContactTick = FusionArrowTimingProbe.serverContactTick(blocker);
        boolean sawServerArrow = FusionArrowTimingProbe.sawServerArrow(blocker);
        long secondContactTick = FusionArrowTimingProbe.serverContactTick(secondArrow);
        boolean sawSecondServerArrow = FusionArrowTimingProbe.sawServerArrow(secondArrow);
        FusionArrowTimingProbe.disarm(blocker);
        FusionArrowTimingProbe.disarm(secondArrow);
        if (spawnSent) c.command("/kill " + blocker);
        if (secondArrowLaunched) c.command("/kill " + secondArrow);
        var row = new LinkedHashMap<String, Object>();
        row.put("layout", layout().name());
        row.put("outcome", outcome.name());
        row.put("reason", result);
        row.put("productionStarted", productionStarted);
        row.put("sawBlocker", sawBlocker);
        row.put("blocker", blocker.toString());
        row.put("waits", waits);
        row.put("replans", replans);
        row.put("airborneWaits", airborneWaits);
        row.put("airborneSamplesWithoutTarget", airborneSamples);
        row.put("blockerBurning", blockerBurning);
        row.put("meleeThreatsSeen", meleeThreatsSeen);
        row.put("meleeReplans", meleeReplans);
        row.put("meleeFixtureModeled", meleeFixtureModeled);
        row.put("meleePlanRejects", meleePlanRejects);
        row.put("softBodyPass", softBodyPass);
        row.put("verifiedAirborneRecovery", verifiedAirborneRecovery);
        row.put("blockerPosition", blockerPosition == null ? "" : blockerPosition.toString());
        row.put("overlapSeen", overlapSeen);
        row.put("verifiedGroundedBrake", verifiedGroundedBrake);
        row.put("status", status == null ? "" : status);
        row.put("fusionReason", reason == null ? "" : reason);
        row.put("pathFailure", rejection == null ? "" : rejection);
        row.put("usedFallback", usedFallback);
        if (layout() == Layout.LIVE_ARROW_CROSSING) {
            row.put("arrowProfile", arrowProfile.name());
            row.put("arrowSequence", arrowSequence.name());
            row.put("arrowTerrain", arrowTerrain.name());
            row.put("allowAirborneFirstShot", allowAirborneFirstShot);
            row.put("firstShotRejects", Map.copyOf(firstShotRejects));
            row.put("withoutServerSnapshot", noServerSnapshot);
            row.put("sawUnconfirmedArrowPlan", sawUnconfirmedArrowPlan);
            row.put("secondShotEarliestFrame", secondShotFrame());
            if (arrowTerrain == ArrowTerrain.CHOKE) row.put("chokeWidth", 2 * chokeHalfWidth + 1);
            if (arrowTerrain == ArrowTerrain.STEP) row.put("stepOffset", stepRiseX);
            if (arrowTerrain != ArrowTerrain.OPEN) {
                row.put("traversedArrowTerrain", traversedArrowTerrain);
                row.put("firstShotWindows", firstShotWindows);
                row.put("secondShotWindows", secondShotWindows);
                if (arrowTerrain == ArrowTerrain.STEP) row.put("stepAimWindows", stepAimWindows);
                if (secondArrowLaunched) row.put("progressAfterSecondShot", c.client.player.getX() - secondShotX);
            }
            if (secondArrow != null) {
                row.put("secondArrow", secondArrow.toString());
                row.put("secondArrowProfile", arrowSequence.followUp.name());
                row.put("secondArrowLaunched", secondArrowLaunched);
                row.put("secondShotRejects", Map.copyOf(secondShotRejects));
                row.put("sawSecondServerArrow", sawSecondServerArrow);
                row.put("secondArrowContactTick", secondContactTick);
                row.put("secondArrowThreatDetected", secondArrowThreat);
                row.put("secondArrowModeled", secondArrowModeled);
                row.put("secondArrowReplanned", secondArrowReplanned);
                row.put("secondArrowThreatAirborne", secondArrowThreatAirborne);
                row.put("replansAtSecondLaunch", replansAtSecondLaunch);
            }
            row.put("sawArrow", sawArrow);
            row.put("sawServerArrow", sawServerArrow);
            row.put("serverContactTick", serverContactTick);
            row.put("serverContact", serverContactTick >= 0);
            row.put("serverJoinProtectionCleared", arrowReadiness != null);
            if (arrowReadiness != null) row.put("serverReadyTick", arrowReadiness.serverTick());
            row.put("arrowThreatDetected", arrowThreatDetected);
            row.put("arrowImpactTicks", arrowImpactTicks);
            row.put("arrowReplans", arrowReplans);
            row.put("arrowFixtureModeled", arrowFixtureModeled);
            row.put("arrowPlanRejects", arrowPlanRejects);
            row.put("arrowPlanComplete", arrowPlanComplete);
        }
        row.put("position", c.client.player.getPos().toString());
        row.put("goal", goal.toShortString());
        row.put("maxSide", maxSide);
        if (phase == Phase.ROUTE) row.put("healthLost", Math.max(0f, initialHealth - c.client.player.getHealth()));
        results.add(Map.copyOf(row));
        c.event("production_fusion_case", row);
        if (!CreativeWorldTestRunner.isActive()) return;
        if (trial + 1 < layouts.length && outcome != TestBatch.Outcome.ERROR) {
            trial++;
            prepare(c);
            return;
        }
        boolean passed = results.size() == layouts.length && results.stream().allMatch(r -> "PASS".equals(r.get("outcome")));
        c.complete(passed ? TestBatch.Outcome.PASS
                        : outcome == TestBatch.Outcome.ERROR ? TestBatch.Outcome.ERROR : TestBatch.Outcome.MISMATCH,
                passed ? "PRODUCTION_FUSION_BLOCKER_PASSED" : "PRODUCTION_FUSION_BLOCKER_INCOMPLETE",
                Map.of("cases", List.copyOf(results)));
    }

    @Override public void close(CreativeTestContext c) {
        FusionArrowTimingProbe.disarm(blocker);
        FusionArrowTimingProbe.disarm(secondArrow);
        if (ownsRoute) {
            ownsRoute = false;
            path.stopAndForgetGoal();
        }
        if (policyChanged) {
            MobAvoidance.setEnabled(false);
            policyChanged = false;
        }
    }
}
