package elytraverse.core;

import elytraverse.core.Scenario.Start;
import elytraverse.core.Scenario.Target;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.BiFunction;

/** Run two compiled solvers in one JVM, alternating order on the same inputs. */
public final class Compare {
    private static final int STEPS = 200_000;

    static Map<String, Scenario> inputs() throws IOException {
        var cases = Baseline.tasks();
        var random = new Random(202603);
        double[] radii = {1.25, 0.6, 0.25, 0.1};
        for (String name : PlannerChecks.ROUTES) {
            Scenario base = cases.get(name);
            var s = base.start();
            var g = base.target();
            for (int i = 0; i < 20; i++) {
                var start = new Start(s.mode(), offset(s.position(), random, 0.24),
                        offset(s.velocity(), random, 0.04), s.look());
                var goal = new Target(g.surface(), offset(g.center(), random, 0.4),
                        radii[i % radii.length], g.tolerance());
                cases.put(name + "/vary/" + i, new Scenario(base.known(), start, base.gear(), goal, base.limits(),
                        base.glideTicks(), List.of(), base.edits(), Set.of(), Map.of(), Set.of()));
            }
        }
        return cases;
    }

    private static Vec offset(Vec v, Random random, double size) {
        return v.add(new Vec(random.nextDouble(-size, size), 0, random.nextDouble(-size, size)));
    }

    // Only JDK types cross the class loader boundary. The timed region has no reflection or I/O.
    public static final class Runner implements BiFunction<String, Integer, Map.Entry<String, String>> {
        private final Map<String, Scenario> cases;

        public Runner() throws IOException {
            cases = inputs();
        }

        @Override
        public Map.Entry<String, String> apply(String name, Integer timeout) {
            Scenario task = cases.get(name);
            long start = System.nanoTime();
            var report = Planner.solve(task, STEPS, timeout);
            long elapsed = System.nanoTime() - start;
            var work = report.work();
            var plan = report.plan();
            if (work.steps() > STEPS || (plan != null) != (report.status() == Planner.Status.VERIFIED)) {
                throw new AssertionError("invalid solver report for " + name);
            }
            var end = plan == null ? null : plan.execute();
            if (end != null && end.result() != Replay.Result.SUCCESS) throw new AssertionError(name);
            String summary = report.status() + "," + work.steps() + "," + work.sweeps() + ","
                    + (end == null ? "," : end.tick() + "," + end.requested()) + "," + elapsed;
            return Map.entry(summary, plan == null ? "" : plan.script());
        }
    }

    @SuppressWarnings("unchecked")
    public static void main(String... args) throws Exception {
        if (args.length < 1 || args.length > 2) {
            throw new IllegalArgumentException("usage: Compare BASE_CLASSES [timeoutMillis]");
        }
        Path base = Path.of(args[0]);
        if (!Files.isRegularFile(base.resolve("elytraverse/core/Planner.class"))) {
            throw new IllegalArgumentException("missing compiled baseline planner");
        }
        int timeout = args.length == 2 ? Integer.parseInt(args[1]) : 0;
        URL tests = Compare.class.getProtectionDomain().getCodeSource().getLocation();
        try (var loader = new URLClassLoader(new URL[]{base.toUri().toURL(), tests},
                ClassLoader.getPlatformClassLoader())) {
            var before = (BiFunction<String, Integer, Map.Entry<String, String>>)
                    loader.loadClass(Runner.class.getName()).getConstructor().newInstance();
            var after = new Runner();
            System.out.println("round,task,oldStatus,oldSteps,oldSweeps,oldTicks,oldRockets,oldNs,"
                    + "newStatus,newSteps,newSweeps,newTicks,newRockets,newNs,sameActions");
            for (int round = -3; round < 6; round++) {
                for (String name : after.cases.keySet()) {
                    boolean oldFirst = (round & 1) == 0;
                    var a = oldFirst ? before.apply(name, timeout) : after.apply(name, timeout);
                    var b = oldFirst ? after.apply(name, timeout) : before.apply(name, timeout);
                    if (round < 0) continue;
                    String pair = oldFirst ? a.getKey() + "," + b.getKey() : b.getKey() + "," + a.getKey();
                    System.out.println(round + "," + name + "," + pair + "," + a.getValue().equals(b.getValue()));
                }
            }
        }
    }
}
