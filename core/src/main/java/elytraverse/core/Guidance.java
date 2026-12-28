package elytraverse.core;

import static elytraverse.core.GlidePath.*;
import static elytraverse.core.Scenario.*;

import static java.lang.Math.*;

import java.util.*;

/** Branch after an observed missing impulse. Never expose the sampled lifetime to the policy. */
public final class Guidance {
    public static final double NOISE = .01, EPS = .002, CLIMB = 25;
    static final int N = 12;
    final int hi, lo, rockets;
    final Scenario task;
    final Replay root;
    final Terrain map;
    int left, rootSteps;
    int stuck = -1;
    String why = "NO_PATH";

    Guidance(Scenario task, Replay root, int rockets, int level, int budget) {
        this.task = task;
        this.root = root;
        this.map = root.snapshot();
        this.rockets = rockets;
        lo = (level + 1) * 10;
        hi = lo + 11;
        left = budget;
    }

    static final class Stop extends RuntimeException {
        private static final long serialVersionUID = 1;

        Stop(String why) {
            super(why, null, false, false);
        }
    }

    static void check(boolean valid, String why) {
        if (!valid) throw new Stop(why);
    }

    static double dot(Vec a, Vec b) {
        return a.x() * b.x() + a.y() * b.y() + a.z() * b.z();
    }

    static Vec cross(Vec a, Vec b) {
        return new Vec(
                a.y() * b.z() - a.z() * b.y(),
                a.z() * b.x() - a.x() * b.z(),
                a.x() * b.y() - a.y() * b.x());
    }

    public static double dist(Vec x, Vec y) {
        return hypot(Tube.sep(x, y), x.y() - y.y());
    }

    static double vr(Tube x) {
        return hypot(x.s(), x.w());
    }

    static Tube enlarge(Tube a) {
        return new Tube(
                a.p(),
                a.v(),
                sqrt(2) * .06 + Tube.POS,
                .045 + Tube.POS,
                .001 + Tube.VEL,
                .001 + Tube.VEL);
    }

    static double half(double h, double v, int n) {
        double q = .9 * .98f, s = .02 * q / (1 - q);
        return h - n * s + (v + s) * q * (1 - pow(q, n)) / (1 - q) + .5 * s;
    }

    void pay(int n) {
        if (n > left || n < 0) throw new AssertionError();
        left -= n;
    }

    void one() {
        if (left <= 0 || Thread.currentThread().isInterrupted()) throw new Stop("STEP_LIMIT");
        left--;
    }

    static Vec diff(Vec a, Vec b) {
        return a.add(b.scale(-1));
    }

    static Control steer(Physics.Look l) {
        return new Control(1, l, Set.of());
    }

    static double energy(Vec p, Vec v, Vec goal) {
        double q = .9 * .98f, s = .02 * q / (1 - q);
        return p.y() - goal.y() + (v.y() + s) * q / (1 - q);
    }

    record Sensor(Tube off, Tube on) {
        double radius() {
            return .5 * (dist(off.v(), on.v()) - vr(off) - vr(on)) - Tube.VEL;
        }

        boolean expired(Vec v) {
            return dist(v, off.v()) - vr(off) < dist(v, on.v()) - vr(on);
        }
    }

    record End(Tube region, List<Control> path) {}

    record Tail(List<Control> coast, Tube decision, End[] ends) {
        End choose(double height) {
            if (ends.length == 1) return ends[0];
            int k =
                    (int)
                            floor(
                                    .5
                                            * ends.length
                                            * ((height - decision.p().y()) / decision.y() + 1));
            return ends[clamp(k, 0, ends.length - 1)];
        }
    }

    record Point(Tube x, int time) {}

    record Node(List<Control> path, Sensor[] sense, Node[] tails, Tail landing) {}

    record Fan(Point[] outputs, Sensor[] sensors, Tube entry) {}

