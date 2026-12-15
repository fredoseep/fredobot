package com.fredoseep.combat;

import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

/** Native arrow sweeps use a fixed entity box. Either movement can be processed first. */
public final class ArrowTickCollision {
    private static final double HIT_MARGIN = .3F;
    public static final double ROUTE_OBSERVATION_MARGIN = .10;

    private ArrowTickCollision() {}

    public static double firstHit(Vec3d from, Vec3d to, Box before, Box after) {
        return firstHit(from, to, before, after, HIT_MARGIN, false);
    }

    static double firstRouteHit(Vec3d from, Vec3d to, Box before, Box after, double extraMargin) {
        return firstHit(from, to, before, after, HIT_MARGIN + extraMargin, true);
    }

    private static double firstHit(Vec3d from, Vec3d to, Box before, Box after,
                                   double margin, boolean allowSeparatingShell) {
        return Math.min(hitBox(from, to, before, margin, allowSeparatingShell),
                hitBox(from, to, after, margin, allowSeparatingShell));
    }

    static Box standingBox(double x, double y, double z) {
        double halfWidth = .6F / 2;
        return new Box(x - halfWidth, y, z - halfWidth, x + halfWidth, y + 1.8F, z + halfWidth);
    }

    private static double hitBox(Vec3d from, Vec3d to, Box box, double margin, boolean allowSeparatingShell) {
        double dx = to.x - from.x, dy = to.y - from.y, dz = to.z - from.z;
        double x0 = box.minX - margin - from.x, x1 = box.maxX + margin - from.x;
        double y0 = box.minY - margin - from.y, y1 = box.maxY + margin - from.y;
        double z0 = box.minZ - margin - from.z, z1 = box.maxZ + margin - from.z;
        if ((dx == 0 && (x0 > 0 || x1 < 0)) || (dy == 0 && (y0 > 0 || y1 < 0))
                || (dz == 0 && (z0 > 0 || z1 < 0))) return Double.POSITIVE_INFINITY;
        // Intersect the three slab intervals with the finite segment. A parallel,
        // non-separating axis imposes no additional constraint.
        double enter = Math.max(0, Math.max(Math.max(enter(x0, x1, dx), enter(y0, y1, dy)), enter(z0, z1, dz)));
        double exit = Math.min(1, Math.min(Math.min(exit(x0, x1, dx), exit(y0, y1, dy)), exit(z0, z1, dz)));
        if (enter > exit) return Double.POSITIVE_INFINITY;
        // A segment starting in the tolerance shell is not a fresh entry if it is
        // already moving out. Treat the two sampled player boxes independently:
        // stepping into the arrow can still cause a hit against the other box.
        if (allowSeparatingShell && enter == 0 && leavesContactShell(from, dx, dy, dz, box))
            return Double.POSITIVE_INFINITY;
        return enter;
    }

    private static boolean leavesContactShell(Vec3d from, double dx, double dy, double dz, Box box) {
        int x = outsideDirection(from.x, box.minX, box.maxX);
        int y = outsideDirection(from.y, box.minY, box.maxY);
        int z = outsideDirection(from.z, box.minZ, box.maxZ);
        // Separation needs a positive outward component, and no approach on the
        // other axes that already separate the arrow from the player's body.
        double sx = x * dx, sy = y * dy, sz = z * dz;
        return sx >= 0 && sy >= 0 && sz >= 0 && (sx > 0 || sy > 0 || sz > 0);
    }

    private static int outsideDirection(double value, double min, double max) {
        return value < min ? -1 : value > max ? 1 : 0;
    }

    private static double enter(double min, double max, double delta) {
        return delta > 0 ? min / delta : delta < 0 ? max / delta : Double.NEGATIVE_INFINITY;
    }

    private static double exit(double min, double max, double delta) {
        return delta > 0 ? max / delta : delta < 0 ? min / delta : Double.POSITIVE_INFINITY;
    }
}
