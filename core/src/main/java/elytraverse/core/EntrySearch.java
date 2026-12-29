package elytraverse.core;

import elytraverse.core.Physics.Look;
import elytraverse.core.Scenario.*;

import java.util.*;

import static elytraverse.core.Guidance.*;
import static elytraverse.core.Scenario.Action.*;
import static java.lang.Math.*;

/** Bounded, single-rocket departure search on a fixed terrain snapshot. */
class EntrySearch {
    private static final int WIDTH = 3;
    // Include a possible removal impulse after the longest nominal burn.
    static final int LONGEST = Plan.BURN + 12;
    static final int STRIDE = 4;
    private static final int LAYERS = 54;
    static final int LEAD_TICKS = 8;
    private static final int[] TURNS = {0, 32, -32, 75, -75, 180};
    private static final Set<Action> START = Set.of(DEPLOY, IGNITE);
    private static final Set<Action> FIRE = Set.of(IGNITE);

    record Result(List<List<Control>> paths, int steps, boolean exhausted) {}

    // All burns share the same work budget. The rows for each delay are
    // ordered by increasing duration. Never publish a partial policy.
    static Result solve(Scenario task, Terrain map, int budget) {
        if (budget <= 0 || task.start().mode() != Mode.GROUND || task.gear().boostTicks() != 0
                || task.gear().rockets() == 0 || task.limits().rockets() == 0)
            return new Result(List.of(), 0, budget <= 0);
        var search = new EntrySearch(task, map, WIDTH, budget, new int[]{Plan.DELAY}, new int[]{LONGEST});
        var nominal = controls(search.find());
        var paths = new ArrayList<List<Control>>();
        int request = ignition(nominal, 0);
        boolean complete = request >= 0 && search.burns(nominal, 0, request, LONGEST,
                (path, observed, thrust) -> paths.add(path));
        return new Result(complete ? List.copyOf(paths) : List.of(), search.steps,
                !complete && (search.shortBudget || search.steps >= budget));
    }

    // The elapsed ignition time and the extra impulse vector must survive a fork.
    // Neither can be recovered from position and velocity alone.
    record Node(Replay world, Replay.Frame frame, int ignition, Vec lead,
                Node parent, Control control, int index, double score) {}

    final Scenario task;
    final Terrain map;
    private final int width;
    final int budget, stock;
    final int[] delays, durations;
    private final List<Vec> path = new ArrayList<>();
    int steps, slots;
    boolean noGuide, shortBudget;

