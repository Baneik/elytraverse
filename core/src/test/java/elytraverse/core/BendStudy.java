package elytraverse.core;

import java.io.IOException;
import java.util.Locale;

import static elytraverse.core.Planner.DEFAULT_STEPS;
import static elytraverse.core.Planner.Status.*;

/** Compare fixed and variable steering durations without supplying a path to the solver. */
public final class BendStudy {
    // The only way out runs along +Z, across a gallery, then along +Z again.
    // A ceiling prevents shortcuts above the partitions.
    static String room(int offset, int targetShift) {
        if (offset < 3 || offset > 10) throw new IllegalArgumentException("expected offset 3 through 10");
        if (Math.abs((long) targetShift) > 3) throw new IllegalArgumentException("expected target shift -3 through 3");
        return """
                flight 1
                known -48 -16 -32 48 48 80
                fill 0 SOLID -1 -1 -2 12 3 12
                fill 0 AIR 0 0 -1 0 2 4
                fill 0 AIR 0 0 5 11 2 7
                fill 0 AIR %d 0 8 %d 2 12
                fill 0 SOLID:pad %d -1 39 %d -1 41
                start GROUND 0.5 0 0.5 0 0 0 0 0
                gear 100 1 0
                target pad %s 0 40.5 1.25 0
                limits 160 1 0.35 0.2
                """.formatted(offset - 1, offset + 1, targetShift - 1, targetShift + 1, targetShift + 0.5);
    }

    // Retry only an exhausted discrete queue. Both searches pay for verification.
    static Planner.Report retry(Scenario task, Planner.Report base) {
        int left = DEFAULT_STEPS - base.work().steps();
        return base.status() == EXHAUSTED && left > 0 ? Planner.withShortTurns(task, left) : base;
    }

    static int exitTick(Plan plan, int turns) {
        for (var frame : plan.trace()) {
            var p = frame.position();
            double forward = switch (turns) {
                case 0 -> p.z();
                case 1 -> 1 - p.x();
                case 2 -> 1 - p.z();
                case 3 -> p.x();
                default -> throw new IllegalArgumentException("invalid rotation");
            };
            if (forward >= 13 + Terrain.HALF_WIDTH) return frame.tick();
        }
        throw new AssertionError("flight never cleared the roof");
    }

    private static void record(String name, int turns, String method, Planner.Report report, int spent) {
        int steps = spent + report.work().steps();
        var plan = report.plan();
        if (steps > DEFAULT_STEPS || report.status() == VERIFICATION_FAILED
                || (name.equals("blocked") && plan != null)) throw new AssertionError(name);
        var end = plan == null ? null : plan.execute();
        if (end != null && end.result() != Replay.Result.SUCCESS) throw new AssertionError(name);
        System.out.printf(Locale.ROOT, "%s,%s,%s,%d,%s,%s,%s,%s%n", name, method, report.status(), steps,
                plan == null || turns < 0 ? "" : exitTick(plan, turns), end == null ? "" : end.contactTick(),
                end == null ? "" : end.tick(), end == null ? "" : end.requested());
    }

    private static void compare(String name, Scenario task, int turns) {
        var base = Planner.solve(task, DEFAULT_STEPS, 0);
        record(name, turns, "search", base, 0);
        record(name, turns, "short", Planner.withShortTurns(task, DEFAULT_STEPS), 0);
        var next = retry(task, base);
        record(name, turns, "retry", next, next == base ? 0 : base.work().steps());
    }

    public static void main(String... args) throws IOException {
        if ((args.length == 2 || args.length == 3) && (args[0].equals("--task") || args[0].equals("--flight"))) {
            String input = room(Integer.parseInt(args[1]), args.length == 3 ? Integer.parseInt(args[2]) : 0);
            if (args[0].equals("--flight")) {
                var task = Scenario.parseTask(input);
                var base = Planner.solve(task, DEFAULT_STEPS, 0);
                var result = retry(task, base);
                if (result.plan() == null) {
                    System.err.println(result.status());
                    System.exit(1);
                }
                input += result.plan().script();
                var end = Replay.run(Scenario.parse(input), f -> {});
                if (!end.equals(result.plan().execute())) throw new AssertionError("export diverged");
                System.err.println("search=" + base.status() + " retry=" + (result != base)
                        + " exit=" + exitTick(result.plan(), 0) + " stable=" + end.tick());
            }
            System.out.print(input);
            return;
        }
        if (args.length > 0) throw new IllegalArgumentException("usage: BendStudy [--task|--flight OFFSET [TARGET_SHIFT]]");
        System.out.println("task,method,status,steps,exitTick,contactTick,ticks,rockets");
        for (int offset = 3; offset <= 10; offset++) {
            var original = Scenario.parseTask(room(offset, 0));
            for (int side = 0; side < 2; side++) {
                var task = side == 0 ? original : PlannerChecks.transform(original, false);
                for (int turns = 0; turns < 4; turns++) {
                    compare("bend/" + offset + "/" + side + "/" + turns, task, turns);
                    task = PlannerChecks.transform(task, true);
                }
            }
            // Change only the outdoor goal, leaving the two bends untouched.
            for (int dx : new int[]{-3, -2, -1, 1, 2, 3}) {
                compare("shift/" + offset + "/" + dx, Scenario.parseTask(room(offset, dx)), 0);
            }
        }
        for (var entry : Compare.inputs().entrySet()) compare(entry.getKey(), entry.getValue(), -1);
    }
}
