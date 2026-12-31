package elytraverse.core;

import elytraverse.core.Physics.Look;
import elytraverse.core.Replay.Frame;
import elytraverse.core.Scenario.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static elytraverse.core.GlidePath.*;
import static elytraverse.core.Scenario.Action.*;
import static elytraverse.core.Scenario.Mode.*;
import static java.lang.Math.*;

/** Experimental static-flight certificates. An unsuccessful construction never rules out a task. */
public final class Reachability {
    public enum Status { REACHABLE, UNREACHABLE, UNKNOWN }
    public record Report(Status status, String reason, Plan plan, int steps, int envelopeSteps, int replays) {}

    private static final double[] PITCHES = {0, -7.5, 7.5, -15, 15, -30, 30, -45, 45, -60, 60};
    private static final Look LEVEL = new Look(0, 0);
    private final Scenario task;
    private final int horizon, settling;
    private final double[] impulse, forward;
    private int left = Planner.DEFAULT_STEPS;
    private int envelopeSteps, replays;
    private Replay.Result lastFailure;
    private boolean exhausted;

    private Reachability(Scenario task) {
        this.task = task;
        // First upright tick, then at least twenty more ticks to prove stability.
        settling = min(task.glideTicks(), left) + 21;
        horizon = max(0, min(task.limits().ticks(), left) - settling);
        impulse = new double[horizon];
        forward = new double[horizon + 1];
    }

    private Report report(Status status, String reason, Plan plan) {
        return new Report(status, reason, plan, Planner.DEFAULT_STEPS - left, envelopeSteps, replays);
    }

    public static Report solve(Scenario task, boolean varyPitch) {
        return new Reachability(task).solve(varyPitch);
    }

    private Terrain snapshot;
    private boolean early;
    private final int[] rejected = new int[4];
    private int rejectedCount;
    record Approach(List<Control> path, int cost) {}

    private Reachability(Scenario task, int budget, Terrain terrain, boolean early) {
        this(task);
        snapshot = terrain;
        this.early = early;
        left = budget;
    }

    static Approach close(Scenario task, int budget, Terrain snapshot) {
        return close(task, budget, snapshot, false);
    }

    static Approach close(Scenario task, int budget, Terrain snapshot, boolean early) {
        var solver = new Reachability(task, budget, snapshot, early);
        var start = task.start();
        Plan plan = solver.land(List.of(), 0, start.position(), start.velocity());
        return new Approach(plan == null ? null : plan.controls(), budget - solver.left);
    }

    static Approach smooth(Scenario task, int budget, Terrain terrain) {
        var solver = new Reachability(task, budget, terrain, true);
        var plan = solver.curve();
        return new Approach(plan == null ? null : plan.controls(), budget - solver.left);
    }

    // Slow Falling can leave a level glide below the steering threshold.
    // A fixed downward pitch restores lateral acceleration independently of yaw.
    // Balance the two braking legs, then try a small fan of outward bearings.
    static Approach covered(Scenario task, int budget, Terrain terrain) {
        var solver = new Reachability(task, budget, terrain, true);
        var plan = solver.turnBack();
        return new Approach(plan == null ? null : plan.controls(), budget - solver.left);
    }

    private Plan turnBack() {
        var from = task.start();
        var delta = task.target().center().add(from.position().scale(-1));
        double h = -delta.y(), vy = from.velocity().y();
        double pitch = clamp(20 + h, 32, 42);
        var aim = new Look(0, pitch);
        int n = 0;
        while (h > 0) {
            if (n >= horizon || !charge(1)) return null;
            var move = coast(new Vec(0, vy, 0), aim, n).move();
            vy = move.y();
            h += vy;
            impulse[n++] = move.horizontal();
        }
        if (-vy > task.limits().descent()) return null;
        Bend best = null;
        for (int low = 3, high = n - 3; low <= high; ) {
            if (!reserveEnvelope(n)) return null;
            int split = (low + high) / 2;
            var bend = new Bend(impulse, 0, split, n, forward);
            if (!bend.possible()) return null;
            if (best == null || abs(bend.imbalance()) < abs(best.imbalance())) best = bend;
            if (bend.imbalance() < 0) low = split + 1;
            else high = split - 1;
        }
        if (best == null) return null;
        for (int i = 0; i < 16 && !exhausted; i++) {
            var angles = best.turnBack(delta, i * 5 * PI / 8, task.target().radius() * .9);
            if (angles == null) continue;
            if (Physics.MODEL == Physics.Model.AXIS && !reserveEnvelope(n)) return null;
            var path = new ArrayList<Control>();
            best.append(angles, path);
            path.replaceAll(c -> new Control(c.ticks(), new Look(c.look().yaw(), pitch), Set.of()));
            var plan = verify(path, n);
            if (plan != null) return plan;
        }
        return null;
    }

