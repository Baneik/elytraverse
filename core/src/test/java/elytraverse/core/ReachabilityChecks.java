package elytraverse.core;

import elytraverse.core.Physics.Look;
import elytraverse.core.Replay.Frame;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Random;

import static elytraverse.core.Reachability.Status.*;
import static java.lang.Math.*;

public final class ReachabilityChecks {
    private static final String LOW = """
            flight 1
            known -8 -4 -8 8 8 8
            fill 0 SOLID:pad -6 -1 -6 6 -1 6
            start GLIDE 0.5 0.1 0.5 0 -0.2 0.4 0 0
            gear 100 0 0
            target pad 0.5 0 0.65 0.1 0
            limits 140 0 0.35 0.2
            """;

    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }

    private static Reachability.Report solve(String text, boolean variable) {
        var report = Reachability.solve(Scenario.parseTask(text), variable);
        check(report.steps() <= Planner.DEFAULT_STEPS, "work limit");
        check((report.plan() != null) == (report.status() == REACHABLE), "missing or unverified plan");
        if (report.plan() != null) {
            var frames = new ArrayList<Frame>();
            var last = Replay.run(Scenario.parse(text + "\n" + report.plan().script()), frames::add);
            check(frames.equals(report.plan().trace()), "exported trajectory changed");
            check(last.result() == Replay.Result.SUCCESS && last.equals(report.plan().execute()), "execution");
        }
        return report;
    }

    private static void exclusions() {
        var low = solve(LOW, true);
        check(low.status() == UNREACHABLE && low.reason().contains("forced contact"), "missed forced slide");
        check(Replay.run(Scenario.parse(LOW + "control 50 180 0"), f -> {}).result() == Replay.Result.SLID_OUT,
                "expected touch followed by overshoot");
        // A plane crossing alone cannot force a touchdown. It needs a block under every possible path.
        for (String block : new String[]{"AIR", "UNKNOWN", "SLAB:pad"}) {
            check(solve(LOW + "fill 0 " + block + " 0 -1 0", true).status() == UNKNOWN, "assumed floor " + block);
        }
        String high = LOW.replace("0.5 0.1 0.5", "0.5 2.8 0.5");
        String actions = "control 15 180 0\ncontrol 40 0 0\n";
        for (int g = 1; g <= 5; g++) {
            String task = high + "transition " + g + "\n";
            var last = Replay.run(Scenario.parse(task + actions), f -> {});
            check(last.result() == Replay.Result.SUCCESS, "lost fixed-point witness");
            check(solve(task, true).status() != UNREACHABLE, "excluded a reachable target");
        }
        String exact = LOW.replace("0 -0.2 0.4", "0 -0.2 0").replace("0.65", "0.5").replace("140", "24");
        check(Replay.run(Scenario.parse(exact + "control 1 0 0\ncontrol 23 180 0"), f -> {}).result() == Replay.Result.SUCCESS,
                "shortest settling window");
        check(solve(exact, true).status() != UNREACHABLE, "excluded exact deadline");
        check(solve(exact.replace("24", "23"), true).status() == UNREACHABLE, "settling deadline");
    }

    private static void pitch() {
        // With no upward pitch or thrust, yaw cannot change the vertical sequence.
        Vec v = new Vec(0.8, -0.1, 0.3);
        var random = new Random(681);
        for (int i = 0; i < 2_000; i++) {
            var look = new Look(random.nextDouble(-360, 360), random.nextDouble(0, 89));
            Vec drift = Physics.glide(new Vec(0, v.y(), 0), look, false).move();
            Vec actual = Physics.glide(v, look, false).move();
            var heading = Physics.prepare(look).heading();
            Vec model = Physics.trim(v).withY(0).scale(GlidePath.A)
                    .add(heading.scale(GlidePath.B * Physics.trim(v).horizontal() + drift.horizontal()));
            PhysicsChecks.near("pitch sequence height", drift.y(), actual.y());
            PhysicsChecks.near("speed circle", 0, model.add(actual.scale(-1)).horizontal());
            v = actual;
        }
        var pull = new Look(0, -30);
        check(Physics.glide(v, pull, false).move().y() != Physics.glide(new Vec(0, v.y(), 0), pull, false).move().y(),
                "pull-up should depend on speed");
    }

    private static void sections() {
        var random = new Random(421);
        double drag = 0.9 * 0.98f;
        double sink = 0.02 * drag / (1 - drag);
        // Probe disk centers, near the constructed boundaries, and between them.
        for (double[] section : new double[][]{{3, 1.42}, {5, 4.04}, {10, 17.97}, {20, 71.03}}) {
            for (int i = 0; i < 64; i++) {
                double r = section[1] * (i == 0 ? 0 : i == 1 ? 1 : random.nextDouble());
                double angle = random.nextDouble(2 * PI);
                double x = r * sin(angle), z = r * cos(angle);
                int bx = (int) floor(x), bz = (int) floor(z);
                String task = """
                        flight 1
                        known -100 -8 -100 100 48 100
                        fill 0 SOLID:pad %d 2 %d
                        start GLIDE 0 %s 0 0 %s 0 0 0
                        gear 100 0 0
                        target pad %s 3 %s 0.1 0
                        limits 180 0 0.35 0.2
                        transition %d
                        """.formatted(bx, bz, section[0] + 3, -sink, x, z, i % 6);
                var report = solve(task, false);
                check(report.status() == REACHABLE && report.reason().equals("direct"), task + report.status());
                var contact = report.plan().trace().stream().filter(f -> f.contact() != null).findFirst().orElseThrow();
                check(contact.impact().horizontal() < Physics.MIN_SPEED, "residual momentum");
            }
        }
    }

    private static void momentum() {
        // Exact deadlines leave no time for a separate stop and restart.
        for (int lead : new int[]{0, 4, 12}) {
            for (int brake : new int[]{1, 4, 8, 12}) {
                for (int turn : new int[]{-90, 90}) {
                    String text = MomentumStudy.task(lead, brake, 37, turn, 0, false, brake % 6);
                    var result = solve(text, false);
                    check(result.status() == REACHABLE && result.reason().equals("direct"), text);
                    Frame touch = result.plan().trace().get(lead + 1 + brake);
                    check(touch.impact() != null && touch.impact().horizontal() <= Physics.MIN_SPEED, "brake");
                }
            }
        }
        // Taking the earliest possible switch over all headings misses this oblique approach.
        String oblique = MomentumStudy.task(8, 11, -24, 158, 30, false, 1);
        check(solve(oblique, false).status() == REACHABLE, "oblique momentum");
        String noPad = oblique.replace("SOLID:pad", "AIR");
        check(solve(noPad, false).status() == UNKNOWN, "accepted an unsupported endpoint");
        for (int yaw : new int[]{0, 37, 90, 180}) {
            for (int sign : new int[]{-1, 1}) {
                String split = MomentumStudy.task(6, 11, yaw, sign * 115, sign * 30, true, 2);
                var report = solve(split, false);
                check(report.status() == REACHABLE && report.reason().equals("direct"), split);
            }
        }
    }

    private static void movingApproach() {
        var task = Scenario.parseTask("""
                flight 1
                known -80 -4 -80 80 90 80
                fill 0 SOLID:pad -5 -1 -5 5 -1 5
                start GLIDE 0.5 40 -39.5 0 -0.4 1.7 0 30
                gear 200 0 0
                target pad 0.5 0 0.5 0.6 0
                limits 256 0 0.35 0.2
                """);
        var env = new Replay(task);
        env.initial();
        var map = env.snapshot();
        var shortRun = Reachability.smooth(task, 32, map);
        check(shortRun.path() == null && shortRun.cost() <= 32, "approach budget");
        var fit = Reachability.smooth(task, 3072, map);
        check(fit.path() != null && fit.cost() <= 3072, "moving approach");
        var frames = new ArrayList<Frame>();
        var end = Replay.run(Plan.schedule(task, fit.path()), frames::add);
        check(end.result() == Replay.Result.SUCCESS && end.requested() == 0, "approach execution");
        check(frames.get(end.contactTick()).impact().horizontal() < Physics.MIN_SPEED, "slide");
        for (Frame f : frames.subList(1, end.contactTick())) {
            check(f.look().pitch() < 90, "vertical dive");
            check(f.position().y() < 5 || task.target().distance(f.position()) >= 1, "overhead drop");
        }
        // An observation can invalidate even a previously verified long curve.
        var pilot = new Cruise(task, map, 1);
        var first = pilot.decide(false).command();
        check(first != null && first.look().equals(fit.path().getFirst().look()), "curve not selected");
        pilot.observe(env.frame(env.step(first.look(), first.actions())).velocity());
        var p = frames.get(8).position();
        var cell = new Terrain.Cell((int) floor(p.x()), (int) floor(p.y()), (int) floor(p.z()));
        map.fill(1, new Terrain.Box(cell, cell), Terrain.Block.UNKNOWN);
        var changed = pilot.decide(false);
        check(changed.command() == null && changed.status().equals("UNKNOWN"), "stale curve");
    }

    private static void brakingBoundary() {
        // Start just outside the exact rest envelope. The residual decays
        // geometrically and must lie within velocity trimming at contact.
        var impulse = new double[]{.017, .017, .017, .017, .017, .017};
        int n = impulse.length;
        var brake = new double[n + 1];
        double r = GlidePath.range(new Vec(0, 0, 1), impulse, n, brake);
        double required = (brake[1] + impulse[0]) / (GlidePath.A - GlidePath.B);
        var v = new Vec(0, 0, required + Physics.MIN_SPEED / 2);
        var goal = new Vec(0, 0, r);
        var path = new ArrayList<Scenario.Control>();
        check(GlidePath.single(goal, .1, v, impulse, n, brake, path, i -> true), "resume braking");
        check(path.size() == 1 && path.getFirst().ticks() == n, "extra braking turn");
        path.clear();
        check(!GlidePath.single(goal.scale(-1), .1, v, impulse, n, brake, path, i -> true),
                "braking missed goal");
        var fast = new Vec(0, 0, required + 2 * Physics.MIN_SPEED);
        check(!GlidePath.single(goal, .1, fast, impulse, n, brake, path, i -> true), "braking excess");
    }

    public static void main(String... args) throws IOException {
        movingApproach();
        brakingBoundary();
        exclusions();
        pitch();
        sections();
        SectionChecks.main();
        momentum();
        for (String name : new String[]{"air", "climb", "glide"}) {
            String text = PlannerChecks.read(name);
            var report = solve(text, true);
            check(report.status() == REACHABLE, "failed " + name);
            check(solve(text, true).plan().script().equals(report.plan().script()), "non-determinism");
        }
        for (String name : new String[]{"air", "climb"}) {
            String shortTask = PlannerChecks.read(name).replace("limits 140 ", "limits 95 ");
            var report = solve(shortTask, true);
            check(report.status() == REACHABLE && report.plan().trace().getLast().tick() <= 95, "deadline " + name);
        }
        check(solve(PlannerChecks.read("exit"), true).status() != UNREACHABLE, "excluded rear exit");
        var blocked = solve(PlannerChecks.read("blocked"), true);
        check(blocked.status() == UNKNOWN && blocked.steps() == 1 && blocked.replays() == 0,
                "continued after blocked jump");
        System.out.println("Reachability checks passed");
    }
}
