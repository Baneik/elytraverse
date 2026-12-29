package elytraverse.core;

import elytraverse.core.Physics.Look;
import elytraverse.core.Scenario.*;

import java.util.*;

import static elytraverse.core.Guidance.*;
import static elytraverse.core.Scenario.Action.*;
import static java.lang.Math.*;

/** Offline feasibility experiment. A path for a known burn schedule is not a launch decision. */
final class ActionSearch {
    private static final int MAX_BURN = Plan.BURN + 11;
    private static final int STRIDE = 4;
    private static final int LAYERS = 54;
    private static final int LEAD_TICKS = 8;
    private static final int[] TURNS = {0, 32, -32, 75, -75, 180};
    private static final Set<Action> START = Set.of(DEPLOY, IGNITE);
    private static final Set<Action> FIRE = Set.of(IGNITE);

    record Result(List<Control> controls, int steps) {}

    // The elapsed ignition time and the extra impulse vector must survive a fork.
    // Neither can be recovered from position and velocity alone.
    private record Node(Replay world, Replay.Frame frame, int ignition, Vec lead,
                        Node parent, Control control, int index, double score) {}

    private final Scenario task;
    private final Terrain map;
    private final int width, budget, stock;
    private final int[] delays, durations;
    private final List<Vec> path = new ArrayList<>();
    private int steps, slots;
    private boolean screenBurnouts, refineGlide;
    private boolean noGuide, shortBudget, triedSingleLanding;
    private int reserveTicks;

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
        var search = new ActionSearch(task, map, width, budget, new int[2], new int[2]);
        search.refineGlide = refineGlide;
        search.screenBurnouts = true;
        var original = search.prove(1, extraImpulse, smooth);
        if (search.stock >= 2 && (original.status == Status.NO_NOMINAL || original.status == Status.NO_CONTINUATION))
            original = search.prove(2, extraImpulse, smooth);
        if (!retryEntry || !search.triedSingleLanding || original.status == Status.SUCCESS
                || original.status == Status.STEP_LIMIT) return original;

