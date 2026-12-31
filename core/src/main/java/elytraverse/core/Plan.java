package elytraverse.core;

import elytraverse.core.Replay.Frame;
import elytraverse.core.Replay.Result;
import elytraverse.core.Scenario.Action;
import elytraverse.core.Scenario.Control;

import java.util.*;

/** A verified static flight and the observations required before each action. */
public final class Plan {
    public static final int ACK = 1, DELAY = 2, BURN = 20;
    private final Scenario flight;
    private final List<Frame> trace;

    public Plan(Scenario flight, List<Frame> trace) {
        this.flight = flight;
        this.trace = trace;
    }

    public static Scenario schedule(Scenario task, List<Control> controls) {
        Set<Integer> confirmations = new HashSet<>();
        Map<Integer, Integer> burns = new HashMap<>();
        int tick = 1;
        for (Control c : controls) {
            if (c.actions().contains(Action.IGNITE)) {
                confirmations.add(tick + ACK);
                burns.put(tick + DELAY, BURN);
            }
            tick += c.ticks();
        }
        return new Scenario(task.known(), task.start(), task.gear(), task.target(), task.limits(), task.glideTicks(),
                List.copyOf(controls), task.edits(), Set.copyOf(confirmations), Map.copyOf(burns), Set.of());
    }

    List<Control> controls() { return flight.controls(); }

    public static List<Control> expand(List<Control> path) {
        var steps = new ArrayList<Control>();
        for (Control c : path) {
            for (int i = 0; i < c.ticks(); i++) {
                steps.add(new Control(1, c.look(), i == 0 ? c.actions() : Set.of()));
            }
        }
        return List.copyOf(steps);
    }

    public List<Frame> trace() {
        return trace;
    }

    /** Smallest horizontal target margin from contact through the final stable tick. */
    public double minMargin() {
        var target = flight.target();
        double farthest = 0;
        // Each supported movement is a straight segment, so its endpoints suffice.
        for (Frame frame : trace.reversed()) {
            if (frame.mode() != Scenario.Mode.LANDING) break;
            if (frame.contact() != null) farthest = Math.max(farthest, target.distance(frame.contact()));
            farthest = Math.max(farthest, target.distance(frame.position()));
        }
        return target.radius() - farthest;
    }

    /** Append to the original task to obtain an independent Replay input. */
    public String script() {
        StringBuilder text = new StringBuilder();
        for (Control c : flight.controls()) {
            text.append("control ").append(c.ticks()).append(' ').append(c.look().yaw())
                    .append(' ').append(c.look().pitch());
            for (Action action : Action.values()) {
                if (c.actions().contains(action)) text.append(' ').append(action);
            }
            text.append('\n');
        }
        for (int t : new TreeSet<>(flight.confirmations())) text.append("confirm ").append(t).append('\n');
        for (int t : new TreeSet<>(flight.burns().keySet())) {
            text.append("boost ").append(t).append(' ').append(flight.burns().get(t)).append('\n');
        }
        new TreeMap<>(flight.slowFallingUpdates()).forEach((t, remaining) ->
                text.append("slow_update ").append(t).append(' ').append(remaining).append('\n'));
        var push = flight.push();
        if (push != null) {
            text.append("push ").append(push.tick());
            for (var v : List.of(push.position(), push.velocity()))
                text.append(' ').append(v.x()).append(' ').append(v.y()).append(' ').append(v.z());
            text.append('\n');
        }
        return text.toString();
    }

    /** Stop permanently on the first unexpected observation, before issuing another action. */
    public final class Controller {
        private int tick, segment, offset;
        private boolean stopped;

        public Optional<Control> next(Frame observed) {
            if (stopped || tick == trace.size() - 1 || !trace.get(tick).equals(observed)) {
                stopped = true;
                return Optional.empty();
            }
            Control c = flight.controls().get(segment);
            var next = new Control(1, c.look(), offset == 0 ? c.actions() : Set.of());
            tick++;
            if (++offset == c.ticks()) {
                offset = 0;
                segment++;
            }
            return Optional.of(next);
        }
    }

    public Frame execute() {
        var controller = new Controller();
        Replay world = new Replay(flight);
        Frame observed = world.initial();
        while (observed.result() == Result.RUNNING) {
            Control c = controller.next(observed).orElseThrow(() -> new IllegalStateException("plan invalidated"));
            observed = world.frame(world.step(c.look(), c.actions()));
        }
        if (!observed.equals(trace.getLast())) throw new IllegalStateException("unexpected final state");
        return observed;
    }
}