    Tube step(Tube x, Physics.Look l, boolean on, String reason) {
        one();
        var y = x.next(l, on);
        if (!Arc.clear(map, x, y)) throw new Stop(reason);
        return y;
    }

    // The undisturbed centre remains an exact member. Each new disturbance
    // originates there. Delay its union with older ones until speeds contract.
    Fan split(Point in, List<Control> seq, int start) {
        int first = seq.size() - hi;
        var out = new Point[N];
        var sensors = new Sensor[11];
        Tube x = in.x(), entry = null;
        int time = in.time();
        if (time + seq.size() - start >= task.limits().ticks()) throw new Stop("TIME");
        var pending = new Tube[lo + 1];
        for (int i = start; i < seq.size(); i++) {
            var l = seq.get(i).look();
            int k = i - first;
            if (k >= 0 && k < lo) {
                if (pending[k] != null) x = x.include(pending[k]);
                var fresh = enlarge(new Tube(x.p(), x.v()));
                int to = min(lo, k + 5);
                for (int j = k; j < to; j++)
                    fresh = step(fresh, seq.get(first + j).look(), true, "SHOCK");
                pending[to] = pending[to] == null ? fresh : pending[to].include(fresh);
            }
            if (k == lo) x = x.include(pending[k]);
            if (k == lo) entry = x;
            time++;
            if (k >= lo) {
                Tube early = step(x, l, false, "OFF");
                x = step(x, l, true, "ON");
                var s = sensors[k - lo] = new Sensor(early, x);
                if (!(s.radius() > NOISE)) throw new Stop("SENSE");
                out[k - lo] = new Point(early, time);
            } else x = step(x, l, k >= 0, "PATH");
        }
        out[11] = new Point(x, time);
        return new Fan(out, sensors, entry);
    }

    // Centre the last unimpeded step about half a level sink below the pad.
    double phase(Tube last, Tube current) {
        double q = .9 * .98f,
                s = .02 * q / (1 - q),
                v = current.v().y(),
                y = task.target().center().y();
        double h = current.p().y() - y;
        int n = (int) floor(energy(current.p(), current.v(), task.target().center()) / s + .5);
        if (half(h, v, n) < 0) n--;
        double low = 0, high = 36;
        for (int i = 0; i < 10; i++) {
            one();
            double mid = (low + high) / 2;
            double move = Physics.glide(last.v(), new Physics.Look(0, mid), false).move().y();
            if (half(last.p().y() - y + move, move, n) > 0) low = mid;
            else high = mid;
        }
        return (low + high) / 2;
    }

    List<Control> finish(Tube x, int time) {
        var l = task.limits();
        if (time + 24 >= l.ticks()) throw new Stop("TIME");
        var t =
                new Scenario(
                        task.known(),
                        new Start(Mode.GLIDE, x.p(), x.v(), new Physics.Look(0, 0)),
                        new Gear(task.gear().durability(), 0, 0),
                        task.target(),
                        new Limits(l.ticks() - time, 0, l.horizontal(), l.descent()),
                        task.glideTicks(),
                        List.of(),
                        task.edits(),
                        Set.of(),
                        Map.of(),
                        Set.of());

        var plan = Reachability.close(t, min(1024, left), map);
        pay(plan.cost());
        if (plan.path() == null) throw new Stop("FIT");
        var path = Plan.expand(plan.path());

        int touch = path.size() - task.glideTicks() - 21;
        for (int i = 0; i < touch; i++) {
            var c = path.get(i);
            one();
            var y = x.next(c.look(), false);
            if (!x.clearTo(y, map, t, i == touch - 1))
                throw new Stop(i == touch - 1 ? "TOUCH" : "APPROACH");
            x = y;
        }
        // After contact the next tick trims horizontal motion. Bound cumulative
        // drift inside the slack reserved for the full support by clearTo.
        for (int i = touch; i < path.size(); i++) {
            var c = path.get(i);
            var motion = Physics.glide(Vec.ZERO, c.look(), false).move();
            if (!c.actions().isEmpty() || motion.y() >= 0 || motion.horizontal() * (path.size() - touch) >= Tube.POS)
                throw new Stop("SLIDE");
        }
        return path;
    }