        // Only retry if a single rocket already brought a candidate into landing range.
        // A different entry must still prove every timing within the remaining budget.
        for (int ticks = 2; ticks <= 3; ticks++) {
            search.reserveTicks = ticks;
            var retry = search.prove(1, extraImpulse, smooth);
            if (retry.status == Status.SUCCESS || retry.status == Status.STEP_LIMIT) return retry;
        }
        return new Branches(List.of(), search.steps, original.status, original.slots);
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
                if (early != null && nearPad(early.frame)) {
                    var fresh = improve(early, route, old, first);
                    if (fresh != route) return fresh;
                }
            }
            var command = i == at ? new Control(1, middle, Set.of()) : route.get(i);
            state = advance(state, command);
            if (state == null) break;
            if (i < at || !nearPad(state.frame)) continue;
            return improve(state, route, old, first);
        }
        return route;
    }

    private List<Control> improve(Node state, List<Control> route, Turns old, int first) {
        var end = connect(state);
        if (end == null || end.frame.tick() > route.size()) return route;
        var other = controls(end);
        var next = turns(other, first);
        return next.count <= old.count && next.reversals <= old.reversals && next.worst > old.worst
                ? other : route;
    }

    private static int ignition(List<Control> commands, int rocket) {
        for (int i = 0; i < commands.size(); i++)
            if (commands.get(i).actions().contains(IGNITE) && rocket-- == 0) return i + 1;
        return -1;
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
        for (int delay = 1; delay <= Plan.DELAY; delay++) {
            delays[rocket] = delay;
            durations[rocket] = longest;
            var main = delay == Plan.DELAY ? late : resume(late, request + delay, true);
            if (main.isEmpty()) return false;
            for (int duration = Plan.BURN; duration <= longest; duration++) {
                durations[rocket] = duration;
                var path = duration == longest ? main : resume(main, request + delay + duration, false);
                int mark = paths.size();
                if (branches(path, rocket + 1, longest, paths)) continue;
                if (rocket != 0 || slots != 2 || path.isEmpty()) return false;
                // A short burn is identified by its first missing impulse.
                // The longest becomes unique upon its final actual impulse.
                int observed = request + delay + min(duration, longest - 1);
                if (!retrySecond(path, observed, duration == longest, longest, paths, mark)) return false;
            }
        }
        return true;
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

    private List<Control> resume(List<Control> commands, int observed, boolean earlyStart) {
        var state = prefix(commands, observed, earlyStart);
        if (state == null) return List.of();
        if (nearPad(state.frame)) {
            var end = connect(state);
            if (end != null) return controls(end);
        }
        // A final burnout leaves no ignition decisions. Try a single glide
        // first, then widen the beam and refine only the first few turns.
        if (!refineGlide || earlyStart || state.frame.requested() < slots) return controls(search(state));
        var end = width > 1 ? search(state, 0, 1, STRIDE) : null;
        if (end == null) end = search(state);
        for (int stride = STRIDE / 2; end == null && stride > 0 && steps < budget; stride /= 2)
            end = search(state, 0, width, stride);
        return controls(end);
    }

    private Node prefix(List<Control> commands, int observed, boolean thrust) {
        if (observed > commands.size()) return null;
        var node = initial();
        for (int i = 0; i < observed; i++) {
            var action = commands.get(i);
            var previous = node.frame;
            node = advance(node, action);
            if (node == null || node.frame.mode() == Mode.LANDING) return null;
            node = rank(node);
            if (i + 1 == observed) {
                // A rocket changes velocity after displacement. The selected
                // action and its swept movement are shared at the split itself.
                if (node.frame.thrust() != thrust) return null;
                var other = Physics.glide(previous.velocity(), action.look(), !thrust);
                if (dist(node.frame.velocity(), other.velocity()) <= 2 * NOISE) return null;
            }
        }
        return node;
    }

    private ActionSearch(Scenario task, Terrain map, int width, int budget, int[] delays, int[] durations) {
        task.requireStaticTask();
        if (task.start().mode() != Mode.GROUND || task.gear().boostTicks() != 0
                || width <= 0 || budget < 0)
            throw new IllegalArgumentException("expected a ground departure and valid search bounds");
        this.task = task;
        this.map = map.snapshot();
        this.width = width;
        this.budget = budget;
        slots = delays.length;
        stock = min(delays.length, min(task.gear().rockets(), task.limits().rockets()));
        this.delays = delays;
        this.durations = durations;
    }

    // One roughly unit-spaced guide makes progress comparable across bends.
    // The polyline orders candidates only. Replay validates every actual move.
    private void guide() {
        Vec p = task.start().position();
        var origin = p.withY(p.y() + 2.5);
        var target = Corridor.mazeApproach(map, task.target().center());
        var points = Maze.find(map, origin, target);
        if (points.isEmpty()) return;
        var smooth = Maze.smoother(map).smooth(points, Maze.Scale.BROAD);
        if (!smooth.isEmpty()) points = smooth;
        path.add(origin);
        for (int i = 1; i < points.size(); i++) {
            Vec a = points.get(i - 1), b = points.get(i);
            int n = max(1, (int) round(dist(a, b)));
            for (int j = 1; j <= n; j++) path.add(a.add(diff(b, a).scale((double) j / n)));
        }
    }

    private static List<Control> controls(Node end) {
        if (end == null) return List.of();
        var reversed = new ArrayList<Control>();
        for (var node = end; node.parent != null; node = node.parent) reversed.add(node.control);
        return Plan.expand(reversed.reversed());
    }

    private Node advance(Node from, Control control) {
        if (budget - steps < control.ticks()) {
            shortBudget = true;
            return null;
        }
        var world = from.world.fork();
        var frame = from.frame;
        Vec lead = from.lead;
        int ignition = from.ignition;
        for (int i = 0; i < control.ticks(); i++) {
            var actions = i == 0 ? control.actions() : Set.<Action>of();
            boolean fire = actions.contains(IGNITE);
            if (fire) {
                if (!canFire(frame)) return null;
                ignition = frame.tick() + 1;
            }
            int age = frame.tick() + 1 - ignition;
            int rocket = frame.requested() - 1;
            int burn = frame.awaitingThrust() && age == delays[rocket] ? durations[rocket] : 0;
            steps++;
            var result = world.step(control.look(), actions, age == Plan.ACK, burn);
            if (result != Replay.Result.RUNNING && !(result == Replay.Result.SUCCESS && i + 1 == control.ticks()))
                return null;
            // As in Cruise, also sweep the height interval from an earlier server impulse.
            if (lead != null) {
                var probe = Physics.glide(lead, control.look(), true);
                if (world.checkLateral(frame, probe.move()) != Replay.Result.RUNNING) return null;
                lead = age < delays[rocket] + LEAD_TICKS ? probe.velocity() : null;
            } else if (fire) {
                lead = Physics.glide(frame.velocity(), control.look(), true).velocity();
            }
            var next = world.frame(result);
            // In a two-rocket tree one ambiguous burnout can invalidate hundreds
            // of continuations. Prune it before committing to this steering edge.
            if (screenBurnouts && frame.boostLeft() > 0 && frame.boostLeft() <= durations[rocket] - Plan.BURN) {
                var coast = Physics.glide(frame.velocity(), control.look(), false);
                if (dist(next.velocity(), coast.velocity()) <= 2 * NOISE) return null;
            }
            frame = next;
        }
        return new Node(world, frame, ignition, lead, from, control, from.index, 0);
    }

    private boolean canFire(Replay.Frame f) {
        return f.requested() < min(stock, slots) && !f.pending() && !f.awaitingThrust() && f.boostLeft() == 0
                && !Cruise.mayLeaveOwner(f.velocity().scale(Plan.DELAY));
    }

    private Node rank(Node node) {
        var f = node.frame;
        Vec p = f.position(), v = f.velocity();
        int end = path.size() - 1, index = node.index;
        // Search locally so crossing the same shaft twice does not skip a loop.
        double best = Double.POSITIVE_INFINITY;
        for (int i = max(0, node.index - 5); i <= min(end, node.index + 12); i++) {
            double error = dist(p, path.get(i)) - .07 * i;
            if (error < best) {
                best = error;
                index = i;
            }
        }
        double error = dist(p, path.get(index));
        double drift = dist(p.add(v.scale(2)), path.get(min(index + 3, end)));
        double score = index - 1.15 * error - .78 * drift - .7 * f.requested();
        if (reserveTicks > 0) {
            // A little height over the guide and horizontal speed both help
            // after an early burnout. Fade this preference into normal braking.
            double height = p.y() - path.get(index).y() + reserveTicks * v.y();
            double speedWeight = reserveTicks == 2 ? 2 : 1.5;
            score += (clamp(height, -3, 4) + speedWeight * v.horizontal()) * min(1, (end - index) / 12.0);
        }
        if (index >= end - 12) score -= 1.8 * v.horizontal() + max(0, -v.y()) + min(5, f.boostLeft()) * .35;
        return new Node(node.world, f, node.ignition, node.lead, node.parent, node.control, index, score);
    }

    private void expand(Node node, boolean fire, List<Node> next, int stride) {
        var f = node.frame;
        boolean powered = fire || f.boostLeft() > 0;
        var actions = f.mode() == Mode.AIR ? START : fire ? FIRE : Set.<Action>of();
        Vec aim = path.get(min(path.size() - 1, node.index + (powered ? 8 : 6)));
        Vec dir = diff(aim, f.position()).add(f.velocity().scale(powered ? -1.6 : -3.5));
        double yaw = -toDegrees(GlidePath.bearing(dir));
        double pitch = -toDegrees(atan2(dir.y(), max(.1, dir.horizontal())));
        double[] pitches = {pitch, 0, pitch - 25, pitch + 25, -65, 55};
        for (int turn : TURNS) {
            for (double tilt : pitches) {
                if (turn == 180 && tilt != 0) continue;
                var look = new Look(yaw + turn, clamp(tilt, -88, 88));
                var child = advance(node, new Control(stride, look, actions));
                if (child != null) next.add(rank(child));
            }
        }
    }

    private static boolean near(Node candidate, List<Node> selected) {
        var a = candidate.frame;
        for (var node : selected) {
            var b = node.frame;
            if (a.requested() == b.requested() && a.mode() == b.mode() && a.pending() == b.pending()
                    && a.awaitingThrust() == b.awaitingThrust() && a.boostLeft() == b.boostLeft()
                    && a.thrust() == b.thrust() && dist(a.position(), b.position()) < 1.35
                    && dist(a.velocity(), b.velocity()) < .65) return true;
        }
        return false;
    }

    private boolean nearPad(Replay.Frame f) {
        if (f.mode() != Mode.GLIDE || f.awaitingThrust() || f.boostLeft() > 0 || f.pending()) return false;
        double h = f.position().y() - task.target().center().y();
        double d = task.target().distance(f.position());
        return h >= .1 && h <= 25 && d <= 28 && h >= .15 * d;
    }

    private Node connect(Node from) {
        if (slots == 1) triedSingleLanding = true;
        var f = from.frame;
        var limit = task.limits();
        int ticks = min(256, limit.ticks() - f.tick());
        var local = new Scenario(task.known(), new Start(Mode.GLIDE, f.position(), f.velocity(), f.look()),
                new Gear(task.gear().durability(), 0, 0), task.target(),
                new Limits(ticks, 0, limit.horizontal(), limit.descent()), task.glideTicks(),
                List.of(), Map.of(), Set.of(), Map.of(), Set.of());
        for (int i = 0; i < 2 && steps < budget; i++) {
            var approach = i == 0 ? Reachability.smooth(local, min(budget - steps, 1500), map)
                    : Reachability.close(local, min(budget - steps, 1900), map, true);
            steps += approach.cost();
            if (approach.path() == null) continue;
            var end = from;
            for (var control : approach.path()) {
                end = advance(end, control);
                if (end == null) return null;
            }
            if (end.frame.result() == Replay.Result.SUCCESS) return end;
        }
        return null;
    }

    private Node initial() {
        var world = new Replay(task, map);
        return new Node(world, world.initial(), -Plan.ACK, null, null, null, 0, 0);
    }

    private Node find() {
        var root = initial();
        if (root.frame.result() != Replay.Result.RUNNING || stock == 0) return null;
        var jump = advance(root, new Control(1, new Look(0, 0), Set.of(JUMP)));
        if (jump == null || !canFire(jump.frame)) return null;
        if (path.isEmpty()) guide();
        noGuide = path.isEmpty();
        return noGuide ? null : search(jump);
    }

    private Node search(Node start) {
        return search(start, 0);
    }

    private Node search(Node start, int earliest) {
        return search(start, earliest, width, STRIDE);
    }

    private Node search(Node start, int earliest, int breadth, int initialStride) {
        List<Node> beam = List.of(start);
        for (int layer = 0; layer < LAYERS && !beam.isEmpty() && steps < budget; layer++) {
            int stride = layer < 3 ? initialStride : STRIDE;
            var children = new ArrayList<Node>();
            for (var node : beam) {
                if (node.frame.mode() == Mode.GLIDE) expand(node, false, children, stride);
                if (node.frame.tick() >= earliest && canFire(node.frame)) expand(node, true, children, stride);
            }
            children.sort(Comparator.comparingDouble(Node::score).reversed());
            beam = new ArrayList<>();
            int attempts = 0;
            for (var node : children) {
                if (near(node, beam)) continue;
                beam.add(node);
                // Reserve most of the layer for finding a better entry state.
                if (attempts < 2 && nearPad(node.frame)) {
                    attempts++;
                    var end = connect(node);
                    if (end != null) return end;
                }
                if (beam.size() == breadth) break;
            }
        }
        return null;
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
            if (state == null || state.frame.result() != Replay.Result.RUNNING) return null;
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
            if (next != null && !next.frame.velocity().equals(velocity)) {
                // A mismatch alone does not identify a safe alternative.
                ambiguous = dist(next.frame.velocity(), velocity) <= 2 * NOISE;
                next = ambiguous ? null : alternative();
                commands = null;
            }
            issued = null;
            if (next == null || !next.frame.velocity().equals(velocity)) {
                state = null;
                return;
            }
            var at = rank(next);
            state = new Node(at.world, at.frame, at.ignition, at.lead, null, null, at.index, 0);
        }

        private Node alternative() {
            var f = state.frame;
            if (f.pending() && f.awaitingThrust()) {
                delays[f.requested() - 1] = Plan.ACK;
                return advance(state, issued);
            }
            if (f.boostLeft() <= 0 || f.boostLeft() > MAX_BURN - Plan.BURN) return null;
            var coast = new Node(state.world.coast(), f, state.ignition, state.lead, null, null, state.index, 0);
            return advance(coast, issued);
        }
    }

}
