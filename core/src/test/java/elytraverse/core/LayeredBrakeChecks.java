package elytraverse.core;

import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

/** A low ceiling above a landing reached through a gap in the upper floor. */
final class LayeredBrakeChecks {
    private static final Scenario TASK = Scenario.parseTask("""
            flight 1
            known -128 0 -128 128 180 256
            start GROUND 0.5 48 0.5 0 0 0 0 0
            gear 432 8 0
            target pad 0.5 64 90.5 0.6 0
            limits 700 8 0.35 0.2
            transition 2
            """);
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");

    private static boolean reversed(Vec a, Vec b) {
        double length = hypot(a.horizontal(), a.y()) * hypot(b.horizontal(), b.y());
        return length > 0 && Guidance.dot(a, b) < cos(toRadians(150)) * length;
    }

    private static void fly(int width, int delay, int burn) {
        var map = new Terrain(TASK.known(), c -> {
            if (c.y() == 63 && abs(c.x()) <= 1 && abs(c.z() - 90) <= 1) return PAD;
            if (c.y() < 48 || c.y() >= 80 || abs(c.x()) > width || c.z() < -32 || c.z() > 122) return WALL;
            if (c.y() == 63 && (c.z() <= 54 || c.z() >= 82)) return WALL;
            return Block.AIR;
        });
        var pilot = new Cruise(TASK, map, 1);
        var real = new Replay(TASK, map);
        var f = real.initial();
        int fire = -100, powered = 0;
        var previousMove = Vec.ZERO;
        String label = "width=" + width + " delay=" + delay + " burn=" + burn;
        while (f.result() == Replay.Result.RUNNING) {
            var before = f;
            var d = pilot.decideLive(false, false);
            var cmd = d.command();
            if (cmd == null) throw new AssertionError(label + " " + d.status());
            if (cmd.actions().contains(Scenario.Action.IGNITE)) fire = f.tick() + 1;
            int age = f.tick() + 1 - fire;
            f = real.frame(real.step(cmd.look(), cmd.actions(), age == Plan.ACK, age == delay ? burn : 0));
            var expected = pilot.observeLive(f.velocity());
            if (!f.position().equals(expected.position()) || !f.velocity().equals(expected.velocity())
                    || f.result() != expected.result()) throw new AssertionError(label + " " + f);
            var move = f.position().add(before.position().scale(-1));
            if (before.boostLeft() > 0 && TASK.target().distance(before.position()) <= 12) {
                powered++;
                // The tighter tunnel cannot clear the turn box. A checked
                // reversal must remain available to arrest forward motion.
                if (width == 6 && (reversed(Physics.prepare(before.look()).sight(),
                        Physics.prepare(f.look()).sight()) || reversed(previousMove, move)))
                    throw new AssertionError(label + " reversed at " + f.tick());
            }
            previousMove = move;
        }
        if (f.result() != Replay.Result.SUCCESS || f.requested() > 2 || powered < 5)
            throw new AssertionError(label + " powered=" + powered + " " + f);
    }

    static void check() {
        for (int delay = 1; delay <= 2; delay++) {
            for (int burn = 20; burn <= 31; burn++) fly(6, delay, burn);
            fly(2, delay, 30);
        }
    }

    public static void main(String[] args) {
        check();
    }
}
