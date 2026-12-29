package elytraverse.core;

import elytraverse.core.Physics.Look;
import elytraverse.core.Scenario.*;

import java.util.*;

import static elytraverse.core.Guidance.*;
import static java.lang.Math.*;

/** Offline feasibility experiment. A path for a known burn schedule is not a launch decision. */
final class ActionSearch extends EntrySearch {
    private static final int MAX_BURN = Plan.BURN + 11;
    private boolean screenBurnouts, refineGlide, triedSingleLanding;
    private int reserveTicks;
    private Vec approach;

    private ActionSearch(Scenario task, Terrain map, int width, int budget, int[] delays, int[] durations) {
        super(task, map, width, budget, delays, durations);
    }

    @Override
    Vec guideTarget() {
        return approach == null ? super.guideTarget() : approach;
    }

    @Override
    boolean distinguishable(Replay.Frame before, Control control, Replay.Frame after) {
        return !screenBurnouts || super.distinguishable(before, control, after);
    }

    @Override
    Node glide(Node state) {
        return refineGlide ? super.glide(state) : search(state);
    }

    @Override
    Node connect(Node from) {
        if (slots == 1) triedSingleLanding = true;
        return super.connect(from);
    }

    @Override
    double entryScore(Replay.Frame f, int index, int remaining, Vec aim, double drift) {
        double score = super.entryScore(f, index, remaining, aim, drift);
        if (reserveTicks == 0) return score;
        // A little height over the guide and horizontal speed both help
        // after an early burnout. Fade this preference into normal braking.
        double height = f.position().y() - aim.y() + reserveTicks * f.velocity().y();
        double speedWeight = reserveTicks == 2 ? 2 : 1.5;
        return score + (clamp(height, -3, 4) + speedWeight * f.velocity().horizontal()) * min(1, remaining / 12.0);
    }

    record Result(List<Control> controls, int steps) {}

    /** Each array entry describes one tier-one rocket, in request order. */
    static Result solve(Scenario task, Terrain map, int width, int budget, int[] delays, int[] durations) {
        if (delays.length != durations.length) throw new IllegalArgumentException("unpaired rocket timings");
        for (int i = 0; i < delays.length; i++)
            if (delays[i] < 1 || delays[i] > Plan.DELAY || durations[i] < Plan.BURN || durations[i] > MAX_BURN)
                throw new IllegalArgumentException("expected a tier-one timing");
        var search = new ActionSearch(task, map, width, budget, delays, durations);
        var end = search.find();
        return new Result(controls(end), search.steps);
    }

    enum Status { SUCCESS, NO_GUIDE, NO_NOMINAL, NO_CONTINUATION, STEP_LIMIT }
    record Branches(List<List<Control>> paths, int steps, Status status, int slots) {}

    // First assume the latest start and longest burn. A different prefix is
    // allowed only after the same command produced a distinguishable velocity.
    // Both delays and all earlier burnouts share one search budget.
    static Branches branch(Scenario task, Terrain map, int width, int budget) {
        return branch(task, map, width, budget, false);
    }

    // Keep the standard lifetime range unchanged in the fixed and rolling experiments.
    static Branches branch(Scenario task, Terrain map, int width, int budget, boolean extraImpulse) {
        return tree(task, map, width, budget, extraImpulse, 1, false);
    }

    // Expand the second rocket only on histories which actually request it.
    // All paths share one hard budget, including every replayed prefix.
    static Branches twin(Scenario task, Terrain map, int width, int budget, boolean extraImpulse) {
        return tree(task, map, width, budget, extraImpulse, 2, false);
    }

    static Branches tree(Scenario task, Terrain map, int width, int budget,
                         boolean extraImpulse, int count, boolean smooth) {
        if (count < 1 || count > 2) throw new IllegalArgumentException("expected one or two rockets");
        var search = new ActionSearch(task, map, width, budget, new int[count], new int[count]);
        search.screenBurnouts = count > 1;
        return search.prove(count, extraImpulse, smooth);
    }

