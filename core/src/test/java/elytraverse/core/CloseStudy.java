package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

import java.util.*;

/** Measure the last burn separately from the unpowered touchdown. */
public final class CloseStudy {
    private static final Block PAD = new Block(Shape.SOLID, "pad");
    private static final Block SOLID = new Block(Shape.SOLID, "");

    private record Sample(String status, int ticks, int rockets, int turns, int powered,
                          double degrees, double side, int work) {}

    private static Sample run(boolean air, int distance, int rise, int tier, int delay, int offset) {
        var goal = new Vec(.5, 64 + rise, distance + .5);
        var start = air
                ? new Start(Mode.GLIDE, new Vec(.5, 66, .5), new Vec(0, -.06, .6), new Physics.Look(0, 0))
                : new Start(Mode.GROUND, new Vec(.5, 64, .5), Vec.ZERO, new Physics.Look(0, 0));
        var task = new Scenario(new Box(new Cell(-100, -64, -100), new Cell(100, 319, 200)),
                start,
                new Gear(400, 4, 0), new Target("pad", goal, .6, 0), new Limits(800, 4, .35, .2),
                2, List.of(), Map.of(), Set.of(), Map.of(), Set.of());
        var map = new Terrain(task.known(), c -> {
            if (abs(c.x()) <= 1 && abs(c.z() - distance) <= 1 && c.y() == 63 + rise) return PAD;
            return c.y() == 63 && (rise == 0 || abs(c.x()) < 2 && abs(c.z()) < 2) ? SOLID : Block.AIR;
        });
        var pilot = new Cruise(task, map, tier);
        var sim = new Replay(task, map);
        var f = sim.initial();
        int fire = -100, turns = 0, powered = 0, work = 0;
        double sum = 0, maxDist = 0;
        String status = null;
        while (f.result() == Replay.Result.RUNNING) {
            var d = pilot.decide(false);
            work += d.work();
            var c = d.command();
            if (c == null) {
                status = d.status();
                break;
            }
            if (f.tick() == 0 && !pilot.estimate().enough()) {
                status = "ESTIMATE";
                break;
            }
            if (c.actions().contains(Action.IGNITE)) fire = f.tick() + 1;
            int age = f.tick() + 1 - fire;
            var next = sim.frame(sim.step(c.look(), c.actions(), age == 1,
                    age == delay ? 10 * (tier + 1) + offset : 0));
            if (f.mode() == Mode.GLIDE && next.mode() == Mode.GLIDE) {
                var a = Physics.prepare(f.look()).sight();
                var b = Physics.prepare(next.look()).sight();
                double angle = toDegrees(2 * asin(min(1, Guidance.dist(a, b) / 2)));
                if (angle > 90) {
                    turns++;
                    if (next.thrust()) powered++;
                }
                sum += angle;
                maxDist = max(maxDist, abs(f.position().x() - goal.x()));
            }
            var predicted = pilot.observe(next.velocity());
            if (!predicted.position().equals(next.position()) || !predicted.velocity().equals(next.velocity()))
                throw new AssertionError("drift");
            f = next;
        }
        return new Sample(status == null ? f.result().name() : status, f.tick(), f.requested(),
                turns, powered, sum, maxDist, work);
    }

    static void check() {
        for (int delay = 1; delay <= 2; delay++)
            for (int offset : new int[] {0, 11}) {
                var a = run(true, 16, 0, 1, delay, offset);
                if (!a.status.equals("SUCCESS") || a.rockets != 1 || a.powered != 0)
                    throw new AssertionError("powered arrival " + a);
            }
    }

    public static void main(String[] args) {
        boolean air = Boolean.getBoolean("airborne");
        System.out.println("distance,rise,tier,delay,offset,status,ticks,rockets,turns,powered,degrees,side,work");
        for (int d : new int[] {4, 8, 12, 16, 24, 32, 48, 72})
            for (int rise : new int[] {-6, 0, 12, 28})
                for (int tier = 1; tier <= 3; tier++)
                    for (int delay = 1; delay <= 2; delay++)
                        for (int offset = 0; offset < 12; offset++) {
                            var a = run(air, d, rise, tier, delay, offset);
                            System.out.printf(Locale.ROOT, "%d,%d,%d,%d,%d,%s,%d,%d,%d,%d,%.0f,%.2f,%d%n",
                                    d, rise, tier, delay, offset, a.status, a.ticks, a.rockets, a.turns,
                                    a.powered, a.degrees, a.side, a.work);
                        }
    }
}