    private Physics.Step coast(Vec v, Look aim, int elapsed) {
        return Physics.glide(v, aim, false, elapsed < task.start().slowFallingTicks());
    }

    // Nonnegative pitch keeps vertical motion independent of horizontal steering.
    // Reserve enough height to level out before contact and stop changing pitch
    // through the final braking ticks.
    private Plan curve() {
        var from = task.start();
        Vec offset = task.target().center().add(from.position().scale(-1));
        double h = -offset.y(), vy = from.velocity().y(), limit = task.limits().descent();
        // Reserve normal braking height if the effect might expire before touchdown.
        double a = .98f * .9, sink = a * (from.slowFallingTicks() >= horizon ? .0025 : .02) / (1 - a);
        if (limit <= sink) return null;
        double[] pitch = new double[horizon];
        int n = 0;
        double previous = from.look().pitch();
        boolean level = false;
        while (h > 0) {
            if (n >= horizon || !charge(1)) return null;
            // Level descent speed after t ticks is sink + excess * a^t.
            double reserve = 0;
            if (-vy > limit) {
                double excess = -vy - sink;
                int t = (int) ceil(log((limit - sink) / excess) / log(a));
                reserve = t * sink + excess * a * (1 - pow(a, t)) / (1 - a);
            }
            // The last vertical time constant is reserved for level braking.
            level |= h <= reserve + sink / (1 - a);
            double target = toDegrees(atan2(max(0, h - reserve), max(sink, -vy) / (1 - a)));
            previous = level ? 0 : clamp((previous + min(60, target)) / 2, 0, 60);
            Vec move = coast(new Vec(0, vy, 0), new Look(0, previous), n).move();
            pitch[n] = previous;
            impulse[n++] = move.horizontal();
            vy = move.y();
            h += vy;
        }
        if (n < 3 || -vy > limit || !reserveEnvelope(n)) return null;
        double range = GlidePath.range(from.velocity(), impulse, n, forward);
        double radius = task.target().radius();
        if (range <= 0 || range + radius < offset.horizontal()) return null;
        for (int sign : new int[]{1, -1}) {
            var path = new ArrayList<Control>();
            if (GlidePath.curve(offset, radius, from.velocity(), from.look(), pitch, impulse, n,
                    forward, range, sign, path, this::reserveEnvelope)) {
                Plan plan = verify(path, n);
                if (plan != null || exhausted) return plan;
            }
            if (exhausted) return null;
        }
        return null;
    }

    private boolean charge(int cost) {
        if (cost > left) {
            exhausted = true;
            return false;
        }
        left -= cost;
        return true;
    }

    private boolean reserveEnvelope(int ticks) {
        if (!charge(ticks)) return false;
        envelopeSteps += ticks;
        return true;
    }

