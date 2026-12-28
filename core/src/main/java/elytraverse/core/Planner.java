package elytraverse.core;

import elytraverse.core.Physics.Look;
import elytraverse.core.Replay.Frame;
import elytraverse.core.Replay.Result;
import elytraverse.core.Scenario.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static elytraverse.core.Scenario.Action.*;
import static elytraverse.core.Scenario.Mode.*;

/** Bounded weighted A* over short constant-attitude controls on a static snapshot. */
public final class Planner {
    public static final int DEFAULT_STEPS = 200_000;
    static final int STRIDE = 6;
    static final int[] TURNS = {0, 45, -45, 90, -90, 135, -135, 180};
    static final double TURN_STEP = 360.0 / TURNS.length;
    static final int[] PITCHES = {0, -25, 25, -55, 55};

    public enum Status { VERIFIED, REJECTED, EXHAUSTED, STEP_LIMIT, TIMEOUT, VERIFICATION_FAILED }
    public record Work(int generated, int enqueued, int popped, int expanded, int merged,
                       int steps, int fitTrials, int fitSteps, int verificationSteps, long sweeps, long emptySweeps) {}
    public record Report(Status status, Plan plan, Result reason, Work work) {}

    // Absolute controls can change instantly. Previous look has no effect on the next edge.
    record Key(Mode mode, long x, long y, long z, long vx, long vy, long vz, int rockets, int boost) {
        static Key of(Frame state) {
            Vec p = state.position(), v = state.velocity();
            return new Key(state.mode(), Math.round(p.x() * 2), Math.round(p.y() * 2), Math.round(p.z() * 2),
                    Math.round(v.x() * 10), Math.round(v.y() * 10), Math.round(v.z() * 10),
                    state.requested(), state.boostLeft());
        }
    }

    private record Node(Node parent, Control edge, Replay cursor, Frame state, double score, int order) {}
    private record Trial(Replay cursor, Control edge, Frame end, double error) {}

    private final PriorityQueue<Node> queue = new PriorityQueue<>(
            Comparator.comparingDouble(Node::score).thenComparingInt(Node::order));
    private final Map<Key, Integer> earliest = new HashMap<>();
    private final Scenario task;
    private final Double deployYaw;
    private final boolean shortTurns;
    private final Replay root;
    private final int maxSteps;
    private final long started = System.nanoTime();
    private final long timeoutNanos;
    private int generated, enqueued, popped, expanded, merged, steps, fitTrials, fitSteps, verificationSteps;
    private long verificationSweeps;

    private Planner(Scenario task, int maxSteps, int timeoutMillis, Double deployYaw, boolean shortTurns) {
        if (maxSteps < 1 || timeoutMillis < 0) throw new IllegalArgumentException("invalid search budget");
        task.requireStaticTask();
        this.task = task;
        this.deployYaw = deployYaw;
        this.shortTurns = shortTurns;
        this.maxSteps = maxSteps;
        timeoutNanos = timeoutMillis * 1_000_000L;
        root = new Replay(task, true);
    }

    public static Report solve(Scenario task, int maxSteps, int timeoutMillis) {
        return new Planner(task, maxSteps, timeoutMillis, null, false).search();
    }

    // Isolate the effect of rotating the deployment grid in offline comparisons.
    static Report withDeployYaw(Scenario task, int maxSteps, double yaw) {
        return new Planner(task, maxSteps, 0, yaw, false).search();
    }

    // Vary only the holding time of powered steering, keeping the same angular grid.
    static Report withShortTurns(Scenario task, int maxSteps) {
        return new Planner(task, maxSteps, 0, null, true).search();
    }

    private boolean expired() {
        return timeoutNanos > 0 && System.nanoTime() - started >= timeoutNanos;
    }

    private Report finish(Status status, Plan plan, Result reason) {
        Work work = new Work(generated, enqueued, popped, expanded, merged,
                steps, fitTrials, fitSteps, verificationSteps, root.queries() + verificationSweeps, root.emptySweeps());
        return new Report(status, plan, reason, work);
    }

