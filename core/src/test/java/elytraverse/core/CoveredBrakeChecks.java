package elytraverse.core;

import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

/** The second rocket is still burning above an elevated pad under a roof. */
final class CoveredBrakeChecks {
    private static final Scenario TASK = Scenario.parseTask("""
            flight 1
            known -128 0 -128 127 256 220
            start GROUND 0.5 64 0.5 0 0 0 0 0
            gear 428 8 0
            target pad 0.5 96 120.5 0.6 0
            limits 700 8 0.35 0.2
            transition 2
            """);
    private static final Block PAD = new Block(Shape.SOLID, "pad");
    private static final Block WALL = new Block(Shape.SOLID, "");

    static void check() {
        for (int delay = Plan.ACK; delay <= Plan.DELAY; delay++) {
            fly(delay, 6);
            fly(delay, 2);
        }
    }

    private static void fly(int delay, int width) {
        var map = new Terrain(TASK.known(), c -> {
            if (c.y() == 95 && abs(c.x()) <= 1 && abs(c.z() - 120) <= 1) return PAD;
            if (abs(c.x()) > width || c.z() < -16 || c.z() > 136 || c.y() < 64 || c.y() >= 110) return WALL;
            return Block.AIR;
        });
        var pilot = new Cruise(TASK, map, 1);
        var real = new Replay(TASK, map);
        var f = real.initial();
        int fire = -1000, reversals = 0;
        String label = "covered brake width=" + width + " delay=" + delay;
        while (f.result() == Replay.Result.RUNNING) {
            var before = f;
            var d = pilot.decideLive(true, false);
            var cmd = d.command();
            if (cmd == null || pilot.seekAlternate()) throw new AssertionError(label + " " + d.status());
            if (before.boostLeft() > 0 && (d.preview().size() < 2
                    || !d.preview().get(1).look().equals(cmd.look())))
                throw new AssertionError(label + " stale brake preview at " + before.tick());
            if (cmd.actions().contains(Scenario.Action.IGNITE)) fire = f.tick() + 1;
            int age = f.tick() + 1 - fire;
            f = real.frame(real.step(cmd.look(), cmd.actions(), age == Plan.ACK, age == delay ? 29 : 0));
            var expected = pilot.observeLive(f.velocity());
            if (!f.position().equals(expected.position()) || !f.velocity().equals(expected.velocity())
                    || f.result() != expected.result()) throw new AssertionError(label + " " + f);
            if (before.boostLeft() > 0 && TASK.target().distance(before.position()) < 6
                    && abs(IEEEremainder(f.look().yaw() - before.look().yaw(), 360)) > 150) reversals++;
        }
        // In the narrow chamber the turn box clips a wall. The original
        // braking maneuver must remain available even if it reverses often.
        if (f.result() != Replay.Result.SUCCESS || f.requested() != 2 || f.tick() > 190
                || width == 6 && reversals > 4)
            throw new AssertionError(label + " reversals=" + reversals + " " + f);
    }

    public static void main(String[] args) {
        check();
    }
}