    // Unlike the original single-rocket baseline, screen ambiguous burnouts
    // in both stages. Reuse the guide, snapshot and remaining work allowance.
    static Branches staged(Scenario task, Terrain map, int width, int budget,
                           boolean extraImpulse, boolean smooth) {
        return staged(task, map, width, budget, extraImpulse, smooth, false);
    }

    static Branches staged(Scenario task, Terrain map, int width, int budget,
                           boolean extraImpulse, boolean smooth, boolean refineGlide) {
        return staged(task, map, width, budget, extraImpulse, smooth, refineGlide, false);
    }

    static Branches staged(Scenario task, Terrain map, int width, int budget,
                           boolean extraImpulse, boolean smooth, boolean refineGlide, boolean retryEntry) {
        return staged(task, map, width, budget, extraImpulse, smooth, refineGlide, retryEntry, false);
    }

    static Branches staged(Scenario task, Terrain map, int width, int budget, boolean extraImpulse,
                           boolean smooth, boolean refineGlide, boolean retryEntry, boolean reverseApproach) {
        var search = new ActionSearch(task, map, width, budget, new int[2], new int[2]);
        var first = search.stages(extraImpulse, smooth, refineGlide, retryEntry);
        if (!reverseApproach || first.status != Status.NO_CONTINUATION) return first;

        // A good nominal departure may arrive at the pad too fast after a
        // different burnout. Reset the guide and beam, but keep the work spent.
        var alternative = EntryStudy.find(task, search.map, budget - first.steps);
        int spent = first.steps + alternative.steps();
        if (spent >= budget) return new Branches(List.of(), budget, Status.STEP_LIMIT, first.slots);
        if (alternative.point() == null) return new Branches(List.of(), spent, first.status, first.slots);
        var retry = new ActionSearch(task, search.map, width, budget, new int[2], new int[2]);
        retry.steps = spent;
        retry.approach = alternative.point();
        var second = retry.stages(extraImpulse, smooth, refineGlide, retryEntry);
        if (second.status == Status.SUCCESS || second.status == Status.STEP_LIMIT) return second;
        return new Branches(List.of(), second.steps, first.status, first.slots);
    }

    private Branches stages(boolean extraImpulse, boolean smooth, boolean refine, boolean retryEntry) {
        refineGlide = refine;
        screenBurnouts = true;
        var original = prove(1, extraImpulse, smooth);
        if (stock >= 2 && (original.status == Status.NO_NOMINAL || original.status == Status.NO_CONTINUATION))
            original = prove(2, extraImpulse, smooth);
        if (!retryEntry || !triedSingleLanding || original.status == Status.SUCCESS
                || original.status == Status.STEP_LIMIT) return original;

        // Only retry if a single rocket already brought a candidate into landing range.
        // A different entry must still prove every timing within the remaining budget.
        for (int ticks = 2; ticks <= 3; ticks++) {
            reserveTicks = ticks;
            var retry = prove(1, extraImpulse, smooth);
            if (retry.status == Status.SUCCESS || retry.status == Status.STEP_LIMIT) return retry;
        }
        return new Branches(List.of(), steps, original.status, original.slots);
    }

    private Branches prove(int count, boolean extraImpulse, boolean smooth) {
        slots = count;
        int longest = MAX_BURN + (extraImpulse ? 1 : 0);
        Arrays.fill(delays, Plan.DELAY);
        Arrays.fill(durations, longest);
        var paths = new ArrayList<List<Control>>();
        var nominal = find();
        if (nominal != null && branches(controls(nominal), 0, longest, paths)) {
            if (smooth) polish(paths, longest);
            return new Branches(List.copyOf(paths), steps, Status.SUCCESS, slots);
        }
        // Hitting the work limit does not imply that extra steps would suffice.
        Status status;
        if (shortBudget || steps >= budget) status = Status.STEP_LIMIT;
        else if (noGuide) status = Status.NO_GUIDE;
        else status = nominal == null ? Status.NO_NOMINAL : Status.NO_CONTINUATION;
        return new Branches(List.of(), steps, status, slots);
    }