    private Report search() {
        Frame initial = root.initial();
        if (initial.result() != Result.RUNNING) return finish(Status.REJECTED, null, initial.result());
        offer(null, null, root, initial);
        double bestError = Double.POSITIVE_INFINITY;
        while (!queue.isEmpty()) {
            if (expired()) return finish(Status.TIMEOUT, null, null);
            Node node = queue.remove();
            popped++;
            if (earliest.get(Key.of(node.state)) < node.state.tick()) continue;
            expanded++;
            Trial best = null;
            for (Control edge : actions(node.state)) {
                generated++;
                Trial trial = simulate(node.cursor, edge);
                if (trial == null) return limit();
                Result result = trial.end.result();
                if (result == Result.SUCCESS) return verify(node, trial.edge, trial.end);
                if (result == Result.RUNNING) {
                    offer(node, edge, trial.cursor, trial.end);
                } else if (trial.error < bestError) {
                    // Spend refinement work only on improvements from the discrete queue.
                    bestError = trial.error;
                    best = trial;
                } else if (node.parent == null && initial.mode() == GROUND && initial.velocity().horizontal() == 0) {
                    return finish(Status.REJECTED, null, result);
                }
            }
            if (best != null) {
                int before = steps;
                Trial fitted = refine(node.cursor, best);
                fitSteps += steps - before;
                if (fitted == null) return limit();
                if (fitted.end.result() == Result.SUCCESS) return verify(node, fitted.edge, fitted.end);
            }
        }
        return finish(expired() ? Status.TIMEOUT : Status.EXHAUSTED, null, null);
    }

    private Report limit() {
        return finish(steps >= maxSteps ? Status.STEP_LIMIT : Status.TIMEOUT, null, null);
    }

    private Trial simulate(Replay source, Control edge) {
        Replay branch = source.fork();
        boolean ignite = edge.actions().contains(IGNITE);
        int elapsed = 0;
        Result result;
        Frame contact = null;
        do {
            if (steps >= maxSteps || expired()) return null;
            result = branch.step(edge.look(), elapsed == 0 ? edge.actions() : Set.of(),
                    ignite && elapsed == Plan.ACK, ignite && elapsed == Plan.DELAY ? Plan.BURN : 0);
            steps++;
            elapsed++;
            if (branch.landed() && contact == null) contact = branch.frame(result);
        } while (result == Result.RUNNING && (elapsed < edge.ticks() || branch.landed()));
        double error = Double.POSITIVE_INFINITY;
        if (result == Result.MISSED_TARGET || result == Result.SLID_OUT) {
            // Center the approximate slide segment and account for its half-length.
            Vec p = contact.contact(), v = contact.impact(), goal = task.target().center();
            double half = (task.glideTicks() + 2.0) * 0.5;
            error = Math.hypot(p.x() + half * v.x() - goal.x(), p.z() + half * v.z() - goal.z())
                    + half * v.horizontal();
        }
        if (result == Result.SUCCESS) edge = new Control(elapsed, edge.look(), edge.actions());
        return new Trial(branch, edge, branch.frame(result), error);
    }

    // Coordinate search changes only the final attitude. Every trial uses the full tick model.
    private Trial refine(Replay source, Trial best) {
        for (double delta = 22.5; delta >= 2; delta /= 2) {
            for (int axis = 0; axis < 2; axis++) {
                Look origin = best.edge.look();
                for (int sign = -1; sign <= 1; sign += 2) {
                    double yaw = origin.yaw() + (axis == 0 ? sign * delta : 0);
                    double pitch = origin.pitch() + (axis == 1 ? sign * delta : 0);
                    if (Math.abs(pitch) > 90) continue;
                    fitTrials++;
                    Trial trial = simulate(source, new Control(best.edge.ticks(), new Look(yaw, pitch), best.edge.actions()));
                    if (trial == null || trial.end.result() == Result.SUCCESS) return trial;
                    if (trial.error < best.error) best = trial;
                }
            }
        }
        return best;
    }

