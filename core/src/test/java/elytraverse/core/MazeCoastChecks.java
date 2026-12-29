package elytraverse.core;

import static elytraverse.core.Terrain.*;
import static java.lang.Math.abs;

/** A glider can reach the braking threshold while waiting for the next rocket. */
final class MazeCoastChecks {
    private static final Scenario TASK = Scenario.parseTask("""
            flight 1
            known -128 0 -128 127 127 127
            start GROUND 0.5 64 0.5 0 0 0 0 0
            gear 428 8 0
            target pad 0.5 62 65.5 0.6 0
            limits 1200 8 0.35 0.2
            """);
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");

    private static Block passage(Cell c) {
        int x = c.x(), z = c.z(), y = c.y();
        if (y == 61 && abs(x) <= 1 && abs(z - 65) <= 1) return PAD;
        if (abs(x) > 12 || z < -10 || z > 75 || y < (z >= 43 ? 62 : 64) || y >= 71) return WALL;
        return z >= 38 && z < 44 && (x < 1 || x > 3) ? WALL : Block.AIR;
    }

    static void check() {
        for (int delay = 1; delay <= 2; delay++) {
            for (int offset = 0; offset < 12; offset++) {
                var result = EnclosureStudy.run(TASK, MazeCoastChecks::passage, 1,
                        delay, offset, 0, null, 0, 1, 65);
                if (!result.status().equals("SUCCESS") || result.rockets() != 1)
                    throw new AssertionError("late boost " + delay + "/" + offset + " " + result);
            }
        }
    }

    public static void main(String[] args) {
        check();
    }
}
