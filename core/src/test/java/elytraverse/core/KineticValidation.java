package elytraverse.core;

import static elytraverse.core.KineticReplay.*;
import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;

/**
 * Offline action trials on CavernStudy pairs. Only ORACLE plans from the sampled
 * timings. BLIND, FIXED and MIXED replay the same 2/20 plan used for BASELINE.
 * ROLLING replans after observed divergence, with a separate budget per search.
 * BRANCH must cover all single-rocket timings by observing the resulting velocity.
 * BRANCH32 also tests an extra impulse after the longest nominal burn.
 */
final class KineticValidation {
    private static final int BUDGET = 165_000;
    private enum Profile { BASELINE, ORACLE, BLIND, FIXED, MIXED, BRANCH, BRANCH32, ROLLING }
    private final CavernStudy data;
    private final int window, id, width;
    private final Scenario task;
    private int reads;

    private KineticValidation(CavernStudy data, int window, int id, int width) {
        this.data = data;
        this.window = window;
        this.id = id;
        this.width = width;
        task = CavernStudy.task(data.pair(id));
    }

    private Block read(Cell c) {
        return data.read(c, task.target().center());
    }

    // The planning window never follows the simulated player. The independent
    // physical replay uses the original snapshot, outside the search read count.
    private Terrain view() {
        var start = task.start().position();
        reads = 0;
        return new Terrain(task.known(), c -> {
            reads++;
            if (window > 0 && (abs(c.x() - floor(start.x())) > window
                    || abs(c.z() - floor(start.z())) > window)) return Block.UNKNOWN;
            return read(c);
        });
    }

    private Terrain truth() {
        return new Terrain(task.known(), this::read);
    }

    private void row(Profile profile, Timing actual, Outcome end, int steps, int searches, int peak, int reads) {
        if (peak > BUDGET) throw new AssertionError("exceeded per-search budget");
        var delays = actual.delays();
        var durations = actual.durations();
        System.out.printf(Locale.ROOT, "%d,%d,%s,%d,%s,%d,%d,%d,%d,%s,%d,%d,%d,%d,%d,%d%n",
                id, window, Physics.MODEL, width, profile, delays[0], durations[0],
                delays.length > 1 ? delays[1] : 0, durations.length > 1 ? durations[1] : 0,
                end.status(), end.ticks(), end.rockets(), steps, searches, peak, reads);
    }

    private record Trial(ActionSearch.Result search, int reads) {}

    private Trial plan(Timing prior) {
        var result = ActionSearch.solve(task, view(), width, BUDGET, prior.delays(), prior.durations());
        return new Trial(result, reads);
    }

    private void replay(Profile profile, Trial trial, Timing actual) {
        var plan = trial.search.controls();
        var end = fixed(task, truth(), actual, plan);
        if (!plan.isEmpty() && (profile == Profile.BASELINE || profile == Profile.ORACLE)
                && (!end.status().equals("SUCCESS") || end.ticks() != plan.size()))
            throw new AssertionError("inconsistent verified path " + end);
        row(profile, actual, end, trial.search.steps(), 1, trial.search.steps(), trial.reads);
    }

    private void branch(Profile profile) {
        boolean extra = profile == Profile.BRANCH32;
        int count = extra ? 26 : 24;
        var batch = ActionSearch.branch(task, view(), width, BUDGET, extra);
        int cost = reads;
        if (!batch.paths().isEmpty() && batch.paths().size() != count) throw new AssertionError("missing branch");
        var policy = batch.paths().isEmpty() ? null : compile(task, view(), batch.paths());
        for (int i = 0; i < count; i++) {
            var actual = Timing.single(i, count);
            var end = policy == null ? new Outcome("NO_PLAN", 0, 0) : policy.fly(task, truth(), actual);
            if (policy != null && !end.status().equals("SUCCESS"))
                throw new AssertionError("unverified observation branch " + end);
            row(profile, actual, end, batch.steps(), 1, batch.steps(), cost);
        }
    }

    private void rolling(Timing actual) {
        var pilot = ActionSearch.rolling(task, view(), width, BUDGET);
        var end = run(task, truth(), actual, pilot::next, pilot::observe);
        if (pilot.ambiguous()) end = new Outcome("AMBIGUOUS", end.ticks(), end.rockets());
        row(Profile.ROLLING, actual, end, pilot.steps(), pilot.searches(), pilot.peakSteps(), reads);
    }

    private void test(List<Profile> profiles) {
        int count = task.gear().rockets();
        var nominal = Timing.repeat(count, Plan.DELAY, Plan.BURN);
        Trial blind = null;
        for (var profile : profiles) {
            if (blind == null && (profile == Profile.BASELINE || profile == Profile.BLIND
                    || profile == Profile.FIXED || profile == Profile.MIXED)) blind = plan(nominal);
            switch (profile) {
                case BRANCH, BRANCH32 -> branch(profile);
                case BASELINE -> replay(profile, blind, nominal);
                case ORACLE, BLIND, ROLLING -> {
                    for (int delay = 1; delay <= 2; delay++) {
                        var actual = Timing.sampled(count, id, delay);
                        if (profile == Profile.ROLLING) rolling(actual);
                        else replay(profile, profile == Profile.ORACLE ? plan(actual) : blind, actual);
                    }
                }
                case FIXED, MIXED -> {
                    for (int delay = 1; delay <= 2; delay++) {
                        for (int offset = 0; offset < 12; offset++) {
                            var actual = profile == Profile.FIXED ? Timing.repeat(count, delay, Plan.BURN + offset)
                                    : Timing.repeat(count, 3 - delay, Plan.BURN + 11 - offset);
                            actual.delays()[0] = delay;
                            actual.durations()[0] = Plan.BURN + offset;
                            replay(profile, blind, actual);
                        }
                    }
                }
            }
        }
    }

    public static void main(String[] args) throws IOException {
        if (args.length < 5)
            throw new IllegalArgumentException("snapshot.gz window id[,id...] width " + Arrays.toString(Profile.values()));
        var data = new CavernStudy(Path.of(args[0]));
        int window = Integer.parseInt(args[1]), width = Integer.parseInt(args[3]);
        if (window < 0 || width < 1) throw new IllegalArgumentException("invalid window or width");
        var profiles = Arrays.stream(args).skip(4).map(Profile::valueOf).toList();
        System.out.println("id,window,model,width,profile,delay,burn,nextDelay,nextBurn,result,ticks,rockets,steps,searches,peak,reads");
        for (var id : args[2].split(","))
            new KineticValidation(data, window, Integer.parseInt(id), width).test(profiles);
    }
}
