package elytraverse.core;

import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

/** An offset slit followed by a shaft to the upper gallery. */
final class MazeClimbChecks {
    private static final Scenario TASK = Scenario.parseTask("""
            flight 1
            known -128 0 -128 127 255 192
            start GROUND 0.5 64 0.5 0 0 0 0 0
            gear 428 8 0
            target pad 0.5 93 72.5 0.6 0
            limits 1200 8 0.35 0.2
            transition 2
            """);
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");

    private static Block gallery(Cell c) {
        int x = c.x(), y = c.y(), z = c.z();
        if (y == 92 && abs(x) <= 1 && abs(z - 72) <= 1) return PAD;
        if (y < 64 || y >= 108 || z < -12 || z > 90 || abs(x) > 22) return WALL;
        if (z >= 20 && z <= 26 && (x < 1 || x > 3)) return WALL;
        if (abs(z - 62) <= 4 && abs(x - 1) <= 6) return Block.AIR;
        if (y < 73 && z < 66 && abs(x) <= 12) return Block.AIR;
        return y >= 93 && z > 58 ? Block.AIR : WALL;
    }

    static void check() {
        var pilot = new Cruise(TASK, new Terrain(TASK.known(), MazeClimbChecks::gallery), 1);
        var start = pilot.decide(true);
        if (start.command() == null || pilot.mazeLeg() != 1 || !pilot.estimate().enough())
            throw new AssertionError("no verified shaft entry " + start.status());
        for (int delay = 1; delay <= 2; delay++) {
            var result = EnclosureStudy.run(TASK, MazeClimbChecks::gallery, 1,
                    delay, delay == 1 ? 0 : 11, 0, null, 0, 1, 72);
            if (!result.status().equals("SUCCESS") || result.rockets() > result.estimate())
                throw new AssertionError("lost shaft climb " + delay + " " + result);
        }
    }

    public static void main(String[] args) {
        check();
    }
}
