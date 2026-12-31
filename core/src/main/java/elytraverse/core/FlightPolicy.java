package elytraverse.core;

import static elytraverse.core.Replay.Result.*;

import elytraverse.core.Scenario.*;

import java.util.*;

/** A static, observation-driven policy. The live cursor is never given burn durations. */
public final class FlightPolicy {
    public record Report(String status, int work, FlightPolicy policy) {}

    public record Path(List<Control> actions, List<Replay.Frame> frames) {}

    final Scenario task;
    final Terrain map;
    final Guidance.Node root;
    final int upper;
    final List<Control> unpowered;

    private FlightPolicy(
            Scenario task, Terrain map, Guidance.Node root, int upper, List<Control> unpowered) {
        this.task = task;
        this.map = map;
        this.root = root;
        this.upper = upper;
        this.unpowered = unpowered;
    }

    public static Report solve(Scenario task, int level, int budget) {
        task.requireStaticTask();
        int count = Math.min(task.gear().rockets(), task.limits().rockets());
        if (count < 0 || count > 2 || level < 1 || level > 3 || budget < 1)
            throw new IllegalArgumentException(
                    "expected 0-2 rockets of level 1-3 and a positive budget");
        Replay world = new Replay(task);
        var start = world.initial();
        if (start.result() != RUNNING || start.mode() != Mode.GROUND || start.boostLeft() != 0)
            return new Report("START", 0, null);
        if (count == 0) {
            var r = Planner.solve(task, budget, 0);
            return new Report(
                    r.status().name(),
                    r.work().steps(),
                    r.plan() == null
                            ? null
                            : new FlightPolicy(
                                    task,
                                    world.snapshot(),
                                    null,
                                    0,
                                    Plan.expand(r.plan().controls())));
        }
        // The static policy merges branches at different times under constant gravity.
        if (task.start().slowFallingTicks() > 0) return new Report("SLOW_FALLING", 0, null);
        var solver = new Guidance(task, world, count, level, budget);
        var status = solver.solve();
        return new Report(
                status,
                budget - solver.left,
                solver.policy == null
                        ? null
                        : new FlightPolicy(task, world.snapshot(), solver.policy, solver.hi, null));
    }

    public Cursor cursor() {
        return new Cursor();
    }

    /** A display path only. Drive the live cursor with real observations instead. */
    public Path preview() {
        var c = cursor();
        var frames = new ArrayList<Replay.Frame>();
        var actions = new ArrayList<Control>();
        frames.add(c.frame);
        while (c.frame.result() == RUNNING) {
            actions.add(c.next());
            frames.add(c.advance(null, null));
        }
        if (c.frame.result() != SUCCESS)
            throw new IllegalStateException("preview " + c.frame.result());
        return new Path(List.copyOf(actions), List.copyOf(frames));
    }

    public final class Cursor {
        private Guidance.Node node = root;
        private List<Control> path = node == null ? unpowered : node.path();
        private int index, age = -1;
        private Replay world = new Replay(task, map);
        private Replay.Frame frame = world.initial();
        private boolean approach;

        public Replay.Frame frame() {
            return frame;
        }

        public Control next() {
            if (frame.result() != RUNNING) throw new IllegalStateException("policy finished");
            return path.get(index);
        }

        public Replay.Frame observe(Vec position, Vec velocity) {
            return advance(Objects.requireNonNull(position), Objects.requireNonNull(velocity));
        }

        private Replay.Frame advance(Vec position, Vec velocity) {
            var control = next();
            if (control.actions().contains(Action.IGNITE)) age = 0;
            // The current action is identical for both hypotheses. Only its observed
            // end velocity can select the following action. Replay corrects the
            // nominal boost counter when the first missing impulse was observed.
            int j = index - (path.size() - 11);
            boolean probe = node != null && node.sense() != null && j >= 0;
            boolean off = probe && (velocity == null || node.sense()[j].expired(velocity));
            if (off) world = world.coast();
            frame =
                    world.frame(
                            world.step(
                                    control.look(),
                                    control.actions(),
                                    age == Plan.ACK,
                                    age == Plan.DELAY ? upper : 0));
            if (age >= 0) age++;
            index++;
            if (probe && (off || j == 10)) {
                node = node.tails()[off ? j : 11];
                index = 0;
                path = node.sense() != null ? node.path() : node.landing().coast();
            }
            if (node != null && node.landing() != null && !approach && index == path.size()) {
                approach = true;
                path =
                        node.landing()
                                .choose(position == null ? frame.position().y() : position.y())
                                .path();
                index = 0;
            }
            return frame;
        }
    }
}
