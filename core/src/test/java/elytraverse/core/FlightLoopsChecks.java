package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static java.lang.Math.*;

import java.util.Set;

/** The same opening can be crossed legitimately on a different approach. */
final class FlightLoopsChecks {
    private static final Vec START = new Vec(.5, 74, .5), SPEED = new Vec(.9, 0, 0);
    private static final Vec AIM = new Vec(8, 74, .5), GOAL = new Vec(100, 74, .5);
    private static final Control FIRE = new Control(1, new Physics.Look(-90, 0), Set.of(Action.IGNITE));

    private static Replay.Frame glide(int tick, Vec p, Vec v, int used) {
        return new Replay.Frame(tick, 0, Mode.GLIDE, p, v, FIRE.look(), used, 8 - used,
                false, false, 0, false, -1, null, null, 0, null, Replay.Result.RUNNING, 0);
    }

    private static FlightLoops lap(int end, double radius, Vec velocity, int gap, boolean fire) {
        var memory = new FlightLoops();
        Replay.Frame previous = null;
        for (int t = 0; t <= end; t++) {
            double a = (t - 20) * PI / 40;
            var p = START.add(new Vec(radius * sin(a), 0, radius * (1 - cos(a))));
            var v = t == 20 ? velocity : new Vec(cos(a), 0, sin(a)).scale(radius * PI / 40);
            var current = glide(t, p, v, fire && t > 20 ? 1 : 0);
            if (previous != null && t != gap) memory.observe(previous, current, t == 21 ? AIM : null);
            if (t == 20 && memory.repeated(current, GOAL, AIM, FIRE))
                throw new AssertionError("first attempt");
            previous = current;
        }
        return memory;
    }

    static void check() {
        var pad = new Target("pad", START.withY(64), .6, 0);
        var above = new FlightLoops();
        int used = 0;
        for (int t = 0; t < 120; t++) {
            var before = glide(t, START, Vec.ZERO, used);
            if (t == 30 || t == 70) used++;
            above.observe(before, glide(t + 1, START, Vec.ZERO, used), null);
            if (t == 60 && above.stalledAbove(glide(t + 1, START, Vec.ZERO, used), pad))
                throw new AssertionError("first attempt over pad");
        }
        if (!above.stalledAbove(glide(120, START, Vec.ZERO, used), pad)
                || above.stalledAbove(glide(120, START.withY(72), Vec.ZERO, used), pad)
                || above.stalledAbove(glide(120, AIM, Vec.ZERO, used), pad))
            throw new AssertionError("missed descent progress");
        var memory = lap(100, 12, SPEED, -1, true);
        var back = glide(100, START, SPEED, 1);
        var coast = new Control(1, FIRE.look(), Set.of());
        var reverse = new Control(1, new Physics.Look(90, 0), Set.of(Action.IGNITE));
        if (!memory.repeated(back, GOAL, AIM, FIRE) || !memory.repeated(back, GOAL, AIM, FIRE))
            throw new AssertionError("missed a repeat or consumed the query");
        if (memory.repeated(back, GOAL, AIM, coast) || memory.repeated(back, GOAL, AIM, reverse)
                || memory.repeated(back, AIM, AIM, FIRE) || memory.repeated(back, GOAL, AIM.withY(90), FIRE)
                || memory.repeated(glide(100, START.withY(77), SPEED, 1), GOAL, AIM, FIRE)
                || memory.repeated(glide(100, START, SPEED.scale(-1), 1), GOAL, AIM, FIRE)
                || memory.repeated(glide(100, START, SPEED.scale(.5), 1), GOAL, AIM, FIRE))
            throw new AssertionError("interrupted another maneuver");
        var sink = new Vec(0, -.08, 0);
        if (lap(100, 12, sink, -1, true).repeated(glide(100, START, sink, 1), GOAL, AIM, FIRE)
                || lap(100, 5, SPEED, -1, true).repeated(back, GOAL, AIM, FIRE)
                || lap(100, 12, SPEED, 60, true).repeated(back, GOAL, AIM, FIRE)
                || lap(100, 12, SPEED, -1, false).repeated(back, GOAL, AIM, FIRE)
                || lap(340, 12, SPEED, -1, true).repeated(glide(340, START, SPEED, 1), GOAL, AIM, FIRE))
            throw new AssertionError("unconfirmed loop");

        // Arriving from a side corridor and then turning at the
        // crossing can reproduce the ignition state without repeating a lap.
        var turn = lap(60, 12, SPEED, -1, true);
        var side = new Vec(0, 0, -.6);
        for (int t = 60; t < 100; t++) {
            var p = START.add(side.scale(t - 100));
            turn.observe(glide(t, p, side, 1), t == 99 ? back : glide(t + 1, p.add(side), side, 1), null);
        }
        if (turn.repeated(back, GOAL, AIM, FIRE)) throw new AssertionError("different approach");
    }
}