    // Polish only a complete tree, using its remaining budget. A leaf which
    // never fired the second rocket must keep one common continuation.
    private void polish(List<List<Control>> paths, int longest) {
        int span = longest - Plan.BURN + 1;
        for (int i = 0; i < paths.size() && steps < budget; ) {
            for (int r = slots - 1, k = i; r >= 0; r--, k /= 2 * span) {
                delays[r] = 1 + k / span % 2;
                durations[r] = Plan.BURN + k % span;
            }
            var route = paths.get(i);
            int n = slots == 2 && ignition(route, 1) < 0 ? 2 * span : 1;
            var better = ease(route);
            for (int j = 0; j < n; j++) paths.set(i++, better);
        }
    }

    private record Turns(int peak, int count, int reversals, double worst) {}

    private Turns turns(List<Control> route, int first) {
        int peak = -1, count = 0, reversals = 0;
        double worst = 0;
        // Contact and the subsequent upright stability check are not turns in flight.
        int contact = route.size() - task.glideTicks() - 21;
        for (int i = first; i < contact - 1; i++) {
            var a = route.get(i - 1).look();
            var b = route.get(i).look();
            if (a.equals(b)) continue;
            var u = Physics.prepare(a).sight();
            var v = Physics.prepare(b).sight();
            double cosine = dot(u, v) / sqrt(dot(u, u) * dot(v, v));
            if (cosine < 0) count++;
            if (cosine < -sqrt(.75)) reversals++;
            if (cosine < worst) {
                worst = cosine;
                peak = i;
            }
        }
        return new Turns(peak, count, reversals, worst);
    }

    private List<Control> ease(List<Control> route) {
        // The first coasting sample, like the ignition sample, still belongs
        // to the shared prefix. Do not turn earlier even for a known schedule.
        int first = 0;
        for (int r = 0; r < slots; r++) {
            int request = ignition(route, r);
            if (request < 0) break;
            first = request + delays[r] + durations[r];
        }
        if (first == 0) return route;
        var old = turns(route, first);
        if (old.peak < 0) return route;
        int at = max(first, old.peak - 1);
        var a = route.get(old.peak - 1).look();
        var b = route.get(old.peak).look();
        var middle = new Look(a.yaw() + .5 * IEEEremainder(b.yaw() - a.yaw(), 360), .5 * (a.pitch() + b.pitch()));
        var state = initial();
        for (int i = 0; i < route.size(); i++) {
            // Try holding course two ticks earlier. For a reversal, start
            // steering one tick sooner instead. Share the unmodified prefix.
            if (i >= first && i == old.peak - (old.reversals > 0 ? 3 : 2)) {
                var look = old.reversals > 0 ? middle : route.get(i - 1).look();
                var early = advance(state, new Control(1, look, Set.of()));
                if (early != null && nearPad(early.frame())) {
                    var fresh = improve(early, route, old, first);
                    if (fresh != route) return fresh;
                }
            }
            var command = i == at ? new Control(1, middle, Set.of()) : route.get(i);
            state = advance(state, command);
            if (state == null) break;
            if (i < at || !nearPad(state.frame())) continue;
            return improve(state, route, old, first);
        }
        return route;
    }

    private List<Control> improve(Node state, List<Control> route, Turns old, int first) {
        var end = connect(state);
        if (end == null || end.frame().tick() > route.size()) return route;
        var other = controls(end);
        var next = turns(other, first);
        return next.count <= old.count && next.reversals <= old.reversals && next.worst > old.worst
                ? other : route;
    }

    // Lexicographic order per request: delay first, then duration. Visiting the
    // latest, longest burn last restores the nominal timing for the next sibling.
    private boolean branches(List<Control> late, int rocket, int longest, List<List<Control>> paths) {
        if (late.isEmpty()) return false;
        if (rocket == slots) {
            paths.add(late);
            return true;
        }
        int request = ignition(late, rocket);
        if (request < 0) {
            if (rocket == 0) return false;
            // A verified glide is independent of the unused second rocket.
            paths.addAll(Collections.nCopies(Plan.DELAY * (longest - Plan.BURN + 1), late));
            return true;
        }
        return burns(late, rocket, request, longest, (path, observed, thrust) -> {
            int mark = paths.size();
            if (branches(path, rocket + 1, longest, paths)) return true;
            return rocket == 0 && slots == 2 && retrySecond(path, observed, thrust, longest, paths, mark);
        });
    }

