package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

/** Descend a shaft before the rolling view can see the destination. */
final class RollingShaftChecks {
    private static final Scenario TASK = Scenario.parseTask("""
            flight 1
            known -128 0 -128 128 200 256
            start GLIDE 0.5 72 0.5 0 -0.5 0.2 0 0
            gear 428 8 0
            target pad 0.5 42 128.5 0.6 0
            limits 900 8 0.35 0.2
            """);
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");

    private enum Entry {
        DEEP, SHALLOW, OBSTRUCTED;

        Block read(Cell c) {
            int x = c.x(), y = c.y(), z = c.z();
            if (y == 41 && abs(z - 128) <= 1 && abs(x) <= 1) return PAD;
            if (y < 42 || y >= 95 || abs(x) > 10 || z < -12 || z > 150) return WALL;
            if (this == OBSTRUCTED && x == 0 && y == 69 && z == 0) return WALL;
            int lip = this == DEEP ? 1 : 4;
            int roof = this == DEEP ? 62 : 65;
            if (y >= roof && z < 85 && (abs(x) > 3 || z > lip || z < -lip - 2)) return WALL;
            return Block.AIR;
        }
    }

    private static void fly(Entry entry, int delay, int burn) {
        int[] center = {0};
        var view = new Terrain(TASK.known(), c -> abs(c.z() - center[0]) > 80 ? Block.UNKNOWN : entry.read(c));
        var pilot = new Cruise(TASK, view, 1);
        var real = new Replay(TASK, new Terrain(TASK.known(), entry::read));
        var f = real.initial();
        int fire = -100;
        while (f.result() == Replay.Result.RUNNING && f.tick() < 160) {
            center[0] = (int) floor(f.position().z());
            var d = pilot.decideLive(false, false);
            var c = d.command();
            if (c == null || pilot.seekAlternate() || pilot.recovering())
                throw new AssertionError(entry + " " + d.status() + " " + f);
            if (c.actions().contains(Action.IGNITE)) fire = f.tick();
            // A shallow exit admits a productive powered dive. The single
            // block below the obstructed entry instead requires a powered escape.
            if (f.tick() == 0 && (d.targetKnown() || (fire == 0) != (entry != Entry.DEEP)
                    || (c.look().pitch() > 0) != (entry == Entry.SHALLOW)))
                throw new AssertionError(entry + " " + c);
            int age = f.tick() - fire;
            f = real.frame(real.step(c.look(), c.actions(), age == Plan.ACK, age == delay ? burn : 0));
            var observed = pilot.observeLive(f.velocity());
            if (!observed.position().equals(f.position()) || !observed.velocity().equals(f.velocity())
                    || observed.result() != f.result())
                throw new AssertionError("observation " + f);
        }
        if (f.result() != Replay.Result.SUCCESS || f.stable() < 20 || f.requested() != 1)
            throw new AssertionError(entry + " " + f);
    }

    static void check() {
        fly(Entry.DEEP, 1, 20);
        fly(Entry.DEEP, 2, 27);
        fly(Entry.DEEP, 2, 31);
        fly(Entry.SHALLOW, 2, 27);
        fly(Entry.OBSTRUCTED, 2, 27);
    }

    public static void main(String[] args) {
        check();
    }
}
