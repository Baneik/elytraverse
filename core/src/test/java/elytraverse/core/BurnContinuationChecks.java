package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

/** The same newly loaded column can graze the margin or block the actual line. */
final class BurnContinuationChecks {
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Scenario TASK = Scenario.parseTask("""
            flight 1
            known -96 0 -100 96 200 600
            start GLIDE 0.5 70 0.5 0 0 0.4 0 0
            gear 424 12 0
            target pad 0.5 64 390.5 0.6 0
            limits 1000 12 0.35 0.2
            """);

    private static void fly(int delay, int burn, int column, Block obstruction) {
        class View {
            int elapsed;

            Block read(Cell c) {
                if (c.z() > 100) return Block.UNKNOWN;
                if (c.y() >= 78 || c.y() < 60 || abs(c.x()) > 14) return WALL;
                if (c.z() != column || elapsed == 0) return Block.AIR;
                if (elapsed >= 9 && obstruction != Block.AIR)
                    return c.x() == 0 ? obstruction : Block.AIR;
                return c.x() == 1 ? WALL : Block.AIR;
            }
        }
        var view = new View();
        var map = new Terrain(TASK.known(), view::read);
        var pilot = new Cruise(TASK, map, 1);
        var real = new Replay(TASK, map);
        var f = real.initial();
        Cruise.Decision ignition = null;
        for (; view.elapsed < 26; view.elapsed++) {
            var d = pilot.decideLive(true, false);
            var c = d.command();
            if (c == null || c.actions().contains(Action.IGNITE) != (view.elapsed == 0)
                    || d.preview().size() < 2 || !d.preview().get(1).look().equals(c.look()))
                throw new AssertionError("burn command " + view.elapsed + " " + d.status());
            // The nominal onset and duration follow the original preview.
            // A shrinking maneuver window must rejoin the same sloped guide.
            if (view.elapsed == 0) ignition = d;
            if (delay == 2 && burn == 31 && obstruction == Block.AIR) {
                var end = d.preview().getLast();
                if (end.tick() < ignition.preview().size()
                        && !end.position().equals(ignition.preview().get(end.tick()).position()))
                    throw new AssertionError("changed prediction " + view.elapsed + " " + end);
            }
            f = real.frame(real.step(c.look(), c.actions(), view.elapsed == Plan.ACK,
                    view.elapsed == delay ? burn : 0));
            var observed = pilot.observeLive(f.velocity());
            if (f.result() != Replay.Result.RUNNING || !f.position().equals(observed.position())
                    || !f.velocity().equals(observed.velocity()) || f.requested() != 1)
                throw new AssertionError("observation " + f);
            if (obstruction == Block.AIR && abs(f.position().x() - .5) > .1)
                throw new AssertionError("left the clear route " + f);
        }
        if (f.position().z() < (obstruction == Block.AIR ? 36 : 26))
            throw new AssertionError("no progress " + f);
    }

    static void check() {
        for (int delay = 1; delay <= 2; delay++) {
            for (int burn = 20; burn <= 31; burn++) fly(delay, burn, 25, Block.AIR);
            fly(delay, 26, 25, WALL);
            fly(delay, 26, 25, Block.UNKNOWN);
        }
        fly(2, 31, 32, Block.AIR);
    }

    public static void main(String[] args) {
        check();
    }
}
