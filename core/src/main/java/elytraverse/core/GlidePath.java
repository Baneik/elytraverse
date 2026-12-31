package elytraverse.core;

import elytraverse.core.Physics.Look;
import elytraverse.core.Scenario.Control;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.IntPredicate;

import static elytraverse.core.Physics.*;
import static java.lang.Math.*;

/** Plan horizontal motion for a known sequence of unpowered, level glide ticks. */
final class GlidePath {
    static final double A = GLIDE_DRAG * (1 - STEERING), B = GLIDE_DRAG * STEERING;
    private static final double BRAKE = A - B;

    private GlidePath() {}

    // Bearings run from +Z toward +X. Nonpositive yaw makes both lookup
    // indices nonnegative before truncation, preserving their quarter turn.
    static Look look(double bearing, double pitch) {
        return new Look(-toDegrees(bearing - 2 * PI * floor(bearing / (2 * PI))), pitch);
    }

    static double bearing(Vec v) {
        return atan2(v.x(), v.z());
    }

    // Required angle between two vectors of lengths x and y with sum of length r.
    static double turn(double x, double y, double r) {
        return acos(clamp((r * r - x * x - y * y) / (2 * x * y), -1, 1));
    }

    private record Leg(int ticks, int beforeTurn, double turn, double heading,
                       double length, double offset, double drift, double lead, double[] impulse, int from) {
        void append(List<Control> path, double direction) {
            if (MODEL == Model.AXIS) brakeInWorld(path, direction - offset);
            else append(path, direction - offset, 0, 0);
        }

        // Per-axis trim is not rotation invariant. After rotating the leg, replay
        // the acceleration and solve the braking circle in the world frame.
        private void brakeInWorld(List<Control> path, double start) {
            Vec v = Vec.ZERO;
            Look forward = look(start, 0);
            Vec heading = prepare(forward).heading();
            if (beforeTurn > 0) path.add(new Control(beforeTurn, forward, Set.of()));
            for (int i = 0; i < beforeTurn; i++) {
                v = trim(v);
                v = v.scale(A).add(heading.scale(B * v.horizontal() + impulse[from + i]));
            }
            double target = 0;
            for (int i = ticks - 1; i > beforeTurn; i--) target = (target + impulse[from + i]) / BRAKE;
            for (int i = beforeTurn; i < ticks; i++) {
                v = trim(v);
                double speed = v.horizontal(), radius = B * speed + impulse[from + i];
                double angle = bearing(v) + PI;
                if (i == beforeTurn && speed > 0 && radius > 0) {
                    double bend = GlidePath.turn(A * speed, radius, target);
                    double delta = IEEEremainder(start + turn - bearing(v), 2 * PI);
                    angle = bearing(v) + copySign(bend, delta);
                }
                var aim = look(angle, 0);
                path.add(new Control(1, aim, Set.of()));
                v = v.scale(A).add(prepare(aim).heading().scale(radius));
            }
        }

        void append(List<Control> path, double start, int split, double first) {
            if (split > 0) path.add(new Control(split, look(first, 0), Set.of()));
            if (beforeTurn > split) path.add(new Control(beforeTurn - split, look(start, 0), Set.of()));
            path.add(new Control(1, look(start + turn, 0), Set.of()));
            path.add(new Control(ticks - beforeTurn - 1, look(start + heading + PI, 0), Set.of()));
        }
    }

    private static void braking(double[] impulse, int first, int end, double[] brake) {
        brake[end] = 0;
        for (int i = end - 1; i > first; i--) brake[i] = (brake[i + 1] + impulse[i]) / BRAKE;
    }

