package com.fredoseep.testing;

import com.fredoseep.combat.MobPrediction;
import com.fredoseep.mixin.LiveDodgePlayerReadAccess;
import com.fredoseep.motion.MotionPlan;
import com.fredoseep.motion.MotionState;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.entity.projectile.PersistentProjectileEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.Box;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

/** Read-only probe for each fixture arrow UUID. Server hooks enqueue values; only the client writes the report. */
public final class FusionArrowTimingProbe {
    private static final int FRAMES = 14, ARROW_ROWS_PER_SIDE = 44;
    private static final Map<UUID, Session> active = new ConcurrentHashMap<>();

    private static final class Session {
        final UUID arrow, player;
        final long startNs = System.nanoTime();
        final ConcurrentLinkedQueue<Map<String, Object>> rows = new ConcurrentLinkedQueue<>();
        final AtomicInteger serverRows = new AtomicInteger(), clientRows = new AtomicInteger();
        List<List<Map<String, Object>>> forecasts = List.of(); // client thread only
        int replan, seedPlayerAge, playerRows;
        long seedWorldTick;
        volatile long firstServerContactTick = -1;
        Session(UUID arrow, UUID player) { this.arrow = arrow; this.player = player; }
    }

    private FusionArrowTimingProbe() {}

    static void arm(UUID arrow, UUID player) { active.put(arrow, new Session(arrow, player)); }

    static void drain(UUID arrow, CreativeTestContext c) {
        Session s = arrow == null ? null : active.get(arrow);
        if (s == null) return;
        Map<String, Object> row;
        while ((row = s.rows.poll()) != null) c.event("production_fusion_arrow_timing", row);
    }

    static void disarm(UUID arrow) {
        if (arrow != null) active.remove(arrow);
    }

    static long serverContactTick(UUID arrow) {
        Session s = arrow == null ? null : active.get(arrow);
        return s == null ? -1 : s.firstServerContactTick;
    }

    static boolean sawServerArrow(UUID arrow) {
        Session s = arrow == null ? null : active.get(arrow);
        return s != null && s.serverRows.get() > 0;
    }

    /** Capture both phases from the very shots passed to the search, with no second observation. */
    public static void searchRoot(ClientPlayerEntity player, int replan, List<MobPrediction.Shot> shots) {
        for (Session s : active.values())
            if (s.player.equals(player.getUuid())) searchRoot(s, player, replan, shots);
    }

    private static void searchRoot(Session s, ClientPlayerEntity player, int replan, List<MobPrediction.Shot> shots) {
        s.replan = replan;
        s.seedPlayerAge = player.age;
        s.seedWorldTick = player.world.getTime();
        s.playerRows = 0;
        var phases = new ArrayList<List<Map<String, Object>>>();
        for (var shot : shots) {
            // In this fixture the arrow has no owner; its source UUID is the arrow's UUID.
            if (!s.arrow.equals(shot.owner())) continue;
            var flight = shot.flight();
            var series = new ArrayList<Map<String, Object>>();
            for (int i = 0; i <= FRAMES; i++) {
                var p = flight.position();
                var v = flight.velocity();
                series.add(Map.of("phase", phases.size(), "source_age", shot.sourceAge(),
                        "position", List.of(p.x(), p.y(), p.z()), "velocity", List.of(v.x(), v.y(), v.z())));
                flight = flight.next();
            }
            phases.add(List.copyOf(series));
        }
        s.forecasts = List.copyOf(phases);
        var row = stamp(s, player, "SEARCH_ROOT");
        row.put("replan", replan);
        row.put("arrow_phases", forecastAt(s, 0));
        row.put("player", playerState(player));
        s.rows.add(row);
    }

    public static void beforeResume(ClientPlayerEntity player, int replan) {
        for (Session s : active.values())
            if (s.player.equals(player.getUuid()) && s.replan == replan) beforeResume(s, player, replan);
    }

    private static void beforeResume(Session s, ClientPlayerEntity player, int replan) {
        var row = stamp(s, player, "BEFORE_RESUME");
        row.put("replan", replan);
        row.put("player", playerState(player));
        row.put("client_arrow", clientArrow(s, player));
        s.rows.add(row);
    }

    public static void playerFrame(ClientPlayerEntity player, MotionPlan plan, int frame, boolean after) {
        for (Session s : active.values())
            if (s.player.equals(player.getUuid()) && s.replan != 0) playerFrame(s, player, plan, frame, after);
    }

