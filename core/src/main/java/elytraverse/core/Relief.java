package elytraverse.core;

import static java.lang.Math.*;

/** Short-range guidance sampled from the actual glide, never from forecast branches. */
record Relief(double height, Vec via, double climbY) {
    static final int INTERVAL = 5;
    static final int ROOF_RANGE = 64;
    private static final double NONE = Double.NEGATIVE_INFINITY;
    static final Relief CLEAR = new Relief(NONE, null, NONE);
    private static final int RANGE = 192, STRIDE = 4, MAX_DEPTH = 384;
    static final double SINK = .10;
    private static final int MARGIN = 5, SIDE_CLEARANCE = 8;
    // Leave room to trade speed for lift before ignition. Fade in the
    // approach over the preceding 24 blocks, after a possible bypass is visible.
    private static final int LEAD = 56, PREPARE = 80;

    // Probe the roof from below. A surface map cannot distinguish stacked rooms,
    // and in a dimension with a ceiling it may be unavailable altogether.
    static double headroom(Terrain map, Vec p, Vec goal, double distance, boolean covered) {
        int x = (int) floor(p.x()), z = (int) floor(p.z());
        int base = (int) floor(p.y()), top = base + 1;
        for (; top <= base + ROOF_RANGE; top++) {
            var shape = map.at(x, top, z).shape();
            if (shape.hasGeometry()) break;
            if (shape != Terrain.Shape.AIR) return Double.POSITIVE_INFINITY;
        }
        if (top > base + ROOF_RANGE || top <= base + 1) return Double.POSITIVE_INFINITY;
        double dx = (goal.x() - p.x()) / distance, dz = (goal.z() - p.z()) / distance;
        // A short canopy can be cleared by coasting before ignition. Check again
        // about one horizon of powered flight ahead before changing that choice.
        if (!map.at((int) floor(p.x() + dx * 32), top, (int) floor(p.z() + dz * 32))
                .shape().hasGeometry()) return Double.POSITIVE_INFINITY;

        // Follow the underside of obstructions toward the goal. The probe only
        // descends, so the total cost is linear in depth + range, not their product.
        // It suggests a height, never a proof of connectivity or clearance.
        int y = top - 1;
        for (int d = 1; d <= min(96, distance); d++) {
            x = (int) floor(p.x() + dx * d);
            z = (int) floor(p.z() + dz * d);
            var shape = map.at(x, y, z).shape();
            if (shape == Terrain.Shape.UNKNOWN) break;
            while (shape != Terrain.Shape.AIR) {
                if (--y <= base) return Double.POSITIVE_INFINITY;
                shape = map.at(x, y, z).shape();
                if (shape == Terrain.Shape.UNKNOWN) return Double.POSITIVE_INFINITY;
            }
        }
        // Leave extra room for residual climb on higher runs. Keep the band
        // through the descent so it cannot toggle as the goal gets closer.
        double roof = y + 1;
        if (!covered && roof > Cruise.glideHeight(goal, distance) + 2)
            return Double.POSITIVE_INFINITY;
        return roof - clamp((roof - goal.y()) / 8, 2, 4);
    }

    // Aim through the shoulder, then release it before steering could turn us back.
    boolean approaching(Vec p, Vec goal) {
        if (via == null) return false;
        double x = via.x() - p.x(), z = via.z() - p.z();
        double dx = goal.x() - p.x(), dz = goal.z() - p.z();
        return x * dx + z * dz > 10 * hypot(dx, dz);
    }