    // The local +Z axis follows the last approach heading. Before the
    // optional split, steer at 'relative' to that axis. Accumulate the
    // parts of velocity and displacement due to momentum and early steering.
    private static Leg leg(double[] impulse, int first, int end, double[] brake, double vx, double vz,
                           int sign, int split, double relative, Sweep sweep) {
        double px = 0, pz = 0, carry = 1, drift = 0;
        double weight = 0, lead = 0;
        double sin = sin(relative), cos = cos(relative);
        for (int i = first; i < end - 1; i++) {
            double speed = sqrt(vx * vx + vz * vz);
            if (speed < MIN_SPEED) vx = vz = speed = carry = weight = 0;
            double center = A * speed, radius = B * speed + impulse[i], required = brake[i + 1];
            carry *= A;
            boolean prefix = i - first < split;
            weight = A * weight + (prefix ? radius : 0);
            if (sweep != null) {
                double angle = sweep.heading(i);
                sin = sin(angle);
                cos = cos(angle);
            }
            boolean steer = prefix || sweep != null;
            double nextX = A * vx + (steer ? sin * radius : 0);
            double nextZ = A * vz + (steer ? cos * radius : radius);
            if (!prefix && nextX * nextX + nextZ * nextZ >= required * required) {
                if (center == 0 || radius == 0 || required == 0 || required < abs(center - radius)
                        || required > center + radius) {
                    return null;
                }
                double turn = atan2(vx, vz) + sign * turn(center, radius, required);
                double heading = atan2(A * vx + radius * sin(turn), A * vz + radius * cos(turn));
                double tail = 0;
                for (int j = i + 1; j < end; j++) tail += brake[j];
                px += tail * sin(heading);
                pz += tail * cos(heading);
                // For a split, the second arm includes the entire braking
                // displacement. A single heading uses the full drift instead.
                if (split == 0) drift += carry * tail / required;
                return new Leg(end - first, i - first, turn, heading, hypot(px, pz), atan2(px, pz), drift, lead, impulse, first);
            }
            vx = nextX;
            vz = nextZ;
            px += vx;
            pz += vz;
            drift += carry;
            lead += weight;
        }
        return null;
    }

    private static Leg leg(double[] impulse, int first, int end, double[] brake) {
        braking(impulse, first, end, brake);
        return leg(impulse, first, end, brake, 0, 0, 1, 0, 0, null);
    }

    // Estimate the time for a triangular speed profile: forward acceleration
    // q, reverse deceleration about 2q (q + (1 - BRAKE) * speed). Only
    // a duration hint. Use the actual braking envelope for displacement.
    static int legTicks(double distance, double impulse) {
        return max(3, (int) round(sqrt(3 * distance / impulse)));
    }

    // Approach a waypoint in a fixed number of ticks, stopping to cancel
    // horizontal momentum. Return the residual for the next waypoint.
    static Vec toward(Vec offset, double[] impulse, int first, int end, double[] brake,
                      List<Control> path, IntPredicate reserve) {
        while (first < end) {
            int left = end - first;
            int ticks = legTicks(offset.horizontal(), impulse[first]);
            // A leg needs an acceleration, a turn and a braking tick.
            if (left - ticks < 3) ticks = left;
            if (ticks < 3 || !reserve.test(ticks)) return null;
            var leg = leg(impulse, first, first + ticks, brake);
            if (leg == null) return null;
            double a = bearing(offset);
            if (MODEL == Model.AXIS && !reserve.test(ticks)) return null;
            leg.append(path, a);
            offset = offset.add(new Vec(-sin(a), 0, -cos(a)).scale(leg.length));
            first += ticks;
        }
        return offset;
    }

    static double range(Vec v, double[] impulse, int end, double[] brake) {
        braking(impulse, 0, end, brake);
        double range = 0, speed = v.horizontal();
        for (int i = 1; i < end; i++) {
            speed = GLIDE_DRAG * speed + impulse[i - 1];
            range += min(speed, brake[i]);
        }
        return range;
    }

    // Ease into a constant yaw rate from the actual incoming look.
    private record Sweep(double start, double rate, double initialError) {
        double heading(int tick) {
            return start + rate * tick - scalb(initialError, -tick - 1);
        }
    }

    private static Leg arc(Vec v, double[] impulse, int end, double[] brake, int sign, Sweep sweep) {
        return leg(impulse, 0, end, brake, v.x(), v.z(), sign, 0, 0, sweep);
    }

