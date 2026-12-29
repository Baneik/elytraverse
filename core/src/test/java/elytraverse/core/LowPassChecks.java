package elytraverse.core;

import static elytraverse.core.Terrain.*;
import static java.lang.Math.abs;

/** The pad is offset from a long tunnel with no room for a powered pull-up. */
final class LowPassChecks {
    private static final Scenario TASK = Scenario.parseTask("""
            flight 1
            known -128 0 -128 127 127 127
            start GROUND 0.5 80 0.5 0 0 0 0 0
            gear 428 8 0
            target pad 20.5 80 86.5 0.6 0
            limits 1200 8 0.35 0.2
            """);
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");

    private static Block read(Cell cell) {
        return read(cell, 20);
    }

    private static Block read(Cell cell, int padX) {
        int x = cell.x(), y = cell.y() - 80, z = cell.z();
        if (y == -1 && abs(x - padX) <= 1 && abs(z - 86) <= 1) return PAD;
        if (y < 0 || z < -3 || z > 110 || abs(x) > 50) return WALL;
        if (z < 21) return abs(x) <= 4 && y < (z < 1 ? 6 : 2) ? Block.AIR : WALL;
        return y < 15 ? Block.AIR : WALL;
    }

    static void check() {
        for (int delay : new int[] {1, 2}) {
            for (int offset = 0; offset <= 11; offset++) {
                var result = EnclosureStudy.run(TASK, LowPassChecks::read, 1, delay, offset, 0, null, 0, 1, 86);
                if (!result.status().equals("SUCCESS") || result.rockets() != 1)
                    throw new AssertionError("low pass " + delay + " " + offset + " " + result);
            }
        }

        // Both burn extremes clear this turn. At 24 impulses the pilot
        // needs a live recovery at tick 36, outside the launch proof.
        var turn = TASK.withTarget(new Scenario.Target("pad", new Vec(35.5, 80, 86.5), .6, 0));
        var baffle = new Terrain(turn.known(), c -> c.z() >= 47 && c.z() < 50 && c.x() >= 5
                ? WALL : read(c, 35));
        var refused = new Cruise(turn, baffle, 1).decide(false);
        if (refused.command() != null || !refused.status().equals("CORRIDOR_SEARCH"))
            throw new AssertionError("unchecked mid-burn turn " + refused.status());

        // A launch proof cannot authorize the delayed request if the
        // tunnel becomes unknown after deployment.
        boolean[] closed = {false};
        var map = new Terrain(TASK.known(), c -> closed[0] && c.z() == 12 ? Block.UNKNOWN : read(c));
        var pilot = new Cruise(TASK, map, 1);
        var jump = pilot.decide(true);
        if (jump.command() == null || !jump.command().actions().contains(Scenario.Action.JUMP)
                || !jump.targetKnown() || !pilot.estimate().enough() || jump.preview().size() != 47)
            throw new AssertionError("missing checked departure " + jump.status());
        for (int tick = 1; tick < 8; tick++) {
            var decision = tick == 1 ? jump : pilot.decide(true);
            if (decision.command() == null || decision.command().actions().contains(Scenario.Action.IGNITE))
                throw new AssertionError("early request " + tick);
            if (!decision.preview().equals(jump.preview().subList(tick - 1, jump.preview().size())))
                throw new AssertionError("departure drift " + tick);
            pilot.observe(decision.preview().get(1).velocity());
        }
        closed[0] = true;
        if (pilot.decide(false).command() != null) throw new AssertionError("stale low pass");
    }

    public static void main(String[] args) {
        check();
    }
}
