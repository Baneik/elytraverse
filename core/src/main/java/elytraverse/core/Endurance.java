package elytraverse.core;

import static java.lang.Math.*;

import elytraverse.core.Physics.Look;
import elytraverse.core.Scenario.*;

import static elytraverse.core.Scenario.Action.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Free-space guidance. Cruise still has to verify each command against live terrain. */
public final class Endurance {
    static final int SLEW = 5;
    // Shorter dives can lose height on every pull-up. At 90 ticks the
    // settled cycle still gains about three blocks per pass.
    private static final int MIN_DIVE = 90, MAX_DIVE = 260;
    private static final int NEUTRAL = 229;
    private static final int HEADROOM = 124;

    public static final int DEFAULT_FLOOR = 336;
    private static final double APPROACH_RATIO = 4.5;

    public enum Phase { CLIMB, CYCLE, APPROACH }

    private final Target goal;
    private final double floor, roof;
    private Phase phase = Phase.CLIMB;
    private List<Control> arc = List.of();
    private int boundary;

    // Leave the normal controller in charge if the climb and final glide
    // already span the leg. The actual handoff uses the observed height.
    public static boolean useful(Start start, Target goal, int floor) {
        double y = max(floor, goal.center().y()) + HEADROOM;
        double climb = max(0, y - start.position().y());
        return goal.distance(start.position()) > climb
                + APPROACH_RATIO * (max(y, start.position().y()) - goal.center().y());
    }

    Endurance(Scenario task, int floor) {
        goal = task.target();
        this.floor = max(floor, goal.center().y());
        roof = task.known().max().y() + 1.;
    }

    Phase phase() {
        return phase;
    }

    private double bearing(Vec p) {
        return GlidePath.bearing(goal.center().add(p.scale(-1)));
    }

    private static boolean powered(Replay.Frame f) {
        return f.awaitingThrust() || f.boostLeft() > 0 || f.thrust();
    }

    // Only advance the phase on an observed state, never on a speculative
    // thrust branch. The full orbit is a height certificate, not a map check.
    boolean prepare(Replay.Frame f) {
        if (phase == Phase.APPROACH || f.tick() < boundary || f.mode() != Mode.GLIDE
                || powered(f)) return true;
        var p = f.position();
        if (goal.distance(p) <= APPROACH_RATIO * (p.y() - goal.center().y())) {
            phase = Phase.APPROACH;
            return true;
        }
        if (phase == Phase.CLIMB && !atApex(f)) return true;
        var profile = next(f.velocity(), p.y(), GlidePath.look(bearing(p), -20).yaw(), floor, roof, f.slowFallingTicks());
        // Spend another rocket only when there is still room to climb.
        if (profile == null) return phase == Phase.CLIMB && p.y() < floor + HEADROOM
                && floor + HEADROOM < roof;
        arc = Plan.expand(profile.controls());
        boundary = f.tick() + arc.size();
        phase = Phase.CYCLE;
        return true;
    }

    private static boolean atApex(Replay.Frame f) {
        return f.velocity().y() < .2 && f.look().pitch() == -20;
    }

    boolean needsRocket(Replay.Frame f) {
        return phase == Phase.CLIMB && (f.mode() == Mode.AIR
                || f.mode() == Mode.GLIDE && !powered(f) && atApex(f));
    }

    int predictionWork(int tick) {
        return phase == Phase.CYCLE && tick == boundary - arc.size() ? arc.size() : 0;
    }

    static double slew(double pitch, double aim) {
        return pitch + clamp(aim - pitch, -SLEW, SLEW);
    }

    Control command(Replay.Frame f, boolean ignite) {
        if (phase == Phase.CYCLE) {
            // Check the tail with a level-out continuation until the next
            // boundary. The next arc is picked only when actually there.
            return arc.get(min(arc.size() - 1, arc.size() + f.tick() - boundary));
        }
        var direction = bearing(f.position());
        if (f.mode() == Mode.GROUND)
            return new Control(1, GlidePath.look(direction, -50), Set.of(JUMP));
        double aim = ignite || powered(f) ? -50 : -20;
        double pitch = slew(f.look().pitch(), aim);
        Set<Action> actions = f.mode() == Mode.AIR ? (ignite ? Set.of(DEPLOY, IGNITE) : Set.of(DEPLOY))
                : ignite ? Set.of(IGNITE) : Set.of();
        return new Control(1, GlidePath.look(direction, pitch), actions);
    }

    // Low and high are feet offsets from the cycle boundary, not absolute altitudes.
    public record Profile(List<Control> controls, int ticks, Vec offset, Vec end, double low, double high) {}

    private static void phase(List<Control> path, double yaw, int pitch, int ticks) {
        // Transitions count toward the phase. Each cycle begins and ends looking up 20 degrees.
        int from = path.isEmpty() ? -20 : (int) path.getLast().look().pitch();
        while (abs(pitch - from) > SLEW) {
            from += clamp(pitch - from, -SLEW, SLEW);
            path.add(new Control(1, new Look(yaw, from), Set.of()));
            ticks--;
        }
        path.add(new Control(ticks, new Look(yaw, pitch), Set.of()));
    }

    public static List<Control> cycle(double yaw, int dive) {
        if (dive < MIN_DIVE || dive > MAX_DIVE) throw new IllegalArgumentException("dive duration");
        var path = new ArrayList<Control>();
        phase(path, yaw, 40, dive);
        phase(path, yaw, 0, 12);
        phase(path, yaw, -50, 30);
        phase(path, yaw, -20, 50);
        return List.copyOf(path);
    }

    public static Profile predict(List<Control> path, Vec velocity) {
        return predict(path, velocity, 0);
    }

    static Profile predict(List<Control> path, Vec velocity, int slowFallingTicks) {
        int ticks = 0;
        double low = 0, high = 0;
        var offset = Vec.ZERO;
        for (var c : path) {
            if (!c.actions().isEmpty()) throw new IllegalArgumentException("expected coasting");
            var attitude = Physics.prepare(c.look());
            for (int i = 0; i < c.ticks(); i++) {
                var step = Physics.glide(velocity, attitude, false, ticks < slowFallingTicks);
                velocity = step.velocity();
                offset = offset.add(step.move());
                low = min(low, offset.y());
                high = max(high, offset.y());
                ticks++;
            }
        }
        return new Profile(List.copyOf(path), ticks, offset, velocity, low, high);
    }

    // Around the steady orbit an extra dive tick costs about 0.27 blocks per cycle.
    // Correct roughly half the altitude error each time. A safe boundary height
    // alone does not imply clearance at the delayed bottom or peak of the arc.
    public static Profile next(Vec velocity, double feet, double yaw, double floor, double roof) {
        return next(velocity, feet, yaw, floor, roof, 0);
    }

    private static Profile next(Vec velocity, double feet, double yaw, double floor, double roof, int slowFallingTicks) {
        if (!(floor <= feet && feet + Terrain.GLIDING <= roof)) return null;
        int dive = (int) clamp(round(NEUTRAL + 2 * (feet - floor - HEADROOM)), MIN_DIVE, MAX_DIVE);
        var p = predict(cycle(yaw, dive), velocity, slowFallingTicks);
        return feet + p.low >= floor && feet + p.high + Terrain.GLIDING <= roof ? p : null;
    }
}