    private static Vec endpoint(Leg leg) {
        return new Vec(sin(leg.offset), 0, cos(leg.offset)).scale(leg.length);
    }

    // Solve the two horizontal endpoint coordinates for initial bearing and
    // heading change. Each trial uses the same exact terminal braking envelope.
    static boolean curve(Vec goal, double tolerance, Vec v, Look look, double[] pitch,
                         double[] impulse, int end, double[] brake, double range, int sign,
                         List<Control> path, IntPredicate reserve) {
        // Seed the sweep from the chord-to-length ratio, then correct
        // both parameters with the derivatives of the simulated endpoint.
        double span = sign * 4 * acos(clamp(goal.horizontal() / range, 0, 1));
        double start = bearing(goal.add(v.scale(-A / (1 - A)))) - span / 2;
        for (int k = 0; k < 7 && reserve.test(end); k++) {
            double gap = IEEEremainder(start + toRadians(look.yaw()), 2 * PI);
            var sweep = new Sweep(start, span / end, gap);
            Leg leg = arc(v, impulse, end, brake, sign, sweep);
            if (leg == null) break;
            Vec point = endpoint(leg), error = goal.add(point.scale(-1));
            if (error.horizontal() <= tolerance / 2) {
                for (int i = 0; i < end; i++) {
                    double yaw = i < leg.beforeTurn ? sweep.heading(i)
                            : i == leg.beforeTurn ? leg.turn : leg.heading + PI;
                    path.add(new Control(1, look(yaw, pitch[i]), Set.of()));
                }
                return true;
            }
            if (!reserve.test(2 * end)) break;
            double e = ANGLE_STEP;
            Leg a = arc(v, impulse, end, brake, sign, new Sweep(start + e, span / end, gap + e));
            Leg b = arc(v, impulse, end, brake, sign, new Sweep(start, (span + e) / end, gap));
            if (a == null || b == null) break;
            Vec u = endpoint(a).add(point.scale(-1)).scale(1 / e);
            Vec w = endpoint(b).add(point.scale(-1)).scale(1 / e);
            double det = u.x() * w.z() - w.x() * u.z();
            if (abs(det) < e * e) break;
            // Limit the Newton step near singular fits where the switch tick changes.
            double du = (error.x() * w.z() - error.z() * w.x()) / det;
            double dw = (u.x() * error.z() - u.z() * error.x()) / det;
            double scale = max(1, max(abs(du), abs(dw) / 2));
            start += du / scale;
            span += dw / scale;
        }
        return false;
    }

    /** Try one continuous leg ending at rest, without stopping first. */
    static boolean single(Vec goal, double tolerance, Vec v, double[] impulse, int end, double[] brake,
                          List<Control> path, IntPredicate reserve) {
        if (!reserve.test(end)) return false;
        double range = range(v, impulse, end, brake);
        if (goal.horizontal() > range + tolerance) return false;
        // A quantized turn can put an already braking glider just beyond
        // the exact zero-speed envelope. Continue the reverse input only
        // within the velocity trim tolerance. Replay still decides.
        double excess = v.horizontal() - (brake[1] + impulse[0]) / BRAKE;
        if (excess >= 0 && excess < MIN_SPEED && v.horizontal() >= MIN_SPEED) {
            double distance = range + excess * BRAKE * (1 - pow(BRAKE, end)) / (1 - BRAKE);
            if (goal.add(v.scale(-distance / v.horizontal())).horizontal() > tolerance) return false;
            path.add(new Control(end, look(bearing(v) + PI, 0), Set.of()));
            return true;
        }
        // Half the radius is a preference. Keep a usable one-heading fit if
        // refining the approach cannot improve it.
        double preferred = tolerance / 2;
        Fit best = fit(goal, preferred, v, impulse, end, brake, reserve, 0, bearing(goal));
        if (best == null) return false;
        if (best.error > preferred && best.leg.beforeTurn >= 2) {
            int split = best.leg.beforeTurn / 2;
            Fit two = fit(goal, preferred, v, impulse, end, brake, reserve, split, best.beta);
            if (two != null && two.error < best.error) best = two;
        }
        if (best.error > tolerance) return false;
        best.leg.append(path, best.beta, best.split, best.alpha);
        return true;
    }