    private Report verify(Node parent, Control last, Frame predicted) {
        if (predicted.tick() > maxSteps - steps) return finish(Status.STEP_LIMIT, null, null);
        var path = new ArrayList<Control>();
        path.add(last);
        for (Node n = parent; n.parent != null; n = n.parent) path.add(n.edge);
        Collections.reverse(path);
        Scenario flight = Plan.schedule(task, path);
        Replay validator = new Replay(flight);
        var trace = new ArrayList<Frame>();
        Frame actual = validator.execute(trace::add);
        verificationSweeps = validator.queries();
        verificationSteps = actual.tick();
        steps += verificationSteps;
        if (!actual.equals(predicted)) return finish(Status.VERIFICATION_FAILED, null, actual.result());
        Plan plan = new Plan(flight, List.copyOf(trace));
        if (expired()) return finish(Status.TIMEOUT, null, null);
        return finish(Status.VERIFIED, plan, Result.SUCCESS);
    }

    private void offer(Node parent, Control edge, Replay cursor, Frame state) {
        Key key = Key.of(state);
        Integer previous = earliest.get(key);
        if (previous != null && previous <= state.tick()) {
            merged++;
            return;
        }
        earliest.put(key, state.tick());
        Vec p = state.position(), v = state.velocity(), goal = task.target().center();
        // Project four ticks of momentum. Favor keeping descent room until the range closes.
        double range = Math.hypot(goal.x() - p.x() - 4 * v.x(), goal.z() - p.z() - 4 * v.z());
        double height = p.y() - goal.y() + 4 * v.y();
        double remaining = Math.hypot(range, 3 * height - range);
        queue.add(new Node(parent, edge, cursor, state, state.tick() + 3 * remaining, enqueued++));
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
        if (deploy && deployYaw != null) bearing = deployYaw;
        boolean canIgnite = s.available() > 0 && s.requested() < task.limits().rockets()
                && s.boostLeft() == 0 && !s.pending() && !s.awaitingThrust();
        for (int turn : TURNS) {
            for (int pitch : PITCHES) {
                var look = new Look(bearing + turn, pitch);
                edges.add(new Control(STRIDE, look, deploy ? Set.of(DEPLOY) : Set.of()));
                if (shortTurns && s.boostLeft() > 0) {
                    edges.add(new Control(STRIDE / 2, look, Set.of()));
                }
                if (canIgnite) edges.add(new Control(STRIDE, look,
                        deploy ? Set.of(DEPLOY, IGNITE) : Set.of(IGNITE)));
            }
        }
        return edges;
    }

    public static void main(String... args) {
        try {
            if (args.length < 1 || args.length > 3) {
                throw new IllegalArgumentException("usage: Planner FILE.task [maxSteps [timeoutMillis]]");
            }
            String text = Files.readString(Path.of(args[0]));
            int budget = args.length > 1 ? Integer.parseInt(args[1]) : DEFAULT_STEPS;
            int timeout = args.length > 2 ? Integer.parseInt(args[2]) : 0;
            Scenario task = Scenario.parseTask(text);
            long start = System.nanoTime();
            Report report = solve(task, budget, timeout);
            double millis = (System.nanoTime() - start) / 1e6;
            String reason = report.reason == null ? "" : " reason=" + report.reason;
            System.err.printf(Locale.ROOT, "%s%s %.3fms %s%n", report.status, reason, millis, report.work);
            if (report.plan == null) System.exit(1);
            Frame end = report.plan.execute();
            System.err.println("execution=" + end.result() + " ticks=" + end.tick() + " rockets=" + end.requested());
            System.out.print(text.stripTrailing() + "\n" + report.plan.script());
        } catch (IOException | IllegalArgumentException e) {
            System.err.println("INVALID_INPUT " + e.getMessage());
            System.exit(2);
        }
    }
}