    // A first-tick landing clips Y only. Even a rocket cannot change the
    // current displacement. Bound every pitch and heading, including vertical sight.
    static String exclusion(Scenario task) {
        task.requireStaticTask();
        if (task.start().mode() != GLIDE) return null;
        long earliest = 22L + task.glideTicks();
        if (task.limits().ticks() < earliest) return "earliest possible completion at tick " + earliest;
        Vec p = task.start().position(), v = Physics.trim(task.start().velocity());
        double s = v.horizontal(), u = -v.y();
        if (u < 0) return null;
        double slack = 1e-6; // Widen outward, including rounding at world-scale coordinates.
        double levelFall = task.start().slowFallingTicks() > 0 ? .0025 : .02;
        double drop = 0.98f * (0.9 * (u + levelFall) - 0.128 * s) - slack;
        double radius = B * s + A * 0.1 * (u + 0.08) + slack;
        Vec center = p.add(v.withY(0).scale(A));
        Vec goal = task.target().center();
        double gap = hypot(center.x() - goal.x(), center.z() - goal.z()) - radius - task.target().radius();
        if (drop <= 0 || gap <= slack) return null;

        // The same supporting block must overlap the body throughout every
        // possible sweep. Merely crossing the target altitude proves nothing.
        var terrain = new Terrain(task.known());
        for (var edit : task.edits().getOrDefault(0, List.of())) terrain.fill(0, edit.box(), edit.block());
        var hit = terrain.sweep(p, new Vec(0, -drop, 0), Terrain.GLIDING, null);
        if (hit.kind() != Terrain.Kind.TOUCH) return null;
        var cell = hit.cell();
        // A tread or pane need not span the voxel used by the proof below.
        if (terrain.at(cell.x(), cell.y(), cell.z()).shape() == Terrain.Shape.PARTIAL) return null;
        if (!overlaps(cell.x(), p.x(), center.x(), radius) || !overlaps(cell.z(), p.z(), center.z(), radius)) {
            return null;
        }
        return "forced contact at " + cell + ", tick 1 endpoint misses by at least " + gap;
    }

    private static boolean overlaps(int block, double start, double end, double radius) {
        return min(start, end - radius) > block - Terrain.HALF_WIDTH
                && max(start, end + radius) < block + 1 + Terrain.HALF_WIDTH;
    }

    private Report solve(boolean varyPitch) {
        String proof = exclusion(task);
        if (proof != null) return report(Status.UNREACHABLE, proof, null);
        var start = task.start();
        var prefix = new ArrayList<Control>();
        var initial = new Replay(task);
        Frame state = initial.initial();
        if (state.result() != Replay.Result.RUNNING) return report(Status.UNKNOWN, "initial " + state.result(), null);
        if (start.mode() == GROUND) {
            charge(1);
            state = initial.frame(initial.step(start.look(), Set.of(JUMP)));
            if (state.result() != Replay.Result.RUNNING) return report(Status.UNKNOWN, "jump " + state.result(), null);
            prefix.add(new Control(1, start.look(), Set.of(JUMP)));
        }
        Vec p = state.position(), v = state.velocity();
        if (start.mode() == GLIDE && task.gear().boostTicks() == 0) {
            Plan direct = land(prefix, 0, p, v);
            if (direct != null) return report(Status.REACHABLE, "direct", direct);
        }
        // Compensate for the decaying component of the original momentum.
        Vec offset = task.target().center().add(p.scale(-1));
        double direction = bearing(offset.add(v.scale(-A / (1 - A))));
        boolean canIgnite = task.gear().boostTicks() == 0 && task.gear().rockets() > 0 && task.limits().rockets() > 0;
        for (int fire = 0; fire <= (canIgnite ? 1 : 0) && !exhausted; fire++) {
            var actions = EnumSet.noneOf(Action.class);
            if (start.mode() != GLIDE) actions.add(DEPLOY);
            if (fire == 1) actions.add(IGNITE);
            for (double pitch : PITCHES) {
                if (exhausted || (!varyPitch && pitch != 0)) break;
                Plan candidate = approach(prefix, initial.fork(), look(direction, pitch), actions);
                if (candidate != null) return report(Status.REACHABLE, "approach pitch " + pitch, candidate);
            }
        }
        String reason = lastFailure == null ? "no construction" : "last replay " + lastFailure;
        return report(Status.UNKNOWN, exhausted ? "work limit" : reason, null);
    }