    private record Fit(Leg leg, int split, double alpha, double beta, double error) {}

    // Try both switch directions and, for a split approach, both mirror
    // images of the displacement triangle. Keep the best actual prediction.
    private static Fit fit(Vec goal, double preferred, Vec v, double[] impulse, int end, double[] brake,
                           IntPredicate reserve, int split, double start) {
        Fit best = null;
        for (int sign : new int[]{1, -1}) {
            for (int side : new int[]{1, -1}) {
                double alpha = start, beta = start;
                for (int j = 0; j < 10; j++) {
                    if (!reserve.test(end)) return best;
                    double sin = sin(beta), cos = cos(beta);
                    Leg leg = leg(impulse, 0, end, brake, v.x() * cos - v.z() * sin, v.x() * sin + v.z() * cos,
                            sign, split, alpha - beta, null);
                    if (leg == null) break;
                    double px = leg.length * sin(beta + leg.offset), pz = leg.length * cos(beta + leg.offset);
                    double error = hypot(goal.x() - px, goal.z() - pz);
                    if (best == null || error < best.error) best = new Fit(leg, split, alpha, beta, error);
                    if (error <= preferred && error < ANGLE_STEP * leg.length) break;

                    // Remove the drift from both points. Rotate the first
                    // contribution and the remaining displacement to close the
                    // triangle, then recompute speeds, lengths and switch tick.
                    double x = leg.drift * v.x(), z = leg.drift * v.z();
                    double gx = goal.x() - x, gz = goal.z() - z;
                    double bx = px - x - leg.lead * sin(alpha), bz = pz - z - leg.lead * cos(alpha);
                    double first = alpha;
                    if (split > 0) {
                        double r = hypot(gx, gz);
                        if (r == 0 || leg.lead == 0) break;
                        first = atan2(gx, gz) + side * (PI - turn(leg.lead, r, hypot(bx, bz)));
                        gx -= leg.lead * sin(first);
                        gz -= leg.lead * cos(first);
                    }
                    double delta = atan2(gx, gz) - atan2(bx, bz);
                    if (abs(IEEEremainder(delta, 2 * PI)) < ANGLE_STEP
                            && abs(IEEEremainder(first - alpha, 2 * PI)) < ANGLE_STEP) break;
                    alpha = first;
                    beta += delta;
                }
                if (best != null && best.error <= preferred) return best;
                if (split == 0) break;
            }
            if (split == 0 && v.horizontal() == 0) break;
        }
        return best;
    }

    // Orient two displacements to sum to the requested vector.
    private static boolean pair(Leg one, Leg two, double r, double angle, List<Control> path) {
        var angles = orient(one, two, r, angle, 1);
        if (angles == null) return false;
        one.append(path, angles.first);
        two.append(path, angles.second);
        return true;
    }

    record Angles(double first, double second) {}

    private static Angles orient(Leg one, Leg two, double r, double angle, int side) {
        if (one == null || two == null) return null;
        double x = one.length, y = two.length;
        if (r < abs(x - y) || r > x + y || x == 0 || y == 0) return null;
        double bend = side * turn(x, y, r);
        double start = angle - atan2(y * sin(bend), x + y * cos(bend));
        return new Angles(start, start + bend);
    }

    // The same two scalar envelopes serve every endpoint and both bends.
    static final class Bend {
        private final Leg one, two;
        private final int split;

        Bend(double[] impulse, int first, int split, int end, double[] scratch) {
            this.split = split;
            one = leg(impulse, first, split, scratch);
            two = leg(impulse, split, end, scratch);
        }

        int ticks() { return one.ticks + two.ticks; }

        boolean possible() { return one != null && two != null; }

        // At a covered pad, first choose the outward direction, then turn back
        // toward the center. The endpoint can use the verified landing radius.
        double imbalance() { return one.length - two.length; }

