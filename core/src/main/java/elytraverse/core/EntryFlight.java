package elytraverse.core;

import elytraverse.core.Replay.Frame;
import elytraverse.core.Scenario.Control;

import java.util.ArrayList;
import java.util.List;

import static elytraverse.core.EntrySearch.LEAD_TICKS;
import static elytraverse.core.EntrySearch.LONGEST;
import static elytraverse.core.Guidance.*;
import static elytraverse.core.Scenario.Action.IGNITE;

/** One rocket, with a common command until the observed velocity separates two timings. */
final class EntryFlight {
    private static final int SPAN = LONGEST - Plan.BURN + 1;

    record Build(EntryFlight flight, int steps) {}
    record Result(int steps, boolean accepted, List<Frame> preview) {}

    // Half-open range in delay-major, then duration-major order. While
    // indistinguishable, all members have the same motion and control history.
    record State(Replay world, Frame frame, Vec lead, int lo, int hi) {
        boolean matches(Vec position, Vec velocity) {
            return dist(frame.velocity(), velocity) <= NOISE && dist(frame.position(), position) <= EPS;
        }
    }

    private final List<List<Control>> paths;
    private final int ticks;
    private State current, usual, other;
    private int steps;

    private EntryFlight(List<List<Control>> paths, Replay world) {
        this.paths = paths.stream().map(List::copyOf).toList();
        ticks = paths.stream().mapToInt(List::size).max().orElse(0);
        current = new State(world, world.initial(), null, 0, paths.size());
    }

    static Build compile(Scenario task, Terrain view, List<List<Control>> paths, int budget) {
        task.requireStaticTask();
        if (paths.size() != Plan.DELAY * SPAN || budget <= 0 || task.start().mode() != Scenario.Mode.GROUND
                || task.gear().boostTicks() != 0) return new Build(null, 0);
        var map = view.snapshot();
        var flight = new EntryFlight(paths, new Replay(task, map));
        boolean valid = flight.current.frame.result() == Replay.Result.RUNNING
                && flight.walk(flight.current, map, Integer.MAX_VALUE, budget, null);
        return new Build(valid ? flight : null, flight.steps);
    }

    // The live controller can use these exact successors for observation
    // without simulating the same command or revealing an assumed duration.
    State usual() { return usual; }
    State other() { return other; }

    int ticks() {
        return ticks;
    }

    Control next() {
        if (current == null || current.frame.result() != Replay.Result.RUNNING) return null;
        return paths.get(current.lo).get(current.frame.tick());
    }

    // A failed check irrevocably hands control back to the ordinary planner.
    // Fork only from the observed state and always bind the current terrain.
    Result check(Terrain map, int horizon, boolean preview) {
        steps = 0;
        usual = other = null;
        List<Frame> points = preview ? new ArrayList<>() : null;
        boolean ok = current != null && horizon > 0 && current.frame.result() == Replay.Result.RUNNING;
        if (ok) {
            if (preview) points.add(current.frame);
            ok = walk(current, map, horizon, Integer.MAX_VALUE, points);
        }
        if (!ok) current = usual = other = null;
        return new Result(steps, ok, ok && preview ? List.copyOf(points) : List.of());
    }

    // An unexpected early loss can match the live controller's exact coast
    // hypothesis yet be close to a powered prediction. Never resume a row
    // whose successor is not the one the controller actually adopted.
    boolean observe(Frame adopted, Vec velocity) {
        if (observe(adopted.position(), velocity) && current.frame == adopted) return true;
        current = null;
        return false;
    }

    boolean observe(Vec position, Vec velocity) {
        boolean normal = usual != null && usual.matches(position, velocity);
        boolean branch = other != null && other.matches(position, velocity);
        current = normal == branch ? null : normal ? usual : other;
        usual = other = null;
        return current != null;
    }

    private boolean walk(State state, Terrain map, int horizon, int budget, List<Frame> points) {
        while (horizon-- > 0) {
            var f = state.frame;
            int tick = f.tick();
            if (steps >= budget || paths.get(state.lo).size() <= tick) return false;
            var c = paths.get(state.lo).get(tick);
            if (c.ticks() != 1) return false;
            for (int i = state.lo + 1; i < state.hi; i++)
                if (paths.get(i).size() <= tick || !c.equals(paths.get(i).get(tick))) return false;
            if (c.actions().contains(IGNITE)
                    && (f.requested() != 0 || Cruise.mayLeaveOwner(f.velocity().scale(Plan.DELAY)))) return false;

            // At acknowledgement the early delay gets thrust. At burnout
            // the shortest remaining duration coasts on this same command.
            boolean early = f.pending() && f.awaitingThrust();
            boolean off = f.boostLeft() > 0 && f.boostLeft() < SPAN;
            int mid = state.lo;
            State alternative = null;
            if (early || off) {
                mid += early ? SPAN : 1;
                if (mid >= state.hi || budget - steps < 2) return false;
                alternative = step(state, map, c, early, off, state.lo, mid);
                if (alternative == null) return false;
            }
            var next = step(state, map, c, f.awaitingThrust() && !f.pending(), false, mid, state.hi);
            if (next == null) return false;
            if (state == current) {
                usual = next;
                other = alternative;
            }
            if (alternative != null && (dist(next.frame.velocity(), alternative.frame.velocity()) <= 2 * NOISE
                    || !walk(alternative, map, horizon, budget, null))) return false;
            if (points != null) points.add(next.frame);
            if (next.frame.result() == Replay.Result.SUCCESS)
                return next.frame.requested() == 1 && next.hi - next.lo == 1
                        && paths.get(next.lo).size() == next.frame.tick();
            if (next.frame.tick() >= paths.get(next.lo).size()) return false;
            state = next;
        }
        return true;
    }

    private State step(State state, Terrain map, Control c, boolean start, boolean stop, int lo, int hi) {
        var world = state.world.fork(map);
        if (stop) world = world.coast();
        var f = state.frame;
        steps++;
        var result = world.step(c.look(), c.actions(), f.pending(), start ? LONGEST : 0);
        if (result != Replay.Result.RUNNING && result != Replay.Result.SUCCESS) return null;
        Vec lead = null;
        if (state.lead != null) {
            var probe = Physics.glide(state.lead, c.look(), true);
            if (world.checkLateral(f, probe.move()) != Replay.Result.RUNNING) return null;
            if (f.awaitingThrust() || f.boostLeft() > LONGEST - LEAD_TICKS) lead = probe.velocity();
        } else if (c.actions().contains(IGNITE)) {
            lead = Physics.glide(f.velocity(), c.look(), true).velocity();
        }
        var after = world.frame(result);
        if (after.impact() != null && after.impact().horizontal() >= Physics.MIN_SPEED) return null;
        return new State(world, after, lead, lo, hi);
    }
}