    private static void playerFrame(Session s, ClientPlayerEntity player, MotionPlan plan, int frame, boolean after) {
        if (frame < 0 || frame >= Math.min(FRAMES, plan.frames().size()) || s.playerRows >= FRAMES * 2) return;
        s.playerRows++;
        MotionState expected = after ? plan.frames().get(frame).after()
                : frame == 0 ? plan.initial() : plan.frames().get(frame - 1).after();
        var row = stamp(s, player, after ? "PLAYER_AFTER" : "PLAYER_BEFORE");
        row.put("frame", frame);
        row.put("replan", s.replan);
        row.put("ticks_since_snapshot", player.world.getTime() - s.seedWorldTick);
        row.put("player_age_since_snapshot", player.age - s.seedPlayerAge);
        row.put("input", plan.frames().get(frame).input().toString());
        row.put("player", playerState(player));
        row.put("planned_player_pos", List.of(expected.x(), expected.y(), expected.z()));
        row.put("planned_player_velocity", List.of(expected.vx(), expected.vy(), expected.vz()));
        row.put("planned_grounded", expected.grounded());
        // Exact dimensions used by MobPrediction's arrow test.
        row.put("planned_player_box", bounds(new Box(expected.x() - .3, expected.y(), expected.z() - .3,
                expected.x() + .3, expected.y() + 1.8, expected.z() + .3)));
        row.put("planned_arrow_phases", forecastAt(s, frame + (after ? 1 : 0)));
        row.put("client_arrow", clientArrow(s, player));
        s.rows.add(row);
    }

    public static void arrowTick(ArrowEntity arrow, boolean after) {
        Session s = active.get(arrow.getUuid());
        if (s == null) return;
        boolean server = arrow.world instanceof ServerWorld;
        if ((server ? s.serverRows : s.clientRows).getAndIncrement() >= ARROW_ROWS_PER_SIDE) return;
        var row = stamp(s, arrow, after ? "ARROW_AFTER" : "ARROW_BEFORE");
        row.put("arrow", arrowState(arrow));
        if (arrow.world instanceof ServerWorld world && world.getEntity(s.player) instanceof PlayerEntity player)
            row.put("player", playerState(player));
        s.rows.add(row);
    }

    public static void contact(PersistentProjectileEntity arrow, Entity hit) {
        Session s = active.get(arrow.getUuid());
        if (s == null || !s.player.equals(hit.getUuid())
                || !(arrow.world instanceof ServerWorld) || !(hit instanceof PlayerEntity player)) return;
        var row = stamp(s, arrow, "SERVER_PLAYER_CONTACT");
        row.put("arrow", arrowState(arrow));
        row.put("player", playerState(player));
        if (player instanceof LiveDodgePlayerReadAccess access)
            row.put("join_invulnerability_ticks", access.fredobot$getJoinInvulnerabilityTicks());
        s.rows.add(row);
        if (s.firstServerContactTick < 0) s.firstServerContactTick = arrow.world.getTime();
    }

    private static Map<String, Object> clientArrow(Session s, ClientPlayerEntity player) {
        var matches = player.world.getEntities(ArrowEntity.class, player.getBoundingBox().expand(32),
                e -> s.arrow.equals(e.getUuid()));
        return matches.isEmpty() ? Map.of() : arrowState(matches.get(0));
    }

    private static List<Map<String, Object>> forecastAt(Session s, int tick) {
        return s.forecasts.stream().map(phase -> phase.get(tick)).toList();
    }

    private static LinkedHashMap<String, Object> stamp(Session s, Entity entity, String sample) {
        var row = new LinkedHashMap<String, Object>();
        row.put("sample", sample);
        row.put("entity", s.arrow.toString());
        row.put("side", entity.world instanceof ServerWorld ? "server" : "client");
        row.put("world_tick", entity.world.getTime());
        row.put("since_launch_ns", System.nanoTime() - s.startNs);
        return row;
    }

    private static Map<String, Object> arrowState(PersistentProjectileEntity a) {
        var v = a.getVelocity();
        return Map.of("age", a.age, "pos", List.of(a.getX(), a.getY(), a.getZ()),
                "velocity", List.of(v.x, v.y, v.z), "box", bounds(a.getBoundingBox()),
                "no_gravity", a.hasNoGravity(), "removed", a.removed);
    }

    private static Map<String, Object> playerState(PlayerEntity p) {
        var v = p.getVelocity();
        return Map.of("age", p.age, "pos", List.of(p.getX(), p.getY(), p.getZ()),
                "velocity", List.of(v.x, v.y, v.z), "box", bounds(p.getBoundingBox()),
                "pose", p.getPose().name(), "grounded", p.isOnGround(), "health", p.getHealth());
    }

    private static List<Double> bounds(Box b) {
        return List.of(b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ);
    }
}
