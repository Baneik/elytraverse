package elytraverse.core;

import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

/** Minimum L-infinity separation during axis-ordered gliding motion, capped at half a block. */
final class Clearance {
    private double gap = .5;
    private final Terrain obstacles;

    Clearance(Terrain obstacles) {
        this.obstacles = obstacles;
    }

    double gap() {
        return gap;
    }

    void move(Vec p, Vec q) {
        // Each single-axis sweep is exactly one box.
        var lift = p.withY(q.y());
        var turn = abs(q.x() - p.x()) >= abs(q.z() - p.z())
                ? new Vec(q.x(), q.y(), p.z())
                : new Vec(p.x(), q.y(), q.z());
        box(p, lift);
        box(lift, turn);
        box(turn, q);
    }

    private void box(Vec p, Vec q) {
        double x0 = min(p.x(), q.x()) - HALF_WIDTH, x1 = max(p.x(), q.x()) + HALF_WIDTH;
        double z0 = min(p.z(), q.z()) - HALF_WIDTH, z1 = max(p.z(), q.z()) + HALF_WIDTH;
        double y0 = min(p.y(), q.y()), y1 = max(p.y(), q.y()) + GLIDING;
        for (int x = (int) floor(x0 - gap); x < x1 + gap; x++)
            for (int z = (int) floor(z0 - gap); z < z1 + gap; z++)
                for (int y = (int) floor(y0 - gap); y < y1 + gap; y++) {
                    var block = obstacles.at(x, y, z);
                    if (block.shape() == Shape.AIR) continue;
                    double dx = max(x - x1, x0 - (x + 1));
                    double dz = max(z - z1, z0 - (z + 1));
                    double dy = max(y - y1, y0 - (y + block.height()));
                    gap = min(gap, max(0, max(dy, max(dx, dz))));
                }
    }
}
