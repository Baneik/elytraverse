package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

import java.util.*;

/** A short low ceiling first enters sight after takeoff in a straight tunnel. */
final class CorridorTurnChecks {
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");
    private static final Box MAP = new Box(new Cell(-128, 0, -128), new Cell(128, 200, 640));

    private static Block block(Cell c) {
        if (c.y() == 63 && abs(c.z() - 320) <= 1 && abs(c.x()) <= 1) return PAD;
        int roof = c.z() >= 176 && c.z() < 182 ? 70 : 78;
        if (c.y() < 64 || c.y() >= roof || abs(c.x()) > 18 || c.z() < -32 || c.z() > 352)
            return WALL;
        return Block.AIR;
    }

    private record Result(int delay, int burn, String status, int ticks, int rockets, int reversals, int longest) {}

    private static Result fly(int delay, int burn) {
        var start = new Start(Mode.GROUND, new Vec(.5, 64, .5), Vec.ZERO, new Physics.Look(0, 0));
        var task = new Scenario(MAP, start, new Gear(428, 12, 0),
                new Target("pad", new Vec(.5, 64, 320.5), .6, 0), new Limits(1300, 12, .35, .2), 2,
                List.of(), Map.of(), Set.of(), Map.of(), Set.of());
        class View {
            int z;

            Block read(Cell cell) {
                return abs(cell.z() - z) > 96 ? Block.UNKNOWN : block(cell);
            }
        }
        var view = new View();
        var pilot = new Cruise(task, new Terrain(MAP, view::read), 1);
        var real = new Replay(task, new Terrain(MAP, CorridorTurnChecks::block));
        var f = real.initial();
        int fire = -1000, reversals = 0, streak = 0, longest = 0;
        while (f.result() == Replay.Result.RUNNING) {
            view.z = (int) floor(f.position().z());
            var d = pilot.decide(false);
            var c = d.command();
            if (c == null) return new Result(delay, burn, d.status(), f.tick(), f.requested(), reversals, longest);
            if (f.tick() == 0 && !pilot.estimate().enough()) throw new AssertionError("departure estimate");
            if (c.actions().contains(Action.IGNITE)) fire = f.tick() + 1;
            int age = f.tick() + 1 - fire;
            var previous = f;
            f = real.frame(real.step(c.look(), c.actions(), age == Plan.ACK, age == delay ? burn : 0));
            var expected = pilot.observeLive(f.velocity());
            if (!f.position().equals(expected.position()) || !f.velocity().equals(expected.velocity())
                    || f.result() != expected.result() || f.requested() != expected.requested())
                throw new AssertionError("execution " + f);
            // Exclude terminal braking and measure the sight line in 3D across yaw wrap.
            if (previous.mode() != Mode.GLIDE || f.mode() != Mode.GLIDE
                    || task.target().distance(previous.position()) <= 45) {
                streak = 0;
                continue;
            }
            var a = Physics.prepare(previous.look()).sight();
            var b = Physics.prepare(f.look()).sight();
            if (a.x() * b.x() + a.y() * b.y() + a.z() * b.z() < cos(toRadians(150))) {
                reversals++;
                longest = max(longest, ++streak);
            } else streak = 0;
        }
        return new Result(delay, burn, f.result().name(), f.tick(), f.requested(), reversals, longest);
    }

    static void check() {
        var results = List.of(fly(1, 22), fly(1, 25), fly(2, 26));
        for (var r : results)
            if (!r.status.equals("SUCCESS") || r.longest > 3 || r.reversals > 8 || r.ticks > 420 || r.rockets > 6)
                throw new AssertionError("low ceiling " + results);
    }

    public static void main(String[] args) {
        check();
    }
}
