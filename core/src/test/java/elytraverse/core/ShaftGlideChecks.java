package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

/** Enter a lower tunnel from above, with and without space to coast through the opening. */
final class ShaftGlideChecks {
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");
    private enum Entry { WIDE, NARROW, LOWER_TUNNEL }
    private static final String TASK = """
            flight 1
            known -128 0 -128 128 200 256
            start GLIDE 0.5 %s 0.5 0 %s 0.2 0 0
            gear 428 8 0
            target pad 0.5 42 85.5 0.6 0
            limits 900 8 0.35 0.2
            """;

    private static Block read(Cell c, boolean narrow) {
        int x = c.x(), y = c.y(), z = c.z();
        if (y == 41 && abs(z - 85) <= 1 && abs(x) <= 1) return PAD;
        if (y < 42 || y >= 91 || abs(x) > 20 || z < -20 || z > 128) return WALL;
        int floor = narrow ? 67 : 63, roof = narrow ? 63 : 58, radius = narrow ? 1 : 2;
        if (narrow && y < 58 && z < 50 || y >= floor && abs(x) > 6) return WALL;
        if (y >= roof && z < 60 && (y < floor || z > 7)
                && (abs(x) > radius || z < -3 || z > radius)) return WALL;
        return Block.AIR;
    }

    private static void fly(Entry entry, int burn) {
        boolean below = entry == Entry.LOWER_TUNNEL;
        var task = Scenario.parseTask(TASK.formatted(below ? 47 : 70, below ? -.08 : -.6));
        var map = new Terrain(task.known(), c -> read(c, entry == Entry.NARROW));
        var pilot = new Cruise(task, map, 1);
        var real = new Replay(task, map);
        var f = real.initial();
        int ignition = -100, turns = 0;
        while (f.result() == Replay.Result.RUNNING && f.tick() < 150) {
            var d = pilot.decideLive(false, false);
            var c = d.command();
            if (c == null || pilot.seekAlternate()) throw new AssertionError(d.status() + " " + f);
            if (c.actions().contains(Action.IGNITE)) ignition = f.tick();
            // Only the wide shaft permits a glide. The narrow one needs
            // immediate thrust, as does normal acceleration in the tunnel.
            if (f.tick() == 0 && (ignition == 0) != (entry != Entry.WIDE))
                throw new AssertionError(entry + " " + c);
            int age = f.tick() - ignition;
            var before = f;
            f = real.frame(real.step(c.look(), c.actions(), age == Plan.ACK, age == 2 ? burn : 0));
            var predicted = pilot.observeLive(f.velocity());
            if (!predicted.position().equals(f.position()) || predicted.result() != f.result())
                throw new AssertionError("observation " + f);
            if (before.mode() == Mode.GLIDE && f.mode() == Mode.GLIDE
                    && Guidance.dot(Physics.prepare(before.look()).sight(), Physics.prepare(f.look()).sight())
                            < cos(toRadians(150))) turns++;
        }
        if (f.result() != Replay.Result.SUCCESS || f.requested() != 1 || turns > 2)
            throw new AssertionError(entry + " burn=" + burn + " turns=" + turns + " " + f);
    }

    static void check() {
        fly(Entry.WIDE, 20);
        fly(Entry.WIDE, 27);
        fly(Entry.WIDE, 31);
        fly(Entry.NARROW, 27);
        fly(Entry.LOWER_TUNNEL, 27);
    }

    public static void main(String[] args) {
        check();
    }
}
