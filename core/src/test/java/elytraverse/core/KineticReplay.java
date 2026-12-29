package elytraverse.core;

import static elytraverse.core.Scenario.*;

import java.util.*;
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
    }

    record Outcome(String status, int ticks, int rockets) {
        Outcome(String status, Replay.Frame frame) {
            this(status, frame.tick(), frame.requested());
        }
    }

    static Outcome run(Scenario task, Terrain terrain, Timing actual, Supplier<Control> next, Consumer<Vec> observe) {
        var world = new Replay(task, terrain);
        var frame = world.initial();
        int ignition = -1000, delay = 0, burn = 0;
        Vec lead = null;
        while (frame.result() == Replay.Result.RUNNING) {
            var c = next.get();
            if (c == null) return new Outcome(frame.tick() == 0 ? "NO_PLAN" : "INPUT_END", frame);
            if (c.ticks() != 1) throw new AssertionError("unexpanded control");
            boolean fire = c.actions().contains(Action.IGNITE);
            if (fire) {
                if (frame.requested() >= actual.delays.length) return new Outcome("NO_TIMING", frame);
                if (Cruise.mayLeaveOwner(frame.velocity().scale(Plan.DELAY))) return new Outcome("DETACHED", frame);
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
            frame = world.frame(result);
            if (result == Replay.Result.RUNNING) observe.accept(frame.velocity());
        }
        return new Outcome(frame.result().name(), frame);
    }

    static Outcome fixed(Scenario task, Terrain terrain, Timing actual, List<Control> controls) {
        var steps = controls.iterator();
        return run(task, terrain, actual, () -> steps.hasNext() ? steps.next() : null, v -> {});
    }

    // Build one executable policy from the candidate paths. Two predictions
    // within twice the observation tolerance cannot authorize distinct actions.
    static final class Policy {
        private Control action;
        private final Map<Vec, Policy> edges = new HashMap<>();

        private Policy learn(Vec v) {
            for (var other : edges.keySet())
                if (!v.equals(other) && Guidance.dist(v, other) <= 2 * Guidance.NOISE)
                    throw new AssertionError("ambiguous observation");
            return edges.computeIfAbsent(v, key -> new Policy());
        }

        private Policy select(Vec v) {
            for (var edge : edges.entrySet())
                if (Guidance.dist(v, edge.getKey()) <= Guidance.NOISE) return edge.getValue();
            return null;
        }

        Outcome fly(Scenario task, Terrain terrain, Timing actual) {
            Policy[] cursor = {this};
            return run(task, terrain, actual, () -> cursor[0] == null ? null : cursor[0].action,
                    v -> cursor[0] = cursor[0].select(v));
        }
    }

    static Policy compile(Scenario task, Terrain view, List<List<Control>> paths) {
        if (paths.size() != 24 && paths.size() != 26) throw new AssertionError("incomplete single-rocket policy");
        var root = new Policy();
        for (int i = 0; i < paths.size(); i++) {
            var controls = paths.get(i).iterator();
            Policy[] cursor = {root};
            var result = run(task, view, Timing.single(i, paths.size()), () -> {
                if (!controls.hasNext()) return null;
                var c = controls.next();
                var decision = cursor[0];
                if (decision.action != null && !decision.action.equals(c))
                    throw new AssertionError("different controls before distinguishable velocity");
                return decision.action = c;
            }, v -> cursor[0] = cursor[0].learn(v));
            if (!result.status.equals("SUCCESS") || controls.hasNext() || result.rockets != 1)
                throw new AssertionError("invalid branch " + i + " " + result);
        }
        return root;
    }
}
