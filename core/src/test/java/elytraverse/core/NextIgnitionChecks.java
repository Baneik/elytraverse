package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

final class NextIgnitionChecks {
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");

    // A rolling window reveals a low side opening after departure. In
    // the longer tunnel a retained burn guide gets through the bend.
    private record Tunnel(int length, int width, int height, int gate, int drop, int radius, int sill, int depth) {
        Block read(Cell cell) {
            int x = cell.x(), y = cell.y() - 64, z = cell.z();
            if (y == -1 - drop && abs(x) <= 1 && abs(z - length) <= 1) return PAD;
            if (abs(x) > width || z < -30 || z > length + 25 || y < (z < gate ? 0 : -drop)
                    || y >= height) return WALL;
            if (z >= gate && z < gate + depth && (abs(x - 9) > radius || y < sill || y >= sill + 5)) return WALL;
            return Block.AIR;
        }

        void fly(boolean divert) {
            var task = Scenario.parseTask("""
                    flight 1
                    known -128 0 -128 127 180 220
                    start GROUND 0.5 64 0.5 0 0 0 0 0
                    gear 428 8 0
                    target pad 0.5 %d %d.5 0.6 0
                    limits 1000 8 0.35 0.2
                    transition 2
                    """.formatted(64 - drop, length));
            int[] center = {0};
            var map = new Terrain(task.known(), c -> abs(c.z() - center[0]) > 80 ? Block.UNKNOWN : read(c));
            var pilot = new Cruise(task, map, 1);
            var real = new Replay(task, new Terrain(task.known(), this::read));
            var f = real.initial();
            int fire = -100;
            while (f.result() == Replay.Result.RUNNING) {
                center[0] = (int) floor(f.position().z());
                var d = pilot.decideLive(true, false);
                var c = d.command();
                if (c == null) throw new AssertionError("lost gate " + d.status() + " " + f);
                if (c.actions().contains(Action.IGNITE)) fire = f.tick();
                if (pilot.seekAlternate()) {
                    if (!divert || fire != f.tick() || f.requested() != 1 || pilot.awaitingCoast()
                            || d.work() > 24_000 || d.preview().isEmpty())
                        throw new AssertionError("wrong diversion " + f);
                    var start = new Start(Mode.GLIDE, f.position(), f.velocity(), f.look());
                    var backup = Diversion.find(task, f, pilot.ignitionHoldUntil(), start, 428,
                            cell -> map.at(cell.x(), cell.y(), cell.z()));
                    if (backup.route() == null) throw new AssertionError(backup.status());
                }
                // Even if a site is unavailable, the original checked command
                // and its predicted successor must remain usable.
                int age = f.tick() - fire;
                f = real.frame(real.step(c.look(), c.actions(), age == Plan.ACK, age == 2 ? 27 : 0));
                var observed = pilot.observeLive(f.velocity());
                if (!observed.position().equals(f.position()) || observed.result() != f.result())
                    throw new AssertionError("gate drift " + f);
                if (pilot.seekAlternate()) return;
            }
            if (divert || f.result() != Replay.Result.SUCCESS || f.requested() != 2)
                throw new AssertionError("gate landing " + f);
        }
    }

    static void check() {
        new Tunnel(152, 14, 21, 107, 2, 6, 0, 7).fly(true);
        new Tunnel(192, 16, 32, 113, 0, 5, 1, 4).fly(false);
    }

    public static void main(String[] args) {
        check();
    }
}