    Tail land(Point in) {
        var commands = new ArrayList<Control>();
        var g = task.target().center();
        Tube x = in.x(), last = null;
        int time = in.time();
        for (; ; ) {
            var p = x.p();
            var v = x.v();
            var offset = diff(g, p);
            double h = energy(p, v, g);
            double speed = v.horizontal();
            if (offset.horizontal() <= 4.8 * speed || h <= 1.8 || offset.horizontal() < .12) break;
            if (++time >= task.limits().ticks()) throw new Stop("TIME");
            double dt = offset.horizontal() / max(.6, speed);
            var l =
                    look(
                            bearing(diff(offset, v.scale(min(9, .7 * dt)))),
                            h > 9.2 + .15 * dt ? 60 : 0);
            last = x;
            commands.add(steer(l));
            x = step(x, l, false, "AIR");
        }

        if (last == null) throw new Stop("SHORT");
        var l = commands.removeLast().look();
        int count = (int) max(1, ceil(last.y() / .059));
        if (count > 8) throw new Stop("SPAN");
        var ends = new End[count];

        for (int i = 0; i < count; i++) {
            var origin = last.p().withY(last.p().y() + last.y() * ((2 * i + 1.) / count - 1));
            var entry =
                    count == 1
                            ? last
                            : new Tube(
                                    origin,
                                    last.v(),
                                    last.x(),
                                    last.y() / count + EPS + Tube.POS,
                                    last.s(),
                                    last.w());
            one();
            var nom = entry.next(l, false);
            var cmd = new Physics.Look(l.yaw(), phase(entry, nom));
            var at = step(entry, cmd, false, "LATE");
            var seq = new ArrayList<Control>();
            seq.add(steer(cmd));
            seq.addAll(finish(at, time));
            ends[i] = new End(entry, seq);
        }
        return new Tail(commands, last, ends);
    }

    record Gate(Vec point, Vec normal) {}

    List<Gate> route(Vec start, Vec goal) {
        // Stop the horizontal guide before the pad. Landing still checks the full 3D sweep.
        var delta = diff(goal, start).withY(0);
        goal = goal.add(delta.scale(-min(.5, 5 / max(1, delta.horizontal()))));
        var result = new ArrayList<Gate>();
        var p = start;
        int index = 0;
        for (int iter = 0; iter < 10; iter++) {
            Vec target = result.size() <= index ? goal : result.get(index).point;
            var ray = diff(target, p).withY(0);
            double r = ray.horizontal();
            if (r < .01) return null;
            var e = ray.scale(1 / r);
            double at = 0;
            boolean clear = true;
            // A 3D sweep at cruise altitude proposes intermediate headings.
            for (; at < r - 2; at += 4) {
                one();
                double span = min(4, r - 2 - at);
                var hit = map.sweep(p.add(e.scale(at)), e.scale(span), Terrain.GLIDING, null);
                if (hit.kind() != Terrain.Kind.CLEAR) {
                    at += hit.fraction() * span;
                    clear = false;
                    break;
                }
            }
            if (clear) {
                if (index == result.size()) break;
                index++;
                p = target;
                continue;
            }
            var center = p.add(e.scale(at));
            e =
                    abs(e.x()) > abs(e.z())
                            ? new Vec(signum(e.x()), 0, 0)
                            : new Vec(0, 0, signum(e.z()));
            var w = new Vec(e.z(), 0, -e.x());
            int gap = 0;
            for (int i = 1; i <= 42 && gap == 0; i++) {
                for (int side : new int[] {1, -1}) {
                    if (channel(center.add(w.scale(i * side)), e)) {
                        gap = i * side;
                        break;
                    }
                }
            }
            if (gap == 0) return null;
            int width = 1;
            while (width < 10 && channel(center.add(w.scale(gap + signum(gap) * width)), e))
                width++;
            Vec mid = center.add(w.scale(gap + .5 * (width - 1) * signum(gap))).add(e.scale(1.5));
            result.add(index, new Gate(mid, e));
        }
        return result;
    }

