package elytraverse.core;

import static elytraverse.core.Scenario.*;

import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Independent action replay. A controller sees velocity after each move, never the rocket's clock. */
final class KineticReplay {
    record Timing(int[] delays, int[] durations) {
        static Timing repeat(int count, int delay, int burn) {
            var timing = new Timing(new int[count], new int[count]);
            Arrays.fill(timing.delays, delay);
            Arrays.fill(timing.durations, burn);
            return timing;
        }

        // Match the draw order of CavernStudy and EnclosureStudy.
        static Timing sampled(int count, int id, int delay) {
            var random = CavernStudy.timing(id);
            var timing = repeat(count, delay, Plan.BURN + random.nextInt(12));
            for (int i = 1; i < count; i++) {
                timing.delays[i] = random.nextInt(1, 3);
                timing.durations[i] = Plan.BURN + random.nextInt(12);
            }
            return timing;
        }

        static Timing single(int index, int total) {
            int count = total / 2;
            return repeat(1, 1 + index / count, Plan.BURN + index % count);
        }

        // Rows vary the second rocket first. A path ending after one ignition
        // must still be executable for every assignment to the unused rocket.
        static Timing branch(int index, int total) {
            if (total == 24 || total == 26) return single(index, total);
            if (total != 24 * 24 && total != 26 * 26) throw new AssertionError("incomplete timing table: " + total);
            int stride = total == 24 * 24 ? 24 : 26;
            var first = single(index / stride, stride);
            var second = single(index % stride, stride);
            return new Timing(new int[]{first.delays[0], second.delays[0]},
                    new int[]{first.durations[0], second.durations[0]});
        }
    }

    record Outcome(String status, int ticks, int rockets, double maxTurn, int turns90, int enRoute90) {
        Outcome(String status, int ticks, int rockets) {
            this(status, ticks, rockets, 0, 0, 0);
        }
    }

    static Outcome run(Scenario task, Terrain terrain, Timing actual, Supplier<Control> next, Consumer<Vec> observe) {
        return execute(task, terrain, actual, next, (p, v) -> observe.accept(v));
    }

    static Outcome execute(Scenario task, Terrain terrain, Timing actual,
                           Supplier<Control> next, BiConsumer<Vec, Vec> observe) {
        var world = new Replay(task, terrain);
        var frame = world.initial();
        int ignition = -1000, delay = 0, burn = 0;
        int turns90 = 0, enRoute90 = 0;
        double maxTurn = 0;
        String stopped = null;
        Vec lead = null;
        while (frame.result() == Replay.Result.RUNNING) {
            var c = next.get();
            if (c == null) {
                stopped = frame.tick() == 0 ? "NO_PLAN" : "INPUT_END";
                break;
            }
            if (c.ticks() != 1) throw new AssertionError("unexpanded control");
            boolean fire = c.actions().contains(Action.IGNITE);
            if (fire) {
                if (frame.requested() >= actual.delays.length) stopped = "NO_TIMING";
                else if (Cruise.mayLeaveOwner(frame.velocity().scale(Plan.DELAY))) stopped = "DETACHED";
                if (stopped != null) break;
                ignition = frame.tick() + 1;
                delay = actual.delays[frame.requested()];
                burn = actual.durations[frame.requested()];
            }
            int age = frame.tick() + 1 - ignition;
            var result = world.step(c.look(), c.actions(), age == Plan.ACK, age == delay ? burn : 0);
            // Recheck the earlier server impulse even if the client path clears the wall.
            if (result == Replay.Result.RUNNING && lead != null) {
                var probe = Physics.glide(lead, c.look(), true);
                result = world.checkLateral(frame, probe.move());
                lead = age < delay + 8 ? probe.velocity() : null;
            } else if (fire) {
                lead = Physics.glide(frame.velocity(), c.look(), true).velocity();
            }
            var previous = frame;
            frame = world.frame(result);
            // Cruise declines contact while there is still ordinary horizontal motion.
            if (result == Replay.Result.RUNNING && frame.impact() != null
                    && frame.impact().horizontal() >= Physics.MIN_SPEED) {
                stopped = "IMPACT";
                break;
            }
            if (previous.mode() == Mode.GLIDE && frame.mode() == Mode.GLIDE && previous.look() != frame.look()) {
                Vec a = Physics.prepare(previous.look()).sight(), b = Physics.prepare(frame.look()).sight();
                double dot = Guidance.dot(a, b);
                double cosine = dot / (Guidance.dist(a, Vec.ZERO) * Guidance.dist(b, Vec.ZERO));
                maxTurn = Math.max(maxTurn, Math.toDegrees(Math.acos(Math.clamp(cosine, -1, 1))));
                if (dot < 0) {
                    turns90++;
                    if (task.target().distance(previous.position()) > 16) enRoute90++;
                }
            }
            if (result == Replay.Result.RUNNING) observe.accept(frame.position(), frame.velocity());
        }
        return new Outcome(stopped == null ? frame.result().name() : stopped, frame.tick(), frame.requested(),
                maxTurn, turns90, enRoute90);
    }

