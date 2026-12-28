package elytraverse.core;

import elytraverse.core.Scenario.*;

import java.io.IOException;
import java.util.*;

import static elytraverse.core.Planner.DEFAULT_STEPS;

/** Compare methods from the original task without borrowing successful prefixes. */
public final class ReachabilityStudy {
    private enum Method { SEARCH, LEVEL, PITCH, COMBINED, REFINE }

    private record Outcome(String status, Plan plan, int steps, int envelope, int replays) {}

    private static boolean better(Plan candidate, Plan fallback) {
        if (candidate == null) return false;
        var a = candidate.trace().getLast();
        var b = fallback.trace().getLast();
        return a.requested() < b.requested() || (a.requested() == b.requested() && a.tick() < b.tick());
    }

    private static Outcome run(Scenario task, Method method) {
        int spent = 0, envelope = 0, replays = 0;
        Plan fallback = null;
        if (method != Method.SEARCH) {
            var result = Reachability.solve(task, method != Method.LEVEL);
            spent = result.steps();
            envelope = result.envelopeSteps();
            replays = result.replays();
            fallback = result.plan();
            if (method == Method.LEVEL || method == Method.PITCH || spent == DEFAULT_STEPS
                    || result.status() == Reachability.Status.UNREACHABLE
                    || (method == Method.COMBINED && fallback != null)) {
                return new Outcome(result.status().name(), fallback, spent, envelope, replays);
            }
        }
        var search = Planner.solve(task, DEFAULT_STEPS - spent, 0);
        spent += search.work().steps();
        if (fallback != null && !better(search.plan(), fallback)) {
            return new Outcome("REACHABLE", fallback, spent, envelope, replays);
        }
        return new Outcome(search.status().name(), search.plan(), spent, envelope, replays);
    }

    // Each pre-contact state of a successful plan has a witness for the remaining flight.
    // Skip outstanding rocket events, which cannot be represented by a static initial state.
    private static int checkExclusions(Scenario task, Plan plan) {
        int checked = 0;
        for (var frame : plan.trace()) {
            if (frame.mode() != Mode.GLIDE || frame.pending() || frame.awaitingThrust()) continue;
            var start = new Start(frame.mode(), frame.position(), frame.velocity(), frame.look());
            var gear = new Gear(task.gear().durability(), frame.available(), frame.boostLeft());
            var l = task.limits();
            var limits = new Limits(l.ticks() - frame.tick(), l.rockets() - frame.requested(), l.horizontal(), l.descent());
            var tail = new Scenario(task.known(), start, gear, task.target(), limits, task.glideTicks(),
                    List.of(), task.edits(), Set.of(), Map.of(), Set.of());
            String proof = Reachability.exclusion(tail);
            if (proof != null) throw new AssertionError("excluded witness at " + frame.tick() + " " + proof);
            checked++;
        }
        return checked;
    }

    private static void measure(String name, Scenario task, Method method, int round) {
        long start = System.nanoTime();
        var result = run(task, method);
        long elapsed = System.nanoTime() - start;
        var plan = result.plan();
        if (result.steps > DEFAULT_STEPS || (name.equals("blocked") && plan != null)) {
            throw new AssertionError(name + " " + method);
        }
        var end = plan == null ? null : plan.execute();
        if (end != null && end.result() != Replay.Result.SUCCESS) throw new AssertionError(name);
        int checked = plan == null ? 0 : checkExclusions(task, plan);
        if (round >= 0) {
            var goal = task.target();
            System.out.printf(Locale.ROOT, "%s,%s,%s,%d,%d,%d,%s,%s,%d,%d,%d,%s,%s,%s%n",
                    name, method.name().toLowerCase(Locale.ROOT), result.status, result.steps,
                    result.envelope, result.replays, end == null ? "" : end.tick(),
                    end == null ? "" : end.requested(), checked, round, elapsed, goal.radius(),
                    end == null ? "" : goal.distance(end.position()), plan == null ? "" : plan.minMargin());
        }
    }

    public static void main(String... args) throws IOException {
        if (args.length > 1 || (args.length == 1 && !args[0].equals("--timing"))) {
            throw new IllegalArgumentException("usage: ReachabilityStudy [--timing]");
        }
        boolean timing = args.length == 1;
        var tasks = Compare.inputs();
        var methods = new ArrayList<>(List.of(Method.values()));
        System.out.println("task,method,status,steps,envelopeSteps,constructionReplays,ticks,rockets,checkedStates,"
                + "round,ns,radius,finalError,minMargin");
        // Rotate the first method so each gets every slot equally often.
        for (int round = timing ? -3 : 0; round < (timing ? 10 : 1); round++) {
            for (var entry : tasks.entrySet()) {
                for (Method method : methods) measure(entry.getKey(), entry.getValue(), method, round);
            }
            Collections.rotate(methods, 1);
        }
    }
}