    boolean channel(Vec p, Vec e) {
        one();
        return map.sweep(p.add(e.scale(-1)), e.scale(6), Terrain.GLIDING, null).kind()
                == Terrain.Kind.CLEAR;
    }

    // Climb during the first burnout window to bank height for the coast.
    double release(int first, int k, double error, double vy) {
        return first < 0 && rockets > 1 && k >= lo - 2
                ? clamp(2 * (error + 4 * vy), -CLIMB, 5.55)
                : 5.55;
    }

    List<Control> generate(Vec p, Vec v, List<Gate> gates, int delay) {
        if (gates == null) return null;
        var seq = new ArrayList<Control>();
        var t = task;
        var g = t.target().center();
        int first = delay + Plan.DELAY;
        int j = 0;
        for (int i = 0; i < first + hi; i++) {
            while (j < gates.size() && dot(diff(gates.get(j).point, p), gates.get(j).normal) <= 0)
                j++;
            boolean target = j == gates.size();
            Vec delta = diff(target ? g : gates.get(j).point, p).withY(0);
            double aim = i < first ? min(6, first - i + 1.5) : 1.65;
            double beta =
                    bearing(
                            diff(
                                    delta,
                                    v.scale(
                                            min(
                                                    aim,
                                                    .75
                                                            * delta.horizontal()
                                                            / max(.1, v.horizontal())))));
            int k = i - first;
            double want = 13 + .114 * max(0, t.target().distance(p) - 1.55 * (lo - k));
            double alpha =
                    clamp((p.y() - g.y() - want + v.y() * 3) * 40 / max(8, lo - k), -46, 5.55);
            if (k >= lo - 6) alpha = release(first, k, p.y() - g.y() - want, v.y());
            if (k >= lo) {
                // Avoid an unobservable burn by steering away from the incoming momentum.
                double gap = IEEEremainder(beta - bearing(v), 2 * PI);
                if (abs(gap) < toRadians(3)) beta = bearing(v) + copySign(toRadians(3), gap);
            }
            var l = look(beta, alpha);
            seq.add(new Control(1, l, i == delay ? Set.of(Action.IGNITE) : Set.of()));
            one();
            var step = Physics.glide(v, l, i >= first);
            p = p.add(step.move());
            v = step.velocity();
        }
        return seq;
    }

    record Candidate(int index, Point in, List<Control> seq, Fan fan) {}

    // Different arrival ticks can share a continuation in a static world.
    // Test against the shortest remaining deadline and contain every entry.
    Node[] join(Point[] inputs, List<Gate> guide, int depth) {
        var children = new Node[inputs.length];
        var list = new ArrayList<Candidate>();
        for (int i = 0; i < inputs.length; i++) {
            var in = inputs[i];
            List<Control> seq = propose(in, guide);
            Fan fan = split(in, seq, 0);
            list.add(new Candidate(i, in, seq, fan));
        }
        list.sort(Comparator.comparingDouble(b -> -task.target().distance(b.fan.entry.p())));
        while (!list.isEmpty()) {
            var seed = list.removeFirst();
            var pack = new ArrayList<Candidate>();
            pack.add(seed);
            var total = seed.fan.outputs.clone();
            for (var it = list.iterator(); it.hasNext(); ) {
                var b = it.next();
                if (b.fan.entry.p().add(seed.fan.entry.p().scale(-1)).horizontal() > 14) continue;

                try {

                    var next = match(b, seed);
                    var box = new Point[N];
                    for (int j = 0; j < N; j++) {
                        var a = total[j];
                        var z = next.fan.outputs[j];
                        Tube t = a.x.include(z.x);
                        if (t.x() > min(.55, task.target().radius() * .78)
                                || t.y() > .165
                                || t.s() > .002
                                || t.w() > .002) throw new Stop("WIDE");
                        box[j] = new Point(t, max(a.time, z.time));
                    }
                    pack.add(next);
                    total = box;
                    it.remove();
                } catch (Stop ex) {
                    if (left <= 0) throw ex;
                }
            }

            var tails = new Node[N];
            try {
                for (int j = 0; j < N; j++) tails[j] = visit(total[j], guide, depth + 2);
                for (var b : pack) children[b.index] = new Node(b.seq, b.fan.sensors, tails, null);

            } catch (Stop ex) {
                if (pack.size() == 1 || left <= 0) throw ex;

                for (var b : pack) children[b.index] = visit(b.in, guide, depth + 1);
            }
        }
        return children;
    }