    static Outcome fixed(Scenario task, Terrain terrain, Timing actual, List<Control> controls) {
        var steps = controls.iterator();
        return run(task, terrain, actual, () -> steps.hasNext() ? steps.next() : null, v -> {});
    }

    // Build one executable policy from the candidate paths. Two predictions
    // within twice the observation tolerance cannot authorize distinct actions.
    static final class Policy {
        private Control action;
        private Vec position;
        private final Map<Vec, Policy> edges = new HashMap<>();
        private double gap = Double.POSITIVE_INFINITY;

        Control action() { return action; }

        double minGap() {
            double min = gap;
            for (var child : edges.values()) min = Math.min(min, child.minGap());
            return min;
        }

        // The same observed history must lead to one command. Only velocity
        // can select a branch; position is an additional consistency check.
        Policy accept(Control command, Vec position, Vec v) {
            if (command == null || position == null || v == null) return null;
            if (action != null && !action.equals(command)) return null;
            for (var other : edges.keySet()) {
                if (v.equals(other)) continue;
                double distance = Guidance.dist(v, other);
                if (distance <= 2 * Guidance.NOISE) return null;
                gap = Math.min(gap, distance);
            }
            var child = edges.computeIfAbsent(v, key -> new Policy());
            if (child.position != null && !child.position.equals(position)) return null;
            action = command;
            child.position = position;
            return child;
        }

        Policy select(Vec position, Vec velocity) {
            var child = select(velocity);
            return child != null && Guidance.dist(position, child.position) <= Guidance.EPS
                    ? child : null;
        }

        Policy select(Vec v) {
            for (var edge : edges.entrySet())
                if (Guidance.dist(v, edge.getKey()) <= Guidance.NOISE) return edge.getValue();
            return null;
        }

        Outcome fly(Scenario task, Terrain terrain, Timing actual) {
            Policy[] cursor = {this};
            return execute(task, terrain, actual, () -> cursor[0] == null ? null : cursor[0].action,
                    (p, v) -> cursor[0] = cursor[0].select(p, v));
        }
    }

    static Policy compile(Scenario task, Terrain view, List<List<Control>> paths) {
        if (paths.isEmpty()) throw new AssertionError("empty timing table");
        var root = new Policy();
        for (int i = 0; i < paths.size(); i++) {
            var timing = Timing.branch(i, paths.size());
            var controls = paths.get(i).iterator();
            Policy[] cursor = {root};
            var result = execute(task, view, timing, () -> {
                if (!controls.hasNext()) return null;
                var c = controls.next();
                var decision = cursor[0];
                if (decision.action != null && !decision.action.equals(c))
                    throw new AssertionError("different controls before distinguishable velocity");
                return decision.action = c;
            }, (p, v) -> {
                var node = cursor[0];
                cursor[0] = node.accept(node.action, p, v);
                if (cursor[0] == null) throw new AssertionError("ambiguous observation");
            });
            if (!result.status.equals("SUCCESS") || controls.hasNext() || result.rockets < 1)
                throw new AssertionError("invalid branch " + i + " " + result);
        }
        return root;
    }

    record Summary(int used1, int used2, int minTicks, int maxTicks, double maxTurn,
                   int maxTurns90, int maxEnRoute90, double minGap, int totalTurns90) {}

    static Summary verify(Scenario task, Terrain view, Terrain truth, List<List<Control>> paths,
                          int expected, BiConsumer<Timing, Outcome> output) {
        if (paths.size() != expected) throw new AssertionError("missing branch");
        // Share only immutable voxel data. The two caches are independent, and
        // each timing still starts a fresh replay and a fresh policy cursor.
        task.requireStaticTask();
        var policy = compile(task, view.snapshot(), paths);
        var world = truth.snapshot();
        int used1 = 0, min = Integer.MAX_VALUE, max = 0, turns = 0, enRoute = 0, total = 0;
        double angle = 0;
        for (int i = 0; i < expected; i++) {
            var actual = Timing.branch(i, expected);
            var end = policy.fly(task, world, actual);
            if (!end.status.equals("SUCCESS") || end.ticks != paths.get(i).size())
                throw new AssertionError("unverified observation branch " + i + " " + end);
            if (end.rockets == 1) used1++;
            min = Math.min(min, end.ticks);
            max = Math.max(max, end.ticks);
            turns = Math.max(turns, end.turns90);
            total += end.turns90;
            enRoute = Math.max(enRoute, end.enRoute90);
            angle = Math.max(angle, end.maxTurn);
            output.accept(actual, end);
        }
        return new Summary(used1, expected - used1, min, max, angle, turns, enRoute, policy.minGap(), total);
    }
}
