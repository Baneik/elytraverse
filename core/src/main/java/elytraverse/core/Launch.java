package elytraverse.core;

import elytraverse.core.Physics.Look;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

import static elytraverse.core.Scenario.Action.*;
import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

/** Candidate bearings for powered departures. Only replay can authorize a flight. */
final class Launch {
    private Launch() {}

    // Bearings in radians from +Z toward +X. A sector can straddle zero.
    record Sector(double center, double halfWidth) {}
    record Scan(List<Sector> sectors, int steps, int cells) {
        // Minimize the rotation of the existing grid. Leave it alone if
        // one of its headings already samples an open sector.
        Double deployYaw(Scenario task) {
            Vec p = task.start().position(), g = task.target().center();
            double goal = atan2(g.x() - p.x(), g.z() - p.z());
            Sector widest = null;
            double rotation = 0;
            for (var sector : sectors) {
                double delta = IEEEremainder(sector.center - goal, toRadians(Planner.TURN_STEP));
                if (abs(delta) < sector.halfWidth) return null;
                if (widest == null || sector.halfWidth > widest.halfWidth) {
                    widest = sector;
                    rotation = delta;
                }
            }
            return widest == null ? null : -toDegrees(goal + rotation);
        }
    }

    static Scan scan(Scenario task) {
        task.requireStaticTask();
        var start = task.start();
        if (start.mode() != Scenario.Mode.GROUND || start.velocity().horizontal() != 0
                || task.gear().durability() < 2 || task.gear().rockets() == 0 || task.limits().rockets() == 0) {
            return new Scan(List.of(), 0, 0);
        }
        var terrain = new Terrain(task.known());
        for (var edit : task.edits().getOrDefault(0, List.of())) terrain.fill(0, edit.box(), edit.block());
        Vec origin = start.position();
        var jump = Physics.travel(Vec.ZERO, true, true, start.jumpPower());
        if (terrain.sweep(origin, jump.move(), STANDING, null).kind() != Kind.CLEAR) {
            return new Scan(List.of(), 1, 0);
        }
        // At rest, changing a constant bearing rotates the horizontal
        // profile in the continuous model. Integrate once along +Z.
        var level = Physics.prepare(new Look(0, 0));
        Vec velocity = jump.velocity();
        double y = origin.y() + jump.move().y(), radius = 0;
        var blocked = new ArrayList<Span>();
        int cells = 0;
        for (int i = 0; i < Planner.STRIDE; i++) {
            var step = Physics.glide(velocity, level, i >= Plan.DELAY && i < Plan.DELAY + Plan.BURN,
                    i + 2 <= start.slowFallingTicks());
            Vec move = step.move();
            cells += project(blocked, terrain, origin, y, move.y(), radius, radius + move.z());
            y += move.y();
            radius += move.z();
            velocity = step.velocity();
        }
        return new Scan(gaps(blocked), 1 + Planner.STRIDE, cells);
    }

    // Before the first thrust, a vertical look suppresses lift without adding
    // horizontal speed. Then count observed impulses, not ticks since ignition.
    // All changes of pitch stay in the same vertical plane, so the angular
    // projection below also applies to a pull-up under an overhang.
    record Exit(int delay, int forward, int impulses, int burn, double bearing) {
        // Two lift-free ticks roughly halve the upward speed. Leveling then
        // keeps the feet between one and two blocks above the launch pad
        // across the usual onset window. With a normal jump, six ticks start a low pass
        // with the feet descending at about 0.69 blocks above the floor.
        static final int RISE = 2, DROP = 6, MAX_FORWARD = 8;
        private static final double LOW_PITCH = -toDegrees(asin(.02 / .85));

        // An early server impulse halves the descent speed just before entry.
        // Replace that half on the ignition tick, then fly the level segment.
        private static double preserveDescent(Vec v, boolean slowFalling) {
            double descent = Physics.glide(v, new Look(0, 0), false, slowFalling).move().y();
            return -toDegrees(asin(clamp(.5 * descent / .85, -1, 1)));
        }

        // Rejoin normal steering after the low pass without pulling up.
        // Anchor the bearing at the same height as the route search.
        static Exit lowPass(Corridor guide, Vec start, int impulses, int burn) {
            var origin = start.withY(start.y() + 2.5);
            var lane = guide.aim(origin, Vec.ZERO).add(origin.scale(-1));
            return lane.horizontal() < Physics.MIN_SPEED ? null
                    : new Exit(DROP, impulses, impulses, burn, atan2(lane.x(), lane.z()));
        }

        int fire() {
            return 2 + delay;
        }

        boolean active(Replay.Frame f) {
            return f.requested() == 0
                    || f.requested() == 1 && (f.awaitingThrust() || f.boostLeft() > burn - impulses);
        }

        Exit withBurn(int ticks) {
            return new Exit(delay, forward, impulses, ticks, bearing);
        }

        private double pitch(int tick, int used, Vec velocity, boolean slowFalling) {
            if (tick < fire()) return 90;
            if (delay == DROP && tick == fire()) return preserveDescent(velocity, slowFalling);
            if (used >= forward) return -90;
            return delay == 0 ? 0 : LOW_PITCH;
        }

        Scenario.Control command(Replay.Frame f) {
            int tick = f.tick() + 1;
            int used = f.boostLeft() == 0 ? 0 : burn - f.boostLeft();
            if (tick == 1) return new Scenario.Control(1, GlidePath.look(bearing, 0), Set.of(JUMP));
            var look = GlidePath.look(bearing, pitch(tick, used, f.velocity(), f.slowFallingTicks() > 0));
            if (tick == 2) return new Scenario.Control(1, look, delay == 0 ? Set.of(DEPLOY, IGNITE) : Set.of(DEPLOY));
            return new Scenario.Control(1, look, tick == fire() ? Set.of(IGNITE) : Set.of());
        }