    Candidate match(Candidate b, Candidate seed) {
        int from = b.seq.size() - hi;
        Tube x = new Tube(b.in.x.p(), b.in.x.v());
        for (int i = 0; i < from; i++) {
            one();
            x = x.next(b.seq.get(i).look(), false);
        }
        int stable = min(lo - 1, 9);
        var l = new Physics.Look[lo];
        for (int i = 0; i < lo; i++)
            l[i] =
                    i < lo - stable
                            ? b.seq.get(i + from).look()
                            : seed.seq.get(i + seed.seq.size() - hi).look();
        if (left < 12 * lo) throw new Stop("LOW");
        Arc a = new Arc(x, l, lo - stable, left);
        try {
            var path = a.fit(x, seed.fan.entry.p(), .002, true);
            var seq = new ArrayList<>(b.seq.subList(0, from));
            for (var u : path) seq.add(steer(u));
            seq.addAll(seed.seq.subList(seed.seq.size() - 11, seed.seq.size()));
            pay(a.work);
            return new Candidate(b.index, b.in, seq, split(b.in, seq, 0));
        } catch (Stop e) {
            if (e.getMessage().equals("LIMIT")) pay(a.work);
            throw e;
        }
    }

    List<Control> propose(Point in, List<Gate> guide) {
        Vec p = in.x().p(), v = in.x().v(), g = task.target().center();
        var seq = new ArrayList<Control>();
        int j = 0;
        int deadline = task.limits().ticks() - in.time() - hi - 24;
        if (deadline < Plan.DELAY) throw new Stop("TIME");
        for (int i = 0; i < deadline; i++) {
            while (j < guide.size()
                    && dot(diff(guide.get(j).point(), p), guide.get(j).normal()) <= 0) j++;
            double d = 0;
            Vec prev = p;
            for (int r = j; r < guide.size(); r++) {
                Vec dest = guide.get(r).point();
                d += diff(dest, prev).horizontal();
                prev = dest;
            }
            double D = task.target().distance(p);
            double want = 13 + .114 * max(0, D - 1.55 * lo);
            double need = g.y() + want - p.y() - v.y() * 3;
            // Predict the handoff by integrating ONE coast. Reserve the first
            // three powered steps for acceleration, and the last six for exit.
            boolean close = d <= 1.52 * (lo - 3);
            boolean high = need <= lo - 9 || v.horizontal() < .4;
            boolean ready = close && high;
            boolean urgent = D <= 1.6 * (hi + 10) || i + ceil(D / 1.6) >= deadline + hi;
            if (i >= Plan.DELAY && (ready || urgent)) break;
            var delta = diff(j == guide.size() ? g : guide.get(j).point(), p).withY(0);
            double aim = min(6, .75 * delta.horizontal() / max(.1, v.horizontal()));
            var l = look(bearing(diff(delta, v.scale(aim))), clamp(-need * 40 / lo, -CLIMB, 5.55));
            one();
            var a = Physics.glide(v, l, false);
            p = p.add(a.move());
            v = a.velocity();
            seq.add(steer(l));
        }
        // These actions are planned before the coast. The request must
        // precede the desired impulse by the ACK and thrust latency.
        int delay = seq.size() - Plan.DELAY;

        seq.set(delay, new Control(1, seq.get(delay).look(), Set.of(Action.IGNITE)));
        seq.addAll(generate(p, v, guide, -Plan.DELAY));
        return seq;
    }

