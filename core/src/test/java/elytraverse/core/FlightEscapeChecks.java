package elytraverse.core;

import static elytraverse.core.Terrain.*;
import static java.lang.Math.abs;

/** A high opening at the side of the room needs a run-up before the turn. */
final class FlightEscapeChecks {
    private static final Scenario TASK = Scenario.parseTask("""
            flight 1
            known -128 0 -128 127 180 220
            start GROUND 0.5 64 0.5 0 0 0 0 0
            gear 428 8 0
            target pad 0.5 60 95.5 0.6 0
            limits 1000 8 0.35 0.2
            """);
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");

    private static Block room(Cell c) {
        int x = c.x(), y = c.y(), z = c.z();
        if (y == 59 && abs(x) <= 1 && abs(z - 95) <= 1) return PAD;
        if (abs(x) > 22 || z < -30 || z > 120 || y < (z < 24 ? 64 : 60) || y >= 80) return WALL;
        if (z == 24 && (x < 9 || y < 76 || y >= 79)) return WALL;
        return Block.AIR;
    }

    private static void fly(int burn) {
        var result = EnclosureStudy.run(TASK, FlightEscapeChecks::room, 1, 2, burn - 20, 0, null, 0, 1, 95);
        if (!result.status().equals("SUCCESS") || result.rockets() > result.estimate() + 1)
            throw new AssertionError("repeated approach " + burn + " " + result);
    }

    static void check() {
        // At 27 impulses the original approach exhausted the stock. At 29
        // a return near the wall sets up a useful extra run at the opening.
        fly(27);
        fly(29);
    }

    public static void main(String[] args) {
        check();
    }
}
