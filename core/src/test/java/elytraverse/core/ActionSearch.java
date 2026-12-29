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
    private int steps;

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

    record Branches(List<List<Control>> paths, int steps) {}

    // First assume the latest start and longest burn. A different prefix is
    // allowed only after the same command produced a distinguishable velocity.
    // Both delays and all earlier burnouts share one search budget.
    static Branches branch(Scenario task, Terrain map, int width, int budget) {
        return branch(task, map, width, budget, false);
    }

    // Keep the standard lifetime range unchanged in the fixed and rolling experiments.
    static Branches branch(Scenario task, Terrain map, int width, int budget, boolean extraImpulse) {
        int longest = MAX_BURN + (extraImpulse ? 1 : 0);
        var search = new ActionSearch(task, map, width, budget, new int[]{Plan.DELAY}, new int[]{longest});
        var paths = search.branches();
        return new Branches(paths, search.steps);
    }

    // Ordered by delay (1, 2), then duration (20 through 31 or 32).
    // A single unproved continuation rejects this entire tree.
    private List<List<Control>> branches() {
        int longest = durations[0];
        var late = controls(find());
        if (late.isEmpty()) return List.of();
        int request = 0;
        while (request < late.size() && !late.get(request).actions().contains(IGNITE)) request++;
        if (request == late.size()) return List.of();
        request++;
        var paths = new ArrayList<List<Control>>();
        for (int delay = 1; delay <= Plan.DELAY; delay++) {
            delays[0] = delay;
            durations[0] = longest;
            var main = delay == Plan.DELAY ? late : resume(late, request + delay, true);
            if (main.isEmpty()) return List.of();
            for (int duration = Plan.BURN; duration < longest; duration++) {
                durations[0] = duration;
                var path = resume(main, request + delay + duration, false);
                if (path.isEmpty()) return List.of();
                paths.add(path);
            }
            paths.add(main);
        }
        return List.copyOf(paths);
    }

    private List<Control> resume(List<Control> commands, int observed, boolean earlyStart) {
        if (observed > commands.size()) return List.of();
        var node = initial();
        for (int i = 0; i < observed; i++) {
            var action = commands.get(i);
            var previous = node.frame;
            node = advance(node, action);
            if (node == null || node.frame.mode() == Mode.LANDING) return List.of();
            node = rank(node);
            if (i + 1 == observed) {
                // A rocket changes velocity after displacement. The selected
                // action and its swept movement are shared at the split itself.
                if (node.frame.thrust() != earlyStart) return List.of();
                var other = Physics.glide(previous.velocity(), action.look(), !earlyStart);
                if (dist(node.frame.velocity(), other.velocity()) <= 2 * NOISE) return List.of();
            }
        }
        if (nearPad(node.frame)) {
            var end = connect(node);
            if (end != null) return controls(end);
        }
        return controls(search(node));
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
        if (budget - steps < control.ticks()) return null;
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
            frame = world.frame(result);
        }
        return new Node(world, frame, ignition, lead, from, control, from.index, 0);
    }

    private boolean canFire(Replay.Frame f) {
        return f.requested() < stock && !f.pending() && !f.awaitingThrust() && f.boostLeft() == 0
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
        if (index >= end - 12) score -= 1.8 * v.horizontal() + max(0, -v.y()) + min(5, f.boostLeft()) * .35;
        return new Node(node.world, f, node.ignition, node.lead, node.parent, node.control, index, score);
    }

    private void expand(Node node, boolean fire, List<Node> next) {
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
                var child = advance(node, new Control(STRIDE, look, actions));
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
        guide();
        return path.isEmpty() ? null : search(jump);
    }

    private Node search(Node start) {
        List<Node> beam = List.of(start);
        for (int layer = 0; layer < LAYERS && !beam.isEmpty() && steps < budget; layer++) {
            var children = new ArrayList<Node>();
            for (var node : beam) {
                if (node.frame.mode() == Mode.GLIDE) expand(node, false, children);
                if (canFire(node.frame)) expand(node, true, children);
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
                if (beam.size() == width) break;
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