    Node expand(Point from, List<Gate> guide, int depth, List<Control> seq, int start) {
        var next = split(from, seq, start);
        if (depth == rockets - 2) {
            stuck = 0;
            try {
                return new Node(seq, next.sensors, join(next.outputs, guide, depth), null);
            } catch (Stop ex) {
                if (left <= 0) throw ex;
            }
        }
        var children = new Node[N];
        for (int j = 0; j < N; j++) {
            if (depth == 0) stuck = j;
            children[j] = visit(next.outputs[j], guide, depth + 1);
        }
        return new Node(seq, next.sensors, children, null);
    }

    Node visit(Point in, List<Gate> guide, int depth) {
        if (depth == rockets) return new Node(null, null, null, land(in));
        var start = in.x().p();
        for (int trial = 0; trial < 2; trial++) {
            if (trial > 0) guide = route(start, task.target().center());
            if (guide == null) throw new Stop("ROUTE");
            var seq = propose(in, guide);
            try {
                Node node = expand(in, guide, depth, seq, 0);

                return node;
            } catch (Stop ex) {
                if (trial == 1
                        || left == 0
                        || !Set.of("PATH", "SHOCK", "OFF", "ON", "AIR").contains(ex.getMessage()))
                    throw ex;
            }
        }
        throw new AssertionError();
    }

    Node policy;

    Node attempt(boolean scanHeading, double buffer) {
        Double heading = null;
        if (scanHeading) {
            var scan = Launch.scan(task);
            if (left < scan.steps()) throw new Stop("STEP_LIMIT");
            pay(scan.steps());
            var open =
                    scan.sectors().stream()
                            .max(Comparator.comparingDouble(Launch.Sector::halfWidth));
            if (open.isPresent() && open.get().halfWidth() < PI / 8)
                heading = -toDegrees(open.get().center());
            if (heading == null) throw new Stop(why);
        }
        if (left <= 0) throw new Stop("STEP_LIMIT");
        var p = new Departure(task, hi, min(60000, left), heading, buffer).search(root);
        rootSteps += p.steps();
        pay(p.steps());
        if (!p.status().equals("PREFIX")) throw new Stop("ROOT_" + p.status());
        var seq = Plan.expand(p.route());
        int first = seq.size() - hi;
        if (first < 2 || !seq.get(first - 2).actions().contains(Action.IGNITE))
            throw new AssertionError();
        int i = seq.size() - 11 - 6;
        if (i < first) throw new AssertionError();
        var f = p.trace().get(i);
        var guide = route(f.position(), task.target().center());
        if (guide == null) throw new Stop("ROUTE");
        var q = new ArrayList<>(seq.subList(0, i));
        q.addAll(generate(f.position(), f.velocity(), guide, first - i - Plan.DELAY));
        var initial = p.trace().get(first);
        return expand(
                new Point(new Tube(initial.position(), initial.velocity()), first),
                guide,
                0,
                q,
                first);
    }

    String solve() {
        for (int alt = 0; alt < 3; alt++) {
            try {
                stuck = -1;
                policy = attempt(alt == 1, alt == 2 ? .18 : .105);
                return "VERIFIED";
            } catch (Stop ex) {
                why = ex.getMessage();
                if (left == 0 || why.equals("STEP_LIMIT")) return "STEP_LIMIT";
                if (stuck >= 0 || rootSteps >= 60000) break;
            }
        }
        return why;
    }
}
