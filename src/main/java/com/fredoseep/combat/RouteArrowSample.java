package com.fredoseep.combat;

import net.minecraft.util.math.Vec3d;

import java.util.UUID;

/** Immutable dry-arrow state. Advance in game ticks, never in wall-clock time while paused. */
public record RouteArrowSample(UUID id, UUID owner, Vec3d position, Vec3d velocity,
                               boolean gravity, int arrowAge, int playerAge) {
    public enum Handoff { CARRY, UPDATE, KEEP_BOTH }

    private static final double DRAG = .99F;
    private static final double GRAVITY = .05F;

    public RouteArrowSample next() {
        return new RouteArrowSample(id, owner, position.add(velocity),
                velocity.multiply(DRAG).add(0, gravity ? -GRAVITY : 0, 0), gravity, arrowAge + 1, playerAge);
    }

    public RouteArrowSample previous() {
        Vec3d v = velocity.add(0, gravity ? GRAVITY : 0, 0).multiply(1 / DRAG);
        return new RouteArrowSample(id, owner, position.subtract(v), v, gravity, arrowAge - 1, playerAge);
    }

    public RouteArrowSample advance(int ticks) {
        RouteArrowSample result = this;
        for (int i = 0; i < ticks; i++) result = result.next();
        return result;
    }

    public boolean matches(RouteArrowSample other, double posTolerance, double velTolerance) {
        return id.equals(other.id) && gravity == other.gravity
                && position.squaredDistanceTo(other.position) <= posTolerance * posTolerance
                && velocity.squaredDistanceTo(other.velocity) <= velTolerance * velTolerance;
    }

    public Handoff reconcile(RouteArrowSample fresh) {
        if (fresh == null || fresh.weakReversalOf(this)) return Handoff.CARRY;
        if (fresh.matches(this,.10,.035) || fresh.matches(previous(),.10,.035)
                || fresh.matches(next(),.10,.035)) return Handoff.UPDATE;
        return Handoff.KEEP_BOTH;
    }

    /** A local hit can reverse an arrow and cut its speed to about 10% before server correction. */
    private boolean weakReversalOf(RouteArrowSample before) {
        return id.equals(before.id) && velocity.dotProduct(before.velocity) < 0
                && velocity.lengthSquared() <= before.velocity.lengthSquared() * .0625;
    }
}