    // A failed second-rocket subtree may have a feasible sibling which
    // glides longer or never ignites. Keep the first burn's observed prefix.
    private boolean retrySecond(List<Control> commands, int observed, boolean thrust, int longest,
                                List<List<Control>> paths, int mark) {
        int second = ignition(commands, 1);
        if (observed >= second || steps >= budget) return false;
        var start = prefix(commands, observed, thrust);
        if (start == null) return false;

        // First prohibit a second request, then postpone it by one to four
        // control intervals. Every attempt uses the same remaining work.
        for (int wait = 0; wait <= 4 && steps < budget; wait++) {
            paths.subList(mark, paths.size()).clear();
            delays[1] = Plan.DELAY;
            durations[1] = longest;
            int earliest = wait == 0 ? task.limits().ticks() : second - 1 + wait * STRIDE;
            var candidate = controls(search(start, earliest));
            if (branches(candidate, 1, longest, paths)) return true;
        }
        return false;
    }

    // Unlike branch(), each observation can lead to a fresh search and a
    // stranded flight. This measures recovery, not permission to launch.
    static Rolling rolling(Scenario task, Terrain map, int width, int budget) {
        int stock = min(task.gear().rockets(), task.limits().rockets());
        stock = min(stock, task.limits().ticks() / Plan.BURN + 1);
        int[] delays = new int[stock], burns = new int[stock];
        Arrays.fill(delays, Plan.DELAY);
        Arrays.fill(burns, MAX_BURN);
        return new ActionSearch(task, map, width, budget, delays, burns).new Rolling();
    }

    final class Rolling {
        private Node state = initial();
        private Iterator<Control> commands;
        private Control issued;
        private int total, peak, searches;
        private boolean ambiguous;

        int steps() { return total; }
        int searches() { return searches; }
        int peakSteps() { return peak; }
        boolean ambiguous() { return ambiguous; }

        Control next() {
            if (issued != null) throw new IllegalStateException("missing observation");
            if (state == null || state.frame().result() != Replay.Result.RUNNING) return null;
            if (commands == null) {
                // One initial search, then at most one early start and one
                // early expiry per rocket. The budget applies to each search.
                if (searches >= 1 + 2 * stock) return null;
                steps = 0;
                var end = searches++ == 0 ? find() : search(state);
                total += steps;
                peak = max(peak, steps);
                commands = controls(end).iterator();
            }
            issued = commands.hasNext() ? commands.next() : null;
            return issued;
        }

        void observe(Vec velocity) {
            if (issued == null) throw new IllegalStateException("missing command");
            // Exact replay is separate from search work. Never read the
            // simulator's impulse timer, even for the current rocket.
            steps = 0;
            var next = advance(state, issued);
            if (next != null && !next.frame().velocity().equals(velocity)) {
                // A mismatch alone does not identify a safe alternative.
                ambiguous = dist(next.frame().velocity(), velocity) <= 2 * NOISE;
                next = ambiguous ? null : alternative();
                commands = null;
            }
            issued = null;
            if (next == null || !next.frame().velocity().equals(velocity)) {
                state = null;
                return;
            }
            var at = rank(next);
            state = new Node(at.world(), at.frame(), at.ignition(), at.lead(), null, null, at.index(), 0);
        }

        private Node alternative() {
            var f = state.frame();
            if (f.pending() && f.awaitingThrust()) {
                delays[f.requested() - 1] = Plan.ACK;
                return advance(state, issued);
            }
            if (f.boostLeft() <= 0 || f.boostLeft() > MAX_BURN - Plan.BURN) return null;
            var coast = new Node(state.world().coast(), f, state.ignition(), state.lead(), null, null, state.index(), 0);
            return advance(coast, issued);
        }
    }

}
