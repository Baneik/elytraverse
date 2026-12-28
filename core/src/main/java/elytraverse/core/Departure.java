package elytraverse.core;

import static elytraverse.core.Planner.*;
import static elytraverse.core.Scenario.Action.*;
import static elytraverse.core.Scenario.Mode.*;

import elytraverse.core.Physics.Look;
import elytraverse.core.Replay.Frame;
import elytraverse.core.Replay.Result;
import elytraverse.core.Scenario.*;

import java.util.*;

/** Weighted A* ending at the longest possible first burn. No duration oracle. */
final class Departure {
    record Part(String status, List<Control> route, List<Frame> trace, int steps) {}

    private record Node(
            Node parent,
            Control edge,
            Replay cursor,
            Frame state,
            double score,
            int order,
            long cost) {}

    private final PriorityQueue<Node> queue =
            new PriorityQueue<>(
                    Comparator.comparingDouble(Node::score).thenComparingInt(Node::order));
    private final Map<Key, Long> cheapest = new HashMap<>();
    private final Scenario task;
    private final int upper, limit;
    private final Double heading;
    private final double buffer;
    private int steps, enqueued;

    Departure(Scenario task, int upper, int limit, Double heading, double buffer) {
        this.task = task;
        this.upper = upper;
        this.limit = limit;
        this.heading = heading;
        this.buffer = buffer;
    }

    private static boolean event(Frame f) {
        return f.thrust() && f.boostLeft() == 0;
    }

    private void charge() {
        if (steps >= limit || Thread.currentThread().isInterrupted())
            throw new Guidance.Stop("STEP_LIMIT");
        steps++;
    }

    private boolean room(Replay coast) {
        var look =
                GlidePath.look(
                        GlidePath.bearing(coast.frame(Result.RUNNING).velocity()) + Math.PI, 0);
        for (int i = 0; i < 6; i++) {
            charge();
            if (coast.step(look, Set.of(), false, 0) != Result.RUNNING || coast.landed())
                return false;
        }
        return true;
    }

    // A short coast is only a filter. Guidance will recheck all twelve cases.
    private boolean screen(Node n) {
        Replay on = n.parent.cursor.fork();
        int b = n.parent.state.boostLeft();
        for (int j = 0; j < n.edge.ticks(); j++, b--) {
            if (b <= 11) {
                Replay off = on.coast();
                charge();
                if (off.step(n.edge.look(), Set.of(), false, 0) != Result.RUNNING
                        || off.landed()
                        || !room(off)) return false;
            }
            charge();
            if (on.step(n.edge.look(), Set.of(), false, 0) != Result.RUNNING)
                throw new AssertionError();
        }
        return b > 0 || room(on);
    }

    private Part endpoint(Node n) {
        var path = new ArrayList<Control>();
        for (Node a = n; a.parent != null; a = a.parent) path.add(a.edge);
        Collections.reverse(path);
        var validator = new Replay(task, n.cursor.snapshot());
        var trace = new ArrayList<Frame>();
        trace.add(validator.initial());
        int fire = -100;
        for (Control c : Plan.expand(path)) {
            charge();
            if (c.actions().contains(IGNITE)) fire = trace.size();
            int age = trace.size() - fire;
            var result =
                    validator.step(
                            c.look(), c.actions(), age == Plan.ACK, age == Plan.DELAY ? upper : 0);
            if (result != Result.RUNNING) throw new AssertionError("invalid prefix");
            trace.add(validator.frame(result));
        }
        if (!trace.getLast().equals(n.state)) throw new AssertionError("divergent prefix");
        return new Part("PREFIX", path, trace, steps);
    }

    Part search(Replay root) {
        offer(null, null, root, root.frame(Result.RUNNING));
        try {
            while (!queue.isEmpty()) {
                Node node = queue.remove();
                if (cheapest.get(Key.of(node.state)) < node.cost) continue;
                if (node.state.requested() > 0 && node.state.boostLeft() < 11 && !screen(node))
                    continue;
                if (event(node.state)) return endpoint(node);
                for (Control edge : actions(node.state)) advance(node, edge);
            }
            return new Part("EXHAUSTED", null, null, steps);
        } catch (Guidance.Stop stop) {
            return new Part(stop.getMessage(), null, null, steps);
        }
    }

    private void advance(Node node, Control edge) {
        Replay branch = node.cursor.fork();
        boolean ignite = edge.actions().contains(IGNITE);
        int boost = node.state.boostLeft();
        int n = boost == 0 ? edge.ticks() : Math.min(boost, edge.ticks());
        var shortEdges = new ArrayList<Replay>(STRIDE);
        for (int i = 0; i < n; i++) {
            charge();
            var old = branch.frame(Result.RUNNING);
            var result =
                    branch.step(
                            edge.look(),
                            i == 0 ? edge.actions() : Set.of(),
                            ignite && i == Plan.ACK,
                            ignite && i == Plan.DELAY ? upper : 0);
            if (result != Result.RUNNING || branch.landed()) break;
            var now = branch.frame(result);
            if (now.thrust()) {
                charge();
                var a = new Tube(old.position(), old.velocity());
                var b = new Tube(now.position(), now.velocity(), buffer, buffer, 0, 0);
                if (!Arc.clear(branch.snapshot(), a, b)) break;
            }
            if (i + 1 == n) offer(node, new Control(n, edge.look(), edge.actions()), branch, now);
            else if (boost > 0) shortEdges.add(branch.fork());
        }
        for (int i = shortEdges.size(); i > 0; i--) {
            var p = shortEdges.get(i - 1);
            // Replay.fork does not retain transient fields. The next edge starts here.
            offer(node, new Control(i, edge.look(), edge.actions()), p, p.frame(Result.RUNNING));
        }
    }

