package elytraverse.core;

import elytraverse.core.Physics.Look;
import elytraverse.core.Scenario.*;

import java.util.*;

import static elytraverse.core.Guidance.diff;
import static java.lang.Math.*;

/** Backward construction of an alternative guide endpoint for offline action trials. */
record EntryStudy(Vec point, int steps) {
    private static final int TICKS = 20;
    private static final double SPEED = 1.5, SINK = .15;

    static EntryStudy find(Scenario task, Terrain map, int budget) {
        if (budget < 2 * TICKS || task.glideTicks() > min(256, task.limits().ticks()) - TICKS - 21)
            return new EntryStudy(null, 0);
        int settle = task.glideTicks() + 21;

        // With level sight, the vertical motion is independent of yaw. Work
        // back from rest to the braking envelope for one sampled entry speed.
        double[] impulse = new double[TICKS], brake = new double[TICKS + 1];
        double vy = -SINK, height = 0;
        var level = new Look(0, 0);
        for (int i = 0; i < TICKS; i++) {
            var move = Physics.glide(new Vec(0, vy, 0), level, false).move();
            impulse[i] = move.horizontal();
            vy = move.y();
            height -= vy;
        }
        double range = GlidePath.range(new Vec(0, 0, SPEED), impulse, TICKS, brake);
        var goal = task.target().center();
        double bearing = GlidePath.bearing(diff(goal, task.start().position()));
        int[] work = {2 * TICKS};
        for (int degrees : new int[]{0, 30, -30, 60, -60, 90, -90, 135, -135, 180}) {
            if (budget - work[0] < 2 * TICKS + settle) break;
            double angle = bearing + toRadians(degrees);
            var u = new Vec(sin(angle), 0, cos(angle));
            var velocity = u.scale(SPEED).withY(-SINK);
            // Contact halfway through the last descent avoids a boundary tie.
            var point = goal.add(u.scale(-range)).withY(goal.y() + height + vy * .5);
            var path = new ArrayList<Control>();
            if (!GlidePath.single(diff(goal, point), task.target().radius(), velocity,
                    impulse, TICKS, brake, path, n -> {
                        if (n > budget - work[0]) return false;
                        work[0] += n;
                        return true;
                    })) continue;
            if (budget - work[0] < TICKS + settle) break;
            path.add(new Control(settle, new Look(0, -90), Set.of()));

            // This witness only selects the guide. The full search must
            // establish a landing from every actual incoming flight state.
            var start = new Start(Mode.GLIDE, point, velocity, GlidePath.look(angle, 0));
            var limits = new Limits(TICKS + settle, 0, task.limits().horizontal(), task.limits().descent());
            var tail = new Scenario(task.known(), start, new Gear(task.gear().durability(), 0, 0),
                    task.target(), limits, task.glideTicks(), List.of(), Map.of(), Set.of(), Map.of(), Set.of());
            var result = KineticReplay.fixed(tail, map, KineticReplay.Timing.repeat(0, 1, Plan.BURN), Plan.expand(path));
            work[0] += result.ticks();
            if (result.status().equals("SUCCESS")) return new EntryStudy(point, work[0]);
        }
        return new EntryStudy(null, work[0]);
    }
}