        Angles turnBack(Vec goal, double outward, double tolerance) {
            double x = goal.x() - sin(outward) * one.length;
            double z = goal.z() - cos(outward) * one.length;
            if (abs(hypot(x, z) - two.length) > tolerance) return null;
            return new Angles(outward, atan2(x, z));
        }

        Angles fit(Vec offset, int side) {
            return orient(one, two, offset.horizontal(), bearing(offset), side);
        }

        void append(Angles angles, List<Control> path) {
            one.append(path, angles.first);
            two.append(path, angles.second);
        }

        // At rest the heading is free. Tabulate both legs once along +Z, then
        // rotate their samples to cheaply probe previous collision times.
        Vec[] samples(int first, double y, double vy, int slowFallingTicks) {
            var path = new ArrayList<Control>();
            one.append(path, 0);
            two.append(path, 0);
            var points = new Vec[split + two.ticks + 1];
            Vec v = new Vec(0, vy, 0);
            points[first] = new Vec(0, y, 0);
            int i = first;
            for (var c : path) {
                var aim = prepare(c.look());
                for (int t = 0; t < c.ticks(); t++) {
                    if (i == split) v = new Vec(0, v.y(), 0);
                    v = glide(v, aim, false, i < slowFallingTicks).move();
                    points[i + 1] = points[i].add(v);
                    i++;
                }
            }
            return points;
        }

        Vec point(Vec[] points, int tick, Vec origin, Angles angles) {
            boolean second = tick > split;
            double a = second ? angles.second : angles.first;
            Vec p = points[tick];
            if (second) {
                origin = point(points, split, origin, angles);
                p = p.add(points[split].scale(-1));
            }
            return origin.add(new Vec(p.x() * cos(a) + p.z() * sin(a), p.y(),
                    p.z() * cos(a) - p.x() * sin(a)));
        }
    }

    /** Concatenate two rest-to-rest legs or close the central gap with three. */
    static boolean connect(Vec goal, double[] impulse, int first, int end, double[] forward,
                           List<Control> path, IntPredicate reserve) {
        return connect(goal, impulse, first, end, forward, path, reserve, false);
    }

    static boolean connect(Vec goal, double[] impulse, int first, int end, double[] forward,
                           List<Control> path, IntPredicate reserve, boolean balanced) {
        double r = goal.horizontal(), angle = bearing(goal);
        // Bound the total length of a rest-to-rest path before testing splits.
        if (!reserve.test(end - first)) return false;
        forward[first] = 0;
        for (int i = first; i < end; i++) forward[i + 1] = GLIDE_DRAG * forward[i] + impulse[i];
        double range = 0, speed = 0;
        for (int i = end - 1; i > first; i--) {
            speed = min(forward[i], (speed + impulse[i]) / BRAKE);
            range += speed;
        }
        if (r > range) return false;
        // A balanced split leaves more steering margin on both legs under observation error.
        int mid = (first + end) / 2;
        for (int k = end - (balanced ? 2 : 3); k >= first + 3; k--) {
            if (balanced && k == mid) continue;
            int i = k == end - 2 ? mid : k;
            if (!reserve.test(end - first)) return false;
            if (pair(leg(impulse, first, i, forward), leg(impulse, i, end, forward), r, angle, path)) return true;
        }
        if (end - first < 9 || !reserve.test(end - first)) return false;
        int i = first + (end - first) / 3, j = i + (end - i) / 2;
        Leg one = leg(impulse, first, i, forward), two = leg(impulse, i, j, forward);
        Leg three = leg(impulse, j, end, forward);
        if (one == null || two == null || three == null) return false;
        double lo = max(abs(one.length - two.length), abs(r - three.length));
        double hi = min(one.length + two.length, r + three.length);
        if (lo > hi || hi == 0 || three.length == 0) return false;
        double h = (lo + hi) / 2;
        double bend = turn(h, three.length, r);
        double start = angle - atan2(three.length * sin(bend), h + three.length * cos(bend));
        if (!pair(one, two, h, start, path)) return false;
        three.append(path, start + bend);
        return true;
    }
}