    private Plan approach(List<Control> prefix, Replay branch, Look look, Set<Action> actions) {
        boolean ignite = actions.contains(IGNITE);
        Plan best = null;
        double margin = -1;
        for (int m = 1; m + prefix.size() + 2 <= horizon && !exhausted; m++) {
            if (!charge(1)) break;
            // Every longer approach has this same prefix. Stop at its first collision.
            var result = branch.step(look, m == 1 ? actions : Set.of(),
                    ignite && m == 1 + Plan.ACK, ignite && m == 1 + Plan.DELAY ? Plan.BURN : 0);
            if (result != Replay.Result.RUNNING || branch.landed()) break;
            Frame state = branch.frame(result);
            if (state.pending() || state.awaitingThrust() || state.boostLeft() > 0) continue;
            prefix.add(new Control(m, look, actions));
            Plan candidate = land(prefix, state.tick(), state.position(), state.velocity());
            prefix.removeLast();
            if (candidate == null) continue;
            // Keep the verified flight even if a longer approach hits terrain
            // or uses up the budget while trying to improve the landing.
            double remaining = candidate.minMargin();
            if (remaining > margin) {
                best = candidate;
                margin = remaining;
            }
            if (margin >= task.target().radius() / 2) break;
        }
        return best;
    }

    private Plan land(List<Control> prefix, int elapsed, Vec p, Vec v) {
        Vec goal = task.target().center();
        if (p.y() <= goal.y()) return null;
        double y = p.y(), vy = v.y(), range = 0, speed = v.horizontal();
        int n = 0;
        // With level sight the zero-horizontal-speed response gives both
        // the vertical update and the additive term of the speed circle.
        while (y > goal.y()) {
            if (elapsed + n >= horizon || !charge(1)) return null;
            Vec move = coast(new Vec(0, vy, 0), LEVEL, elapsed + n).move();
            vy = move.y();
            y += vy;
            impulse[n++] = move.horizontal();
            speed = Physics.GLIDE_DRAG * speed + move.horizontal();
            range += speed;
        }
        Vec offset = goal.add(p.scale(-1));
        double radius = task.target().radius();
        if (n < 2 || -vy > task.limits().descent() || offset.horizontal() > range + radius) return null;
        // Both constructions touch down on the same tick. Try the one
        // targeting the exact center first if there is time for two legs.
        if (n >= 6) {
            Plan centered = fromRest(new ArrayList<>(prefix), elapsed, p, v, n);
            if (centered != null || exhausted || early) return centered;
        }
        var path = new ArrayList<>(prefix);
        if (!single(offset, radius, Physics.trim(v), impulse, n, forward, path, this::reserveEnvelope)) return null;
        return verify(path, elapsed + n);
    }

    private Plan fromRest(List<Control> path, int elapsed, Vec p, Vec v, int n) {
        Vec goal = task.target().center();
        // Choose the speed that can be cancelled by *next* tick's reverse input.
        boolean reverse = false;
        int i = 0;
        while (v.horizontal() >= Physics.MIN_SPEED || impulse[i] < Physics.MIN_SPEED) {
            if (i + 6 >= n || !charge(1)) return null;
            double s = Physics.trim(v).horizontal();
            double x = A * s, r = B * s + impulse[i], target = impulse[i + 1] / (A - B);
            double angle = bearing(v);
            if (reverse || (s > 0 && target < abs(x - r))) {
                angle += PI;
                reverse = false;
            } else if (s > 0 && r > 0 && target <= x + r && target >= Physics.MIN_SPEED) {
                angle += turn(x, r, target);
                reverse = true;
            }
            Look look = look(angle, 0);
            var step = coast(v, look, elapsed + i);
            path.add(new Control(1, look, Set.of()));
            p = p.add(step.move());
            v = step.velocity();
            i++;
        }
        Vec remaining = goal.add(p.scale(-1));
        if (early) return enter(path, remaining, v.y(), i, n);
        if (Physics.MODEL == Physics.Model.AXIS && !reserveEnvelope(n - i)) return null;
        int size = path.size();
        if (!connect(remaining, impulse, i, n, forward, path, this::reserveEnvelope, snapshot != null)) return null;
        var plan = verify(path, elapsed + n);
        if (plan != null || exhausted || Physics.MODEL != Physics.Model.AXIS) return plan;
        // Component clipping breaks rotational symmetry. A neighbouring split
        // can finish at rest when the first rotated construction fails replay.
        return bends(path.subList(0, size), remaining, impulse, i, n, elapsed + n, false, v.y());
    }

