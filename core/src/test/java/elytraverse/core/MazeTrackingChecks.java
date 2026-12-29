package elytraverse.core;

import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

import java.util.SplittableRandom;

/** A narrow off-axis opening partway up a covered ramp. */
final class MazeTrackingChecks {
    private static final Scenario TASK = Scenario.parseTask("""
            flight 1
            known -128 0 -128 312 256 312
            start GROUND 0.5 64 0.5 0 0 0 0 0
            gear 428 8 0
            target pad 0.5 68 95.5 0.6 0
            limits 1200 8 0.35 0.2
            transition 2
            """);
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");

    private static Block ramp(Cell c) {
        int x = c.x(), y = c.y(), z = c.z();
        if (y == 67 && abs(x) <= 1 && abs(z - 95) <= 1) return PAD;
        int floor = 64 + clamp(z - 20, 0, 20) / 5;
        if (y < floor || y >= floor + 10 || abs(x) > 14 || z < -10 || z > 110) return WALL;
        if (z >= 31 && z <= 37 && (x < 1 || x > 3)) return WALL;
        return Block.AIR;
    }

    static void check() {
        for (int delay = 1; delay <= 2; delay++) {
            for (int offset = 0; offset < 12; offset++) {
                var timing = new SplittableRandom(12L * delay + offset);
                var result = EnclosureStudy.run(TASK, MazeTrackingChecks::ramp, 1,
                        delay, offset, 96, timing, 0, 1, 95);
                if (!result.status().equals("SUCCESS") || result.rockets() > result.estimate())
                    throw new AssertionError("ramp " + delay + "/" + offset + " " + result);
            }
        }
    }
}
