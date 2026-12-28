package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;

import static java.lang.Math.*;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Pair terminal approaches without exposing future terrain or changing the incoming state. */
public final class ApproachStudy {
    private static final Block PAD = new Block(Shape.SOLID, "pad");
    private static final Block WALL = new Block(Shape.SOLID, "");

    private static Scenario fixture(int width, int gap, int sample) {
        var edits = new ArrayList<Edit>();
        edits.add(new Edit(new Box(new Cell(-15, 63, -15), new Cell(15, 63, 15)), PAD));
        if (width > 0) {
            int r = width / 2;
            edits.add(
                    new Edit(new Box(new Cell(-r, 64 + gap, -r), new Cell(r, 65 + gap, r)), WALL));
        }
        double a = sample * PI * (3 - sqrt(5));
        var axis = new Vec(sin(a), 0, cos(a));
        var p = new Vec(.5, 76 + sample % 6, .5).add(axis.scale(-6));
        var v = axis.scale(.75 + sample % 5 * .25).withY(-.15 - sample % 3 * .05);
        return new Scenario(
                new Box(new Cell(-24, 58, -24), new Cell(24, 128, 24)),
                new Start(Mode.GLIDE, p, v, GlidePath.look(a, 0)),
                new Gear(200, 0, 0),
                new Target("pad", new Vec(.5, 64, .5), .6, 0),
                new Limits(360, 0, .35, .2),
                2,
                List.of(),
                Map.of(0, edits),
                Set.of(),
                Map.of(),
                Set.of());
    }

    record Result(
            String status, int ticks, int turns, int work, int peak, double distance, long nanos) {}

    private static Result fly(Scenario task) {
        task.requireStaticTask();
        if (task.start().mode() != Mode.GLIDE
                || task.gear().boostTicks() != 0
                || task.gear().rockets() != 0)
            throw new IllegalArgumentException("expected unpowered approach");
        var env = new Replay(task);
        var state = env.initial();
        var copy = new Replay(task);
        copy.initial();
        var pilot = new Cruise(task, copy.snapshot(), 1);
        int turns = 0, work = 0, peak = 0;
        long nanos = 0;
        String status = state.result().name();
        while (state.result() == Replay.Result.RUNNING) {
            long then = System.nanoTime();
            var d = pilot.decide(false);
            nanos += System.nanoTime() - then;
            work += d.work();
            peak = max(peak, d.work());
            if (d.command() == null) {
                status = d.status();
                break;
            }
            var c = d.command();
            var next = env.frame(env.step(c.look(), c.actions()));
            if (!pilot.observe(next.velocity()).equals(next))
                throw new AssertionError("state mismatch");
            if (next.mode() == Mode.GLIDE
                    && Guidance.dist(
                                    Physics.prepare(state.look()).sight(),
                                    Physics.prepare(c.look()).sight())
                            > 2 * sin(toRadians(75))) turns++;
            if (next.impact() != null && next.impact().horizontal() >= Physics.MIN_SPEED)
                throw new AssertionError("residual slide");
            state = next;
            status = state.result().name();
        }
        return new Result(
                status,
                state.tick(),
                turns,
                work,
                peak,
                task.target().distance(state.position()),
                nanos);
    }

    private static Scenario opening(int x, int z, int gap, Block aperture) {
        var base = fixture(0, 0, 0);
        var edits = new ArrayList<>(base.edits().get(0));
        int y = 64 + gap;
        edits.add(new Edit(new Box(new Cell(-5, y, -5), new Cell(5, y + 1, 5)), WALL));
        edits.add(new Edit(new Box(new Cell(x, y, z), new Cell(x, y + 1, z)), aperture));
        return new Scenario(
                base.known(),
                new Start(
                        Mode.GLIDE, new Vec(.5, 76, .5), new Vec(0, -.15, 0), GlidePath.look(0, 0)),
                base.gear(),
                base.target(),
                base.limits(),
                base.glideTicks(),
                List.of(),
                Map.of(0, edits),
                Set.of(),
                Map.of(),
                Set.of());
    }