        Exit aim(double angle) {
            return new Exit(delay, forward, impulses, burn, angle);
        }

        record Openings(List<Sector> sectors, int steps, boolean prefixBlocked) {}

        Openings scan(Terrain terrain, Scenario.Start start) {
            Vec origin = start.position();
            var jump = Physics.travel(Vec.ZERO, true, true, start.jumpPower());
            var blocked = new ArrayList<Span>();
            int steps = 1;
            Vec[] positions = new Vec[Plan.DELAY + 1], velocities = new Vec[Plan.DELAY + 1];
            // Y is absolute. Z is the horizontal distance from the jump.
            Arrays.fill(positions, new Vec(0, origin.y() + jump.move().y(), 0));
            Arrays.fill(velocities, jump.velocity());
            // Intersect the openings of both possible onset times. The boost
            // timing becomes observable only after the first impulse.
            for (int used = -delay - Plan.DELAY; used < impulses; used++) {
                for (int lag = Plan.ACK; lag <= Plan.DELAY; lag++) {
                    int tick = fire() + lag + used;
                    if (tick < 2) continue;
                    boolean slow = tick <= start.slowFallingTicks();
                    var aim = new Look(0, pitch(tick, used, velocities[lag], slow));
                    var step = Physics.glide(velocities[lag], aim, used >= 0, slow);
                    steps++;
                    Vec p = positions[lag], q = p.add(step.move());
                    project(blocked, terrain, origin, p.y(), step.move().y(), p.z(), q.z());
                    positions[lag] = q;
                    velocities[lag] = step.velocity();
                }
                // A blocked straight prefix also eliminates every later pull-up.
                // After the bend we can only discard the current profile.
                boolean straight = used == forward - 1;
                if ((straight || used == forward + 2) && gaps(blocked).isEmpty())
                    return new Openings(List.of(), steps, straight);
            }
            var open = new ArrayList<>(gaps(blocked));
            open.sort(Comparator.comparingDouble(Sector::halfWidth).reversed());
            return new Openings(open, steps, false);
        }
    }

    private static int project(List<Span> blocked, Terrain terrain, Vec p, double y, double dy,
                               double r0, double r1) {
        int cells = 0;
        double reach = r1 + HALF_WIDTH;
        for (int x = (int) floor(p.x() - reach); x <= floor(p.x() + reach); x++) {
            for (int z = (int) floor(p.z() - reach); z <= floor(p.z() + reach); z++) {
                // During a pull-up most columns lie strictly inside the swept ring.
                double dx = abs(x + .5 - p.x()), dz = abs(z + .5 - p.z());
                double outerX = dx + .5 + HALF_WIDTH, outerZ = dz + .5 + HALF_WIDTH;
                if (outerX * outerX + outerZ * outerZ < r0 * r0) continue;
                double innerX = max(0, dx - .5 - HALF_WIDTH), innerZ = max(0, dz - .5 - HALF_WIDTH);
                if (innerX * innerX + innerZ * innerZ > r1 * r1) continue;
                for (int j = (int) floor(min(y, y + dy)) - 1; j <= floor(max(y, y + dy) + GLIDING); j++) {
                    cells++;
                    var block = terrain.at(x, j, z);
                    if (block.shape() == Shape.AIR) continue;
                    // Clip the radial sweep to the time the body overlaps this layer.
                    var vertical = Span.inside(y, dy, j - GLIDING, j + block.height());
                    double from = max(0, vertical.start()), to = min(1, vertical.end());
                    if (from > to) continue;
                    shadow(blocked, x - HALF_WIDTH - p.x(), x + 1 + HALF_WIDTH - p.x(),
                            z - HALF_WIDTH - p.z(), z + 1 + HALF_WIDTH - p.z(),
                            r0 + from * (r1 - r0), r0 + to * (r1 - r0));
                }
            }
        }
        return cells;
    }

    // In each quadrant intersect the expanded rectangle with a radial band.
    // A ray (r cos a, r sin a) must meet both coordinate intervals at the same r.
    private static void shadow(List<Span> blocked, double x0, double x1, double z0, double z1, double near, double far) {
        for (int quadrant = 0; quadrant < 4; quadrant++) {
            double x = max(0, x0), z = max(0, z0);
            if (x1 > x && z1 > z && hypot(x, z) <= far && hypot(x1, z1) >= near) {
                double base = quadrant * PI / 2;
                double lo = lower(x, z1, near, far);
                double hi = PI / 2 - lower(z, x1, near, far);
                if (lo <= hi) blocked.add(new Span(base + lo, base + hi));
            }
            // Rotate the local axes a quarter turn.
            double a = x0, b = x1;
            x0 = -z1;
            x1 = -z0;
            z0 = a;
            z1 = b;
        }
    }

    private static double lower(double x, double zMax, double near, double far) {
        double angle = atan2(x, zMax);
        if (x > 0) angle = max(angle, asin(x / far));
        if (zMax < near) angle = max(angle, acos(zMax / near));
        return angle;
    }

    private static List<Sector> gaps(List<Span> blocked) {
        if (blocked.isEmpty()) return List.of(new Sector(0, PI));
        blocked.sort(Comparator.comparingDouble(Span::start));
        var open = new ArrayList<Sector>();
        double end = blocked.getFirst().end();
        for (int i = 1; i <= blocked.size(); i++) {
            double next = i == blocked.size() ? blocked.getFirst().start() + 2 * PI : blocked.get(i).start();
            if (next > end) open.add(new Sector((end + next) / 2, (next - end) / 2));
            if (i < blocked.size()) end = max(end, blocked.get(i).end());
        }
        return List.copyOf(open);
    }
}