    // Once the horizontal speed trims to zero, vertical sight can spend surplus
    // altitude without building horizontal momentum. Leave enough height for
    // level flight to bring the descent rate back inside the landing limit.
    private Plan enter(List<Control> path, Vec delta, double vy, int first, int end) {
        double vertical = vy;
        var down = new Look(0, 90);
        double h = -delta.y();
        int best = 0, count = 0;
        double[] fast = new double[end - first];
        for (int dive = 1; dive + 6 <= fast.length && !exhausted; dive++) {
            if (!charge(1)) return null;
            vy = coast(new Vec(0, vy, 0), down, first + dive - 1).move().y();
            h += vy;
            int n = 0;
            double fall = vy, height = h;
            while (height > 0 && n + dive < fast.length) {
                if (!charge(1)) return null;
                Vec m = coast(new Vec(0, fall, 0), LEVEL, first + dive + n).move();
                fall = m.y();
                height += fall;
                forward[n++] = m.horizontal();
            }
            if (height > 0 || n < 6 || -fall > task.limits().descent()) break;
            best = dive;
            count = n;
            System.arraycopy(forward, 0, fast, 0, n);
        }
        if (best > 0) {
            path.add(new Control(best, down, Set.of()));
            Plan shortPath = bends(path, delta, fast, 0, count, first + best + count, false, 0);
            if (shortPath != null || exhausted) return shortPath;
            path.removeLast();
        }
        return bends(path, delta, impulse, first, end, end, true, vertical);
    }