    Relief ahead(Terrain map, Terrain.Box bounds, Vec p, Vec goal, double distance, boolean reserve) {
        double level = max(p.y(), Cruise.glideHeight(goal, distance));
        if (approaching(p, goal)) {
            double remaining = hypot(via.x() - p.x(), via.z() - p.z());
            if (remaining <= RANGE && lower(map, p, via, (int) ceil(remaining), level - SIDE_CLEARANCE))
                return this;
        }
        double dx = (goal.x() - p.x()) / distance, dz = (goal.z() - p.z()) / distance;
        double reference = NONE, climb = NONE;
        int[] tops = new int[RANGE / STRIDE + 1];
        int near = 0, nearX = 0, nearZ = 0;
        int x = 0, z = 0, top = 0, along = 0, front = 0;
        for (int d = STRIDE; d <= min(RANGE, distance - STRIDE); d += STRIDE) {
            int i = (int) floor(p.x() + d * dx), j = (int) floor(p.z() + d * dz);
            int y = map.heights.applyAsInt(i, j);
            if (y == Terrain.UNKNOWN_HEIGHT) break;
            tops[d / STRIDE] = y;
            if (front == 0 && y > level) front = d;
            // Allow for sink between the end of thrust and the crest.
            double need = y + MARGIN + SINK * d;
            // The highest crest guides thrust, but a closer, lower shoulder
            // can determine when we must start raising the nose.
            double approach = need - max(0, d - LEAD);
            if (d <= PREPARE && approach > climb) {
                climb = approach;
                near = d;
                nearX = i;
                nearZ = j;
            }
            if (need > reference) {
                reference = need;
                x = i;
                z = j;
                top = y;
                along = d;
            }
        }
        if (along == 0) return CLEAR;
        if (top > p.y() && !below(map, p.x(), p.z(), p.y() + Terrain.GLIDING)) return CLEAR;
        // A heightmap folds bridges, canopies and roofs into the ground.
        // Preserve openings down to the descending glide line. A cave well
        // below it cannot justify discarding the mountain above the glider.
        // Without another rocket, keep lower passages down to the goal in
        // contention. A needless climb on the last burn can strand the glider.
        int reads = MAX_DEPTH, crest = along;
        for (;;) {
            double floorY = min(p.y(), goal.y());
            int bottom = (int) floor(reserve ? max(p.y() - SINK * along, floorY) : floorY);
            int y = top - 1;
            for (; y >= bottom; y--) {
                if (--reads < 0) return CLEAR;
                if (!blocked(map, x, y, z)) break;
            }
            if (y < bottom) break;
            // A canopy can hide a lower solid shoulder. Walk the same samples
            // back toward the player, sharing the vertical probe budget.
            do {
                along -= STRIDE;
                if (along == 0) return CLEAR;
                top = tops[along / STRIDE];
            } while (top <= p.y());
            reference = top + MARGIN + SINK * along;
            x = (int) floor(p.x() + along * dx);
            z = (int) floor(p.z() + along * dz);
        }
        // A separate near column must actually obstruct the glide clearance
        // before it can advance ignition. An overhead span alone cannot.
        if (near != 0 && near != along
                && !blocked(map, nearX, (int) floor(p.y() - SINK * near - MARGIN), nearZ))
            climb = NONE;
        // A long ridge has to be cleared at its leading edge, not just at
        // its highest point. Limit lateral deviation and leave room to rejoin.
        if (along == crest && front >= 40 && distance - along >= 40 && top > level + SIDE_CLEARANCE) {
            double offset = min(32, front * .4);
            for (double side : new double[] {offset, -offset}) {
                var waypoint = new Vec(p.x() + dx * front + dz * side, p.y(),
                        p.z() + dz * front - dx * side);
                // Check both sides of the crest along the travel axis. A
                // single oblique sample can fall just beyond a wide cliff.
                double limit = level - SIDE_CLEARANCE;
                if (below(map, waypoint.x() - dx * STRIDE, waypoint.z() - dz * STRIDE, limit)
                        && below(map, waypoint.x() + dx * STRIDE, waypoint.z() + dz * STRIDE, limit)
                        && lower(map, p, waypoint, front, limit))
                    return new Relief(NONE, waypoint, NONE);
            }
        }
        double height = min(reference, bounds.max().y() - Cruise.CEILING_MARGIN);
        return new Relief(height, null, min(climb, height));
    }

    private static boolean blocked(Terrain map, int x, int y, int z) {
        var shape = map.at(x, y, z).shape();
        return shape != Terrain.Shape.AIR && shape != Terrain.Shape.UNKNOWN;
    }

    private static boolean lower(Terrain map, Vec p, Vec via, int along, double limit) {
        for (int d = along; d >= STRIDE; d -= STRIDE) {
            if (!below(map, p.x() + (via.x() - p.x()) * d / along,
                    p.z() + (via.z() - p.z()) * d / along, limit)) return false;
        }
        return true;
    }

    private static boolean below(Terrain map, double x, double z, double limit) {
        int y = map.heights.applyAsInt((int) floor(x), (int) floor(z));
        return y != Terrain.UNKNOWN_HEIGHT && y <= limit;
    }
}
