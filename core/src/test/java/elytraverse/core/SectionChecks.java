package elytraverse.core;

import elytraverse.core.Physics.Look;
import elytraverse.core.Scenario.Control;

import java.util.*;

import static elytraverse.core.GlidePath.*;
import static java.lang.Math.*;

/** A hole in the set of target centers for one unpowered glide. See docs/reachability.md. */
public final class SectionChecks {
    private static final double RADIUS = 0.01, LIMIT = 0.003, SINK = 0.14949, SPEED = 0.004;
    private static final double INNER = 0.026, OUTER = 0.034, MID = (INNER + OUTER) / 2;
    private static final int SECTORS = 64;

    private static void check(boolean valid) {
        if (!valid) throw new AssertionError("section bound");
    }

    private static Scenario task(double height, double x, double z) {
        return Scenario.parseTask("""
                flight 1
                known -4 -4 -4 4 8 4
                fill 0 SOLID:pad 0 -1 0
                start GLIDE 0.5 %s 0.5 %s %s 0 0 0
                gear 100 0 0
                target pad %s 0 %s %s 0
                limits 100 0 %s 0.15
                transition 2
                """.formatted(height, SPEED, -SINK, x, z, RADIUS, LIMIT));
    }

    // For any pitch let t be the absolute sine. Complete the square in the
    // lower bound on sink to limit the total lift available before contact.
    private static double excluded() {
        double[] speeds = {SPEED, 0.025, 0.052, 0.086};
        double[] sinks = {SINK, 0.225, 0.299, 0.372};
        check(0.882 * (SINK + 0.02) > SINK);
        double loss = 0;
        for (int i = 0; i < 3; i++) {
            check(Physics.GLIDE_DRAG * speeds[i] + A * 0.1 * (sinks[i] + 0.08) < speeds[i + 1]);
            check(0.98f * (sinks[i] + 0.08) < sinks[i + 1]);
            double k = 0.1255 * speeds[i];
            loss += k * k / (4 * 0.0529) + 0.001 * k;
        }
        check(speeds[1] + speeds[2] + speeds[3] < 0.2);
        check(sinks[1] + 0.15 < 0.38 && SINK - loss > 0.149 && 3 * 0.149 > 0.44);
        for (int i = 0; i < 3; i++) {
            double excess = 0.0529 * 0.04 - 0.1255 * speeds[i] * 0.201;
            check(SINK + pow(0.882, 2 - i) * excess - loss > 0.15001);
        }
        // With no horizontal sight, glide skips both dive and climb. Even
        // two more ticks of damping cannot undo the extra sink.
        check(SINK + 0.882 * 0.882 * (0.98f - 0.882) * 0.169 - loss > 0.15);
        // Successful ticks therefore have a defined heading and t < 0.2.
        check(A * (0.1 * 0.169 * 0.96 - 0.04 * speeds[2] * 0.201) > 0.014);
        check(0.98f * 0.904 * (SINK + 0.0224) < 0.155 && A * 0.1 * (0.155 + 0.0224) < 0.016);
        check(0.014 - (A - B) * SPEED > 0.0108 && (0.014 - LIMIT) / (A - B) > 0.0138);
        double squared = (1 + A) * pow(0.0108, 2) + (1 + 1 / A) * pow(0.0138, 2)
                - pow(B * speeds[1] + 0.016, 2) / A;
        return sqrt(squared) - LIMIT - RADIUS;
    }

    // Aim at no target in particular. Given the first heading, solve the
    // speed triangle and test the resulting path in the nearest sector.
    private static void witness(double[] error, double angle, int sign) {
        Vec initial = new Vec(SPEED, -SINK, 0);
        Look first = look(angle, 0);
        Vec v = Physics.glide(initial, first, false).move();
        Look level = new Look(0, 0);
        Vec second = Physics.glide(new Vec(0, v.y(), 0), level, false).move();
        double needed = Physics.glide(new Vec(0, second.y(), 0), level, false)
                .move().horizontal() / (A - B);
        double turn = turn(A * v.horizontal(), B * v.horizontal() + second.horizontal(), needed);
        Look change = look(bearing(v) + sign * turn, 0);
        Vec next = Physics.glide(v, change, false).move();
        Look brake = look(bearing(next) + PI, 0);
        var path = List.of(new Control(1, first, Set.of()), new Control(1, change, Set.of()),
                new Control(1, brake, Set.of()), new Control(23, new Look(0, -90), Set.of()));
        Vec p = v.add(next);
        int j = floorMod((int) round(bearing(p) * SECTORS / (2 * PI)), SECTORS);
        double x = 0.5 + MID * sin(2 * PI * j / SECTORS), z = 0.5 + MID * cos(2 * PI * j / SECTORS);
        double worst = hypot(p.x() + 0.5 - x, p.z() + 0.5 - z);
        for (double height : new double[]{0.38, 0.44}) {
            var frames = new ArrayList<Replay.Frame>();
            var end = Replay.run(Plan.schedule(task(height, x, z), path), frames::add);
            check(end.result() == Replay.Result.SUCCESS && end.contactTick() == 3);
            check(frames.get(3).impact().horizontal() < Physics.MIN_SPEED);
            check(frames.get(3).position().equals(end.position()));
            worst = max(worst, hypot(end.position().x() - x, end.position().z() - z));
        }
        error[j] = min(error[j], worst);
    }

    // Distance from a sector midpoint to its farthest corner.
    private static double cover(double r) {
        return hypot(r - MID, 2 * sqrt(r * MID) * sin(PI / (2 * SECTORS)));
    }

    public static void main(String... args) {
        double hole = excluded();
        check(hole > 0.002);
        double[] error = new double[SECTORS];
        Arrays.fill(error, Double.POSITIVE_INFINITY);
        for (int i = 0; i < 128; i++) {
            witness(error, 2 * PI * i / 128, 1);
            witness(error, 2 * PI * i / 128, -1);
        }
        double bound = Arrays.stream(error).max().orElseThrow() + max(cover(INNER), cover(OUTER));
        check(bound < RADIUS - 0.002);
        System.out.println("Section checks passed, exclusion bound=" + hole + ", annulus margin=" + (RADIUS - bound));
    }
}