    // Long arcs can miss a narrow opening. Sample free neighbors of the first
    // obstruction directly above the goal, then turn inward once below it.
    private Plan opening(List<Control> head, Vec delta, double vy, int first, int end) {
        if (!charge(1)) return null;
        Vec goal = task.target().center();
        var hit = snapshot.sweep(goal, new Vec(0, -delta.y(), 0), Terrain.GLIDING, null);
        if (hit.kind() != Terrain.Kind.BLOCKED && hit.kind() != Terrain.Kind.DANGER) return null;
        var cell = hit.cell();
        // With level sight the crossing tick is independent of horizontal steering.
        double y = goal.y() - delta.y();
        int gate = first;
        while (gate < end && y + Terrain.GLIDING > cell.y()) {
            if (!charge(1)) return null;
            vy = coast(new Vec(0, vy, 0), LEVEL, gate).move().y();
            y += vy;
            gate++;
        }
        if (gate - first < 3 || end - gate < 3) return null;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (abs(dx) + abs(dz) != 1) continue;
                if (!charge(1)) return null;
                int x = cell.x() + dx, z = cell.z() + dz;
                if (snapshot.at(x, cell.y(), z).shape() != Terrain.Shape.AIR) continue;
                Vec side = new Vec(x + .5 - goal.x(), 0, z + .5 - goal.z());
                var path = new ArrayList<>(head);
                Vec offset = toward(delta.withY(0).add(side), impulse, first, gate, forward,
                        path, this::reserveEnvelope);
                if (offset == null) return null;
                Vec error = toward(offset.add(side.scale(-1)), impulse, gate, end, forward,
                        path, this::reserveEnvelope);
                if (error == null) return null;
                if (error.horizontal() > task.target().radius()) continue;
                Plan plan = verify(path, end);
                if (plan != null || exhausted) return plan;
            }
        }
        return null;
    }

    private Plan bends(List<Control> head, Vec delta, double[] kicks, int first, int end,
                       int touchdown, boolean allowOffset, double vertical) {
        int mid = (first + end) / 2;
        var variants = new ArrayList<Bend>();
        for (int shift : new int[]{0, -1, 1, -2, 2, -3, 3, -4, 4}) {
            int split = mid + shift;
            if (split - first < 3 || end - split < 3) continue;
            if (!reserveEnvelope(end - first)) return null;
            var bend = new Bend(kicks, first, split, end, forward);
            variants.add(bend);
            Plan center = tryBoth(head, delta, touchdown, bend, null, first, null);
            if (center != null || exhausted) return center;
        }
        if (allowOffset) {
            Plan plan = opening(head, delta, vertical, first, end);
            if (plan != null || exhausted) return plan;
        }
        // Spend the landing tolerance only after a centered route failed replay.
        // Varying the endpoint rotates both legs without another envelope search.
        if (!allowOffset || lastFailure == null) return null;
        Vec stop = task.target().center().add(delta.scale(-1));
        for (var bend : variants) {
            if (!bend.possible()) continue;
            if (!charge(end - first)) return null;
            Vec[] profile = bend.samples(first, stop.y(), vertical, task.start().slowFallingTicks());
            for (int k = 0; k < 32; k++) {
                double a = k * PI / 16;
                Vec offset = new Vec(sin(a), 0, cos(a)).scale(task.target().radius() * .9);
                Plan route = tryBoth(head, delta.add(offset), touchdown, bend, profile, first, stop.withY(0));
                if (route != null || exhausted) return route;
            }
        }
        return null;
    }

    private Plan tryBoth(List<Control> head, Vec delta, int touchdown, Bend bend,
                         Vec[] profile, int first, Vec origin) {
        sides: for (int side = 1; side >= -1; side -= 2) {
            var angles = bend.fit(delta, side);
            if (angles == null) continue;
            // Approximate rotation is a pruning hint only. Replay every survivor
            // with quantized angles, all sweeps and the full settling interval.
            if (profile != null) {
                for (int j = 1; j <= min(rejectedCount, rejected.length); j++) {
                    int t = rejected[(rejectedCount - j) % rejected.length];
                    if (t <= first || t >= touchdown) continue;
                    if (!charge(1)) return null;
                    Vec p = bend.point(profile, t - 1, origin, angles);
                    Vec q = bend.point(profile, t, origin, angles);
                    if (snapshot.motion(p, q.add(p.scale(-1)), Terrain.GLIDING, null).kind()
                            != Terrain.Kind.CLEAR) continue sides;
                }
            }
            if (Physics.MODEL == Physics.Model.AXIS && !reserveEnvelope(bend.ticks())) return null;
            var path = new ArrayList<>(head);
            bend.append(angles, path);
            Plan plan = verify(path, touchdown);
            if (plan != null || exhausted) return plan;
        }
        return null;
    }

    private Plan verify(List<Control> path, int touchdown) {
        // With trimmed horizontal speed, vertical sight avoids adding slide momentum.
        path.add(new Control(settling, new Look(0, -90), Set.of()));
        int duration = touchdown + settling;
        if (duration > left) {
            exhausted = true;
            return null;
        }
        var flight = Plan.schedule(task, path);
        var trace = new ArrayList<Frame>();
        replays++;
        Frame last = snapshot == null ? Replay.run(flight, trace::add) : new Replay(flight, snapshot).execute(trace::add);
        charge(last.tick());
        if (last.result() == Replay.Result.SUCCESS) {
            if ((early || Physics.MODEL == Physics.Model.AXIS)
                    && trace.get(last.contactTick()).impact().horizontal() >= Physics.MIN_SPEED)
                return null;
            return new Plan(flight, List.copyOf(trace));
        }
        if (early) rejected[rejectedCount++ % rejected.length] = last.tick();
        lastFailure = last.result();
        return null;
    }

    public static void main(String... args) {
        try {
            if (args.length != 1) throw new IllegalArgumentException("usage: Reachability FILE.task");
            String input = Files.readString(Path.of(args[0]));
            Report result = solve(Scenario.parseTask(input), true);
            System.err.printf("%s (%s) steps=%d envelopeSteps=%d replays=%d%n",
                    result.status, result.reason, result.steps, result.envelopeSteps, result.replays);
            if (result.plan == null) System.exit(1);
            result.plan.execute();
            System.out.print(input.stripTrailing() + "\n" + result.plan.script());
        } catch (IOException | IllegalArgumentException e) {
            System.err.println("INVALID_INPUT " + e.getMessage());
            System.exit(2);
        }
    }
}