    private static void checkOpening() {
        for (int gap : new int[] {2, 4, 8}) {
            for (int sign : new int[] {-1, 1}) {
                for (var task :
                        List.of(
                                opening(sign, 0, gap, Block.AIR),
                                opening(0, sign, gap, Block.AIR))) {
                    var result = fly(task);
                    if (!result.status.equals("SUCCESS") || result.peak > 8000)
                        throw new AssertionError("offset opening " + result);
                }
            }
        }
        for (var block : List.of(Block.UNKNOWN, WALL, new Block(Shape.DANGER, ""))) {
            var task = opening(1, 0, 4, block);
            var env = new Replay(task);
            env.initial();
            var r = Reachability.close(task, 5632, env.snapshot(), true);
            if (r.path() != null || r.cost() > 5632) throw new AssertionError("closed opening");
        }
        // Revoke the only opening just before reaching the obstruction.
        var task = opening(1, 0, 4, Block.AIR);
        var env = new Replay(task);
        var state = env.initial();
        var map = env.snapshot();
        var pilot = new Cruise(task, map, 1);
        while (state.position().y() > 71) {
            var c = pilot.decide(false).command();
            if (c == null) throw new AssertionError("missing approach");
            state = env.frame(env.step(c.look(), c.actions()));
            pilot.observe(state.velocity());
        }
        map.fill(state.tick(), new Box(new Cell(1, 68, 0), new Cell(1, 69, 0)), Block.UNKNOWN);
        var next = pilot.decide(false);
        if (next.command() != null || !next.status().equals("UNKNOWN"))
            throw new AssertionError("stale opening");
    }

    static void check() {
        checkOpening();
        for (int gap : new int[] {2, 3, 5}) {
            for (int sample : new int[] {0, 7, 14, 21}) {
                var result = fly(fixture(3, gap, sample));
                if (!result.status.equals("SUCCESS") || result.distance > .6 || result.peak > 8000)
                    throw new AssertionError("covered approach " + result);
            }
        }
        // A complete simulated suffix does not authorize following it after a map change.
        var task = fixture(3, 2, 0);
        var env = new Replay(task);
        env.initial();
        var map = env.snapshot();
        var pilot = new Cruise(task, map, 1);
        var first = pilot.decide(true);
        if (first.command() == null || first.preview().size() < 3)
            throw new AssertionError("approach");
        var c = first.command();
        pilot.observe(env.frame(env.step(c.look(), c.actions())).velocity());
        map.fill(1, new Box(new Cell(-15, 71, -15), new Cell(15, 85, 15)), Block.UNKNOWN);
        var next = pilot.decide(false);
        if (next.command() != null || !next.status().equals("UNKNOWN"))
            throw new AssertionError("stale clearance");
    }

    private static void row(String id, Scenario task) {
        var r = fly(task);
        System.out.printf(
                Locale.ROOT,
                "%s,%s,%d,%d,%d,%d,%.6f,%d%n",
                id,
                r.status,
                r.ticks,
                r.turns,
                r.work,
                r.peak,
                r.distance,
                r.nanos);
    }

    public static void main(String... args) throws IOException {
        System.out.println("id,status,ticks,turns,work,peak,distance,ns");
        if (args.length > 0) {
            for (String path : args) {
                var file = Path.of(path);
                row(file.getFileName().toString(), Scenario.parseTask(Files.readString(file)));
            }
            return;
        }
        for (int width : new int[] {0, 1, 3, 5}) {
            for (int gap : new int[] {2, 3, 5, 7}) {
                if (width == 0 && gap != 2) continue;
                for (int i = 0; i < 24; i++)
                    row(width + "-" + gap + "-" + i, fixture(width, gap, i));
            }
        }
    }
}