    // How many distinct residues does repeating this duration visit modulo STRIDE?
    // Charge for additional phases only in search, never on the flight clock.
    private static int penalty(int duration) {
        int a = STRIDE, b = duration;
        while (b != 0) {
            int r = a % b;
            a = b;
            b = r;
        }
        return STRIDE * (STRIDE / a - 1);
    }

    private void offer(Node parent, Control edge, Replay cursor, Frame state) {
        Key key = Key.of(state);
        long cost = state.tick();
        if (parent != null) {
            cost += parent.cost - parent.state.tick();
            if (parent.state.boostLeft() > 0 && !event(state)) cost += penalty(edge.ticks());
        }
        Long previous = cheapest.get(key);
        if (previous != null && previous <= cost) {

            return;
        }
        cheapest.put(key, cost);
        Vec p = state.position(), v = state.velocity(), goal = task.target().center();
        // Project four ticks of momentum. Favor keeping descent room until the range closes.
        double range = Math.hypot(goal.x() - p.x() - 4 * v.x(), goal.z() - p.z() - 4 * v.z());
        double height = p.y() - goal.y() + 4 * v.y();
        // Keep the original short-range approach. Avoid rewarding climbs to
        // a reference height outside the known volume or costly to shed.
        double clearance = task.known().max().y() + 1 - Terrain.GLIDING - goal.y();
        int travel = Math.max(1, task.limits().ticks() - state.tick() - 20);
        double q = 0.9 * 0.98f;
        double sink = 0.02 * q / (1 - q);
        // Allow 1.5 times steady level sink in the reference, never in a hard test.
        double descent = 1.5 * sink * travel;
        double reserve = Math.min(descent, Math.max(0, clearance));

        double remaining = Math.hypot(range, 3 * height - Math.min(range, 3 * reserve));
        if (state.boostLeft() > 0 || event(state)) {
            double ref = Math.min(reserve, Math.hypot(Math.min(range / 3, reserve), 9));
            double climb = Math.hypot(range, 3 * (height - ref));
            remaining = Math.max(climb, .25 * climb + .75 * 1.5 * state.boostLeft());
        }
        queue.add(new Node(parent, edge, cursor, state, cost + 3 * remaining, enqueued++, cost));
    }

    private List<Control> actions(Frame s) {
        var edges = new ArrayList<Control>();
        if (s.mode() == GROUND) {
            edges.add(new Control(1, s.look(), Set.of(JUMP)));
            if (s.velocity().horizontal() > 0) edges.add(new Control(1, s.look(), Set.of()));
            return edges;
        }
        boolean deploy = s.mode() == AIR;
        if (deploy) edges.add(new Control(1, s.look(), Set.of()));
        if (task.gear().durability() < 2) return edges;
        Vec p = s.position(), goal = task.target().center();
        double bearing = Math.toDegrees(StrictMath.atan2(p.x() - goal.x(), goal.z() - p.z()));
        boolean canIgnite =
                s.requested() == 0
                        && s.available() > 0
                        && s.requested() < task.limits().rockets()
                        && s.boostLeft() == 0
                        && !s.pending()
                        && !s.awaitingThrust();
        // Only change steering while already gliding. Keep launch and ignition angles.
        if (heading != null && (deploy || s.requested() == 0)) bearing = heading;
        if (deploy) {
            for (int yaw : TURNS)
                for (int pitch : PITCHES) {
                    Look look = new Look(bearing + yaw, pitch);
                    edges.add(new Control(STRIDE, look, Set.of(DEPLOY)));
                    if (canIgnite) edges.add(new Control(STRIDE, look, Set.of(DEPLOY, IGNITE)));
                }
            return edges;
        }
        Look[] rays = s.boostLeft() > 0 ? BOOST : coast(s.velocity());
        for (Look ray : rays) {
            edges.add(new Control(STRIDE, new Look(bearing + ray.yaw(), ray.pitch()), Set.of()));
        }
        if (canIgnite) {
            for (int yaw : TURNS)
                for (int pitch : PITCHES) {
                    edges.add(new Control(STRIDE, new Look(bearing + yaw, pitch), Set.of(IGNITE)));
                }
        }
        return edges;
    }

    private static final Look[] BOOST = offsets(12, 8, 6, 9);
    private static final Look[] LOW = offsets(4, 4, 4, 18);
    private static final Look[] MID = offsets(6, 6, 6, 12);
    private static final Look[] HIGH = offsets(8, 8, 8, 9);

    // Adjacent level steering impulses lie on a circle of radius r. Use their chord
    // for a density estimate, not a bound on later motion or on safe clearance.
    private static Look[] coast(Vec velocity) {
        Vec v = Physics.trim(velocity);
        double r = GlidePath.B * v.horizontal() + GlidePath.A * 0.1 * Math.max(0, 0.02 - v.y());
        if (2 * r * Math.sin(Math.PI / 8) >= 0.08) return HIGH;
        return r >= 0.08 ? MID : LOW;
    }

    private static Look[] offsets(int level, int shallow, int steep, int shift) {
        var rays = new ArrayList<Look>();
        for (int i = 0; i < level; i++) {
            int k = i % 2 == 0 ? -i / 2 : (i + 1) / 2;
            for (int pitch : PITCHES) {
                int row = Math.round(pitch / 25f);
                int size = row == 0 ? level : Math.abs(row) == 1 ? shallow : steep;
                if (i >= size) continue;
                double yaw = k * (360.0 / size) + row * shift;
                rays.add(new Look(yaw > 180 ? yaw - 360 : yaw, pitch));
            }
        }
        return rays.toArray(Look[]::new);
    }
}
