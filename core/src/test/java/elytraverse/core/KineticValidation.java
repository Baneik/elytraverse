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
 * TWIN covers both rockets independently, including paths that use only one.
 * STAGED spends one budget on a single-rocket tree followed by TWIN if needed.
 * The 32 variants add an impulse after the longest nominal burn.
 * STAGED trials can refine the final glide (kinetic.refineGlide) or retry
 * failed approaches with more height and speed (kinetic.retryEntry).
 * A failed continuation can also try a guide ending at a verified
 * glide entry instead of the landing column (kinetic.reverseApproach).
 */
final class KineticValidation {
    private static final int BUDGET = 165_000;
    private static final boolean SUMMARY = Boolean.getBoolean("kinetic.summary");
    private static final boolean SMOOTH = Boolean.getBoolean("kinetic.smooth");
    private static final boolean RETRY_ENTRY = Boolean.getBoolean("kinetic.retryEntry");
    private static final boolean REVERSE_APPROACH = Boolean.getBoolean("kinetic.reverseApproach");
    private static final boolean REFINE_GLIDE = Boolean.getBoolean("kinetic.refineGlide");
    private enum Profile {
        BASELINE, ORACLE, BLIND, FIXED, MIXED, ROLLING, ROLLING24, BRANCH, BRANCH32, TWIN, TWIN32, STAGED, STAGED32;

        boolean twin() { return this == TWIN || this == TWIN32; }
        boolean staged() { return this == STAGED || this == STAGED32; }
        boolean tree() { return twin() || staged() || this == BRANCH || this == BRANCH32; }
        int budget() {
            return tree() ? Integer.getInteger("kinetic.budget", twin() || staged() ? 3_000_000 : BUDGET) : BUDGET;
        }
    }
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
        if (peak > profile.budget()) throw new AssertionError("exceeded per-search budget");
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
        boolean extra = profile == Profile.BRANCH32 || profile == Profile.TWIN32 || profile == Profile.STAGED32;
        int budget = profile.budget();
        var batch = profile.staged()
                ? ActionSearch.staged(task, view(), width, budget, extra, SMOOTH, REFINE_GLIDE, RETRY_ENTRY,
                        REVERSE_APPROACH)
                : ActionSearch.tree(task, view(), width, budget, extra, profile.twin() ? 2 : 1, SMOOTH);
        if (batch.steps() > budget) throw new AssertionError("exceeded tree budget");
        if (batch.paths().isEmpty() == (batch.status() == ActionSearch.Status.SUCCESS))
            throw new AssertionError("inconsistent search result");
        int count = extra ? 26 : 24;
        if (batch.slots() == 2) count *= count;
        int cost = reads;
        var stats = batch.paths().isEmpty() ? null : verify(task, view(), truth(), batch.paths(), count,
                (actual, end) -> {
                    if (!SUMMARY) row(profile, actual, end, batch.steps(), 1, batch.steps(), cost);
                });
        if (SUMMARY) {
            if (stats == null) stats = new Summary(0, 0, 0, 0, 0, 0, 0, 0, 0);
            System.out.printf(Locale.ROOT, "%d,%d,%s,%d,%s,%s,%d,%d,%d,%d,%d,%d,%s,%d,%d,%s,%d,%d,%d,%d%n",
                    id, window, Physics.MODEL, width, profile, batch.status(), count, stats.used1() + stats.used2(),
                    stats.used1(), stats.used2(), stats.minTicks(), stats.maxTicks(), stats.maxTurn(),
                    stats.maxTurns90(), stats.maxEnRoute90(), stats.minGap(), batch.steps(), budget, cost, stats.totalTurns90());
        } else if (stats == null) {
            for (int i = 0; i < count; i++)
                row(profile, Timing.branch(i, count), new Outcome("NO_PLAN", 0, 0),
                        batch.steps(), 1, batch.steps(), cost);
        }
    }

    private void rolling(Profile profile, Timing actual) {
        var pilot = ActionSearch.rolling(task, view(), width, BUDGET);
        var end = run(task, truth(), actual, pilot::next, pilot::observe);
        if (pilot.ambiguous()) end = new Outcome("AMBIGUOUS", end.ticks(), end.rockets());
        row(profile, actual, end, pilot.steps(), pilot.searches(), pilot.peakSteps(), reads);
    }

    private void test(List<Profile> profiles) {
        int count = task.gear().rockets();
        var nominal = Timing.repeat(count, Plan.DELAY, Plan.BURN);
        Trial blind = null;
        for (var profile : profiles) {
            if (blind == null && (profile == Profile.BASELINE || profile == Profile.BLIND
                    || profile == Profile.FIXED || profile == Profile.MIXED)) blind = plan(nominal);
            switch (profile) {
                case BRANCH, BRANCH32, TWIN, TWIN32, STAGED, STAGED32 -> branch(profile);
                case BASELINE -> replay(profile, blind, nominal);
                case ORACLE, BLIND, ROLLING, ROLLING24 -> {
                    for (int delay = 1; delay <= Plan.DELAY; delay++) {
                        var actual = Timing.sampled(count, id, delay);
                        if (profile == Profile.ROLLING24) {
                            // Change only the first burn. Keep every later draw paired with ROLLING.
                            for (int offset = 0; offset < 12; offset++) {
                                actual.durations()[0] = Plan.BURN + offset;
                                rolling(profile, actual);
                            }
                        } else if (profile == Profile.ROLLING) rolling(profile, actual);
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
        if (SUMMARY && !profiles.stream().allMatch(Profile::tree))
            throw new IllegalArgumentException("kinetic.summary requires a BRANCH, TWIN or STAGED profile");
        System.out.println(SUMMARY
                ? "id,window,model,width,profile,result,total,success,used1,used2,minTicks,maxTicks,maxTurn,"
                        + "maxTurns90,maxEnRoute90,minGap,steps,budget,reads,totalTurns90"
                : "id,window,model,width,profile,delay,burn,nextDelay,nextBurn,result,ticks,rockets,steps,searches,peak,reads");
        for (var id : args[2].split(","))
            new KineticValidation(data, window, Integer.parseInt(id), width).test(profiles);
    }
}