    EntrySearch(Scenario task, Terrain map, int width, int budget, int[] delays, int[] durations) {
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

    static int ignition(List<Control> commands, int rocket) {
        for (int i = 0; i < commands.size(); i++)
            if (commands.get(i).actions().contains(IGNITE) && rocket-- == 0) return i + 1;
        return -1;
    }

    interface Continuation {
        boolean accept(List<Control> path, int observed, boolean thrust);
    }

    // Each sibling must preserve the command that exposed the new timing.
    // The longest burn becomes unique on its final impulse, not one move later.
    boolean burns(List<Control> late, int rocket, int request, int longest, Continuation next) {
        for (int delay = 1; delay <= Plan.DELAY; delay++) {
            delays[rocket] = delay;
            durations[rocket] = longest;
            var main = delay == Plan.DELAY ? late : resume(late, request + delay, true);
            if (main.isEmpty()) return false;
            for (int duration = Plan.BURN; duration <= longest; duration++) {
                durations[rocket] = duration;
                var path = duration == longest ? main : resume(main, request + delay + duration, false);
                int observed = request + delay + min(duration, longest - 1);
                if (path.isEmpty() || !next.accept(path, observed, duration == longest)) return false;
            }
        }
        return true;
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
        if (earlyStart || state.frame.requested() < slots) return controls(search(state));
        return controls(glide(state));
    }

    Node glide(Node state) {
        var end = width > 1 ? search(state, 0, 1, STRIDE) : null;
        if (end == null) end = search(state);
        for (int stride = STRIDE / 2; end == null && stride > 0 && steps < budget; stride /= 2)
            end = search(state, 0, width, stride);
        return end;
    }

    Node prefix(List<Control> commands, int observed, boolean thrust) {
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

    Vec guideTarget() {
        return Corridor.mazeApproach(map, task.target().center());
    }

    // One roughly unit-spaced guide makes progress comparable across bends.
    // The polyline orders candidates only. Replay validates every actual move.
    private void guide() {
        Vec p = task.start().position();
        var origin = p.withY(p.y() + 2.5);
        var target = guideTarget();
        if (target == null) return;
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

    static List<Control> controls(Node end) {
        if (end == null) return List.of();
        var reversed = new ArrayList<Control>();
        for (var node = end; node.parent != null; node = node.parent) reversed.add(node.control);
        return Plan.expand(reversed.reversed());
    }

    Node advance(Node from, Control control) {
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
            // A pending burnout must be observable before steering can differ.
            if (frame.boostLeft() > 0 && frame.boostLeft() <= durations[rocket] - Plan.BURN
                    && !distinguishable(frame, control, next)) return null;
            frame = next;
        }
        return new Node(world, frame, ignition, lead, from, control, from.index, 0);
    }

    boolean distinguishable(Replay.Frame before, Control control, Replay.Frame after) {
        var coast = Physics.glide(before.velocity(), control.look(), false);
        return dist(after.velocity(), coast.velocity()) > 2 * NOISE;
    }

    private boolean canFire(Replay.Frame f) {
        return f.requested() < min(stock, slots) && !f.pending() && !f.awaitingThrust() && f.boostLeft() == 0
                && !Cruise.mayLeaveOwner(f.velocity().scale(Plan.DELAY));
    }

    double entryScore(Replay.Frame f, int index, int remaining, Vec aim, double drift) {
        double error = dist(f.position(), aim);
        return index - 1.15 * error - .78 * drift - .7 * f.requested();
    }

    Node rank(Node node) {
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
        double drift = dist(p.add(v.scale(2)), path.get(min(index + 3, end)));
        double score = entryScore(f, index, end - index, path.get(index), drift);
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

    boolean nearPad(Replay.Frame f) {
        if (f.mode() != Mode.GLIDE || f.awaitingThrust() || f.boostLeft() > 0 || f.pending()) return false;
        double h = f.position().y() - task.target().center().y();
        double d = task.target().distance(f.position());
        return h >= .1 && h <= 25 && d <= 28 && h >= .15 * d;
    }

    Node connect(Node from) {
        var f = from.frame;
        var limit = task.limits();
        int ticks = min(256, limit.ticks() - f.tick());
        var local = new Scenario(task.known(), new Start(Mode.GLIDE, f.position(), f.velocity(), f.look()),
                new Gear(task.gear().durability(), 0, 0), task.target(),
                new Limits(ticks, 0, limit.horizontal(), limit.descent()), task.glideTicks(),
                List.of(), Map.of(), Set.of(), Map.of(), Set.of());
        // Both landing solvers reject residual slide at contact. Replay
        // the selected approach again with the original limits and clock.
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

    Node initial() {
        var world = new Replay(task, map);
        return new Node(world, world.initial(), -Plan.ACK, null, null, null, 0, 0);
    }

    Node find() {
        var root = initial();
        if (root.frame.result() != Replay.Result.RUNNING || stock == 0) return null;
        var jump = advance(root, new Control(1, new Look(0, 0), Set.of(JUMP)));
        if (jump == null || !canFire(jump.frame)) return null;
        if (path.isEmpty()) guide();
        noGuide = path.isEmpty();
        return noGuide ? null : search(jump);
    }

    Node search(Node start) {
        return search(start, 0);
    }

    Node search(Node start, int earliest) {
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
}
