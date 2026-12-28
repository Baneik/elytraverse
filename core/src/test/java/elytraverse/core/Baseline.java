package elytraverse.core;

import elytraverse.core.Scenario.Target;

import java.io.IOException;
import java.util.*;

/** Repeatable development inputs. Only the solve call is timed. */
public final class Baseline {
    static Map<String, Scenario> tasks() throws IOException {
        Map<String, Scenario> tasks = new LinkedHashMap<>();
        for (String name : PlannerChecks.ROUTES) tasks.put(name, Scenario.parseTask(PlannerChecks.read(name)));
        tasks.put("blocked", Scenario.parseTask(PlannerChecks.read("blocked")));
        for (String name : PlannerChecks.ROUTES) {
            Scenario base = tasks.get(name);
            var g = base.target();
            for (double dx : new double[]{0, 0.18, -0.18, 0.35, -0.35}) {
                var target = new Target(g.surface(), g.center().add(new Vec(dx, 0, 0)), 0.1, g.tolerance());
                tasks.put(name + "/tight/" + dx, new Scenario(base.known(), base.start(), base.gear(), target,
                        base.limits(), base.glideTicks(), List.of(), base.edits(), Set.of(), Map.of(), Set.of()));
            }
        }
        return tasks;
    }

    public static void main(String... args) throws IOException {
        var tasks = tasks();
        final int warmup = 3, repeats = 21;
        Map<String, long[]> times = new LinkedHashMap<>();
        Map<String, Planner.Report> results = new HashMap<>();
        for (int round = -warmup; round < repeats; round++) {
            for (var entry : tasks.entrySet()) {
                String name = entry.getKey();
                Scenario input = entry.getValue();
                long start = System.nanoTime();
                var report = Planner.solve(input, Planner.DEFAULT_STEPS, 0);
                long duration = System.nanoTime() - start;
                if (report.plan() != null) report.plan().execute();
                if (round < 0) continue;
                times.computeIfAbsent(name, key -> new long[repeats])[round] = duration;
                var previous = results.put(name, report);
                if (previous != null && (report.status() != previous.status() || !report.work().equals(previous.work()))) {
                    throw new AssertionError("inconsistent work for " + name);
                }
            }
        }
        System.out.println("task,status,ticks,rockets,expanded,steps,fitSteps,verificationSteps,sweeps,emptySweeps,medianMs,p95Ms,maxMs");
        times.forEach((name, samples) -> {
            Arrays.sort(samples);
            var report = results.get(name);
            var work = report.work();
            var end = report.plan() == null ? null : report.plan().trace().getLast();
            System.out.printf(Locale.ROOT, "%s,%s,%s,%s,%d,%d,%d,%d,%d,%d,%.4f,%.4f,%.4f%n", name, report.status(),
                    end == null ? "" : end.tick(), end == null ? "" : end.requested(), work.expanded(),
                    work.steps(), work.fitSteps(), work.verificationSteps(), work.sweeps(), work.emptySweeps(),
                    samples[repeats / 2] / 1e6, samples[(int) Math.ceil(repeats * 0.95) - 1] / 1e6,
                    samples[repeats - 1] / 1e6);
        });
    }
}
