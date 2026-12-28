package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;

import static java.lang.Math.*;

import java.util.*;

/**
 * Run the same fixtures against different releases on the class path. Measure realized
 * motion before ignition and during powered approaches independently of the pilot.
 */
public final class IgnitionStudy {
    private record Result(
            String estimate,
            String status,
            int ticks,
            int rockets,
            int separations,
            int work,
            int reversals,
            int turns,
            double pitchTravel) {}

    private static Scenario task(Start start, int x, int z, int dy, int stock) {
        return new Scenario(
                new Box(new Cell(-4000, -64, -4000), new Cell(4000, 319, 4000)),
                start,
                new Gear(400, stock, 0),
                new Target("pad", new Vec(x + .5, 64 + dy, z + .5), .6, 0),
                new Limits(4000, stock, .35, .2),
                2,
                List.of(),
                Map.of(),
                Set.of(),
                Map.of(),
                Set.of());
    }

    private static Result fly(int tier, int x, int z, int dy, int offset, int delay) {
        var start = new Start(Mode.GROUND, new Vec(.5, 64, .5), Vec.ZERO, new Physics.Look(0, 0));
        var task = task(start, x, z, dy, 16);
        var full = new Terrain(task.known());
        full.fill(0, new Box(new Cell(-2, 63, -2), new Cell(2, 63, 2)), new Block(Shape.SOLID, ""));
        full.fill(
                0,
                new Box(new Cell(x - 2, 63 + dy, z - 2), new Cell(x + 2, 63 + dy, z + 2)),
                new Block(Shape.SOLID, "pad"));
        return fly(task, full, tier, offset, delay);
    }

    private static Result fly(Scenario task, Terrain full, int tier, int offset, int delay) {
        var pilot = new Cruise(task, full, tier);
        var real = new Replay(task, full);
        var state = real.initial();
        int fire = -1000, n = 0, risk = 0, cost = 0;
        Vec fired = null, move = null;
        int reversals = 0, turns = 0;
        double pitchTravel = 0;
        var estimate = pilot.estimate().status();
        String status = "NONE";
        while (state.result() == Replay.Result.RUNNING) {
            var d = pilot.decide(false);
            cost += d.work();
            if (d.command() == null) {
                status = d.status();
                break;
            }
            var c = d.command();
            if (c.actions().contains(Action.IGNITE)) {
                fire = state.tick() + 1;
                n++;
                fired = state.position();
            }
            int age = state.tick() + 1 - fire;
            int duration = (tier + 1) * 10 + (offset + (n - 1) * 7) % 12;
            var before = state;
            state =
                    real.frame(
                            real.step(
                                    c.look(),
                                    c.actions(),
                                    age == Plan.ACK,
                                    age == delay ? duration : 0));
            if (before.mode() == Mode.GLIDE && state.mode() == Mode.GLIDE) {
                // An impulse changes the displacement on the next tick.
                var next = state.position().add(before.position().scale(-1));
                if (move != null && before.thrust() && reversed(move, next)) reversals++;
                move = next;
                var a = before.look();
                var b = state.look();
                if (reversed(Physics.prepare(a).sight(), Physics.prepare(b).sight())) turns++;
                if (!state.thrust() && task.target().distance(before.position()) > 45)
                    pitchTravel += abs(a.pitch() - b.pitch());
            }
            // A two-tick separation is a risk indicator, not an observed impact.
            if (age == Plan.DELAY - 1) {
                var m = state.position().add(fired.scale(-1));
                if (abs(m.x()) >= 1.425 || abs(m.z()) >= 1.425 || m.y() >= 1.30 || m.y() <= -1.6)
                    risk++;
            }
            var predicted = pilot.observe(state.velocity());
            if (!state.position().equals(predicted.position())
                    || !state.velocity().equals(predicted.velocity())
                    || state.result() != predicted.result()
                    || state.impact() != null && state.impact().horizontal() >= Physics.MIN_SPEED)
                throw new AssertionError();
            status = state.result().name();
        }
        return new Result(
                estimate, status, state.tick(), n, risk, cost, reversals, turns, pitchTravel);
    }

    private static boolean reversed(Vec a, Vec b) {
        double dot = a.x() * b.x() + a.y() * b.y() + a.z() * b.z();
        return dot
                < cos(toRadians(150)) * hypot(a.horizontal(), a.y()) * hypot(b.horizontal(), b.y());
    }

    private static Result overhang(int radius, int stock) {
        var start = new Start(Mode.GLIDE, new Vec(.5, 94, .5), Vec.ZERO, new Physics.Look(0, 0));
        var task = task(start, 0, 0, 0, stock);
        var full = new Terrain(task.known());
        full.fill(
                0,
                new Box(new Cell(-2, 63, -2), new Cell(2, 63, 2)),
                new Block(Shape.SOLID, "pad"));
        full.fill(
                0,
                new Box(new Cell(-radius, 84, -radius), new Cell(radius, 84, radius)),
                new Block(Shape.SOLID, ""));
        return fly(task, full, 3, 3, 1);
    }

    static void check() {
        // A descending route can retain enough speed to finish on the first
        // rocket. Rebuilding the initial altitude here used to cost another.
        for (int tier = 1; tier <= 3; tier++)
            for (int delay = 1; delay <= 2; delay++)
                for (int offset = 0; offset < 12; offset++) {
                    var route = fly(tier, 0, 480, -48, offset, delay);
                    if (!route.estimate.equals("PREFIX")
                            || !route.status.equals("SUCCESS")
                            || route.rockets != 1
                            || route.separations != 0)
                        throw new AssertionError("downhill cruise " + route);
                }

        // Extra stock must not displace the working glide around one block.
        var glide = overhang(0, 0);
        var stocked = overhang(0, 8);
        if (!glide.status.equals("SUCCESS")
                || !stocked.status.equals("SUCCESS")
                || stocked.rockets != 0
                || stocked.ticks != glide.ticks)
            throw new AssertionError("avoidable ignition " + glide + " " + stocked);
        // A wider overhang exhausts the glide fan. Keep the powered escape.
        var escape = overhang(1, 8);
        if (!escape.status.equals("SUCCESS") || escape.rockets != 1)
            throw new AssertionError("powered escape " + escape);
        // A glide can clear a low roof but leave too little time to brake.
        var low =
                new Start(
                        Mode.GLIDE,
                        new Vec(.5, 74, -12),
                        new Vec(0, -.08, .4),
                        new Physics.Look(0, 0));
        var approach = task(low, 0, 0, 0, 1);
        var map = new Terrain(approach.known());
        map.fill(
                0,
                new Box(new Cell(-2, 63, -2), new Cell(2, 63, 2)),
                new Block(Shape.SOLID, "pad"));
        map.fill(0, new Box(new Cell(-2, 66, -5), new Cell(4, 68, 1)), new Block(Shape.SOLID, ""));
        var recovery = fly(approach, map, 3, 9, 1);
        if (!recovery.status.equals("SUCCESS"))
            throw new AssertionError("low approach " + recovery);
        // The direct descent is blocked. Check a lateral glide all the way
        // to rest before replacing an otherwise usable ignition.
        var side =
                new Start(
                        Mode.GLIDE,
                        new Vec(.5, 72, -.5),
                        new Vec(0, -.15, .4),
                        new Physics.Look(0, 0));
        var entry = task(side, 0, 0, 0, 1);
        var shelf = new Terrain(entry.known());
        shelf.fill(
                0,
                new Box(new Cell(-2, 63, -2), new Cell(2, 63, 2)),
                new Block(Shape.SOLID, "pad"));
        shelf.fill(0, new Box(new Cell(-2, 68, -4), new Cell(2, 69, 0)), new Block(Shape.SOLID, ""));
        var pilot = new Cruise(entry, shelf, 2);
        var preview = pilot.decide(true);
        var state = pilot.frame();
        for (var point : preview.preview()) {
            if (point.tick() == 0) continue;
            var cmd = pilot.decide(false).command();
            if (cmd == null || !cmd.actions().isEmpty() || !cmd.look().equals(point.look()))
                throw new AssertionError("glide preview changed at " + point.tick());
            state = pilot.observe(point.velocity());
            if (!state.position().equals(point.position()))
                throw new AssertionError("glide position at " + point.tick());
        }
        var detour = fly(entry, shelf, 2, 6, 1);
        if (state.tick() == 0 || !detour.status.equals("SUCCESS") || detour.rockets != 0)
            throw new AssertionError("glide connection " + detour);
        // A short descent brings the glider over the target before burnout.
        for (int x : new int[] {-14, 14})
            for (int delay = 1; delay <= 2; delay++)
                for (int offset = 0; offset < 12; offset++) {
                    var r = fly(3, x, 20, -27, offset, delay);
                    if (!r.status.equals("SUCCESS") || r.rockets != 1 || r.reversals != 0)
                        throw new AssertionError(
                                "powered approach " + x + " " + delay + " " + offset + " " + r);
                }
    }

    private static void run(int tier, int x, int z, int dy, int offset) {
        var r = fly(tier, x, z, dy, offset, Plan.DELAY);
        System.out.printf(
                Locale.ROOT,
                "%d,%d,%d,%d,%d,%s,%d,%d,%d,%d%n",
                tier,
                x,
                z,
                dy,
                offset,
                r.status,
                r.ticks,
                r.rockets,
                r.separations,
                r.work);
    }

    private static void motion(long seed) {
        System.out.println(
                "tier,x,z,height,offset,delay,estimate,result,ticks,rockets,separations,work,boost_reversals_150,turns_150,cruise_pitch_travel");
        var random = new SplittableRandom(seed);
        for (int i = 0; i < 120; i++) {
            int distance = i % 4 == 0 ? random.nextInt(120, 501) : random.nextInt(16, 111);
            int dy = random.nextInt(-30, 61);
            double a = i % 6 == 0 ? 0 : toRadians(random.nextInt(360));
            int x = (int) round(sin(a) * distance), z = (int) round(cos(a) * distance);
            int offset = random.nextInt(12);
            for (int tier = 1; tier <= 3; tier++)
                for (int delay = 1; delay <= 2; delay++) {
                    var r = fly(tier, x, z, dy, offset, delay);
                    System.out.printf(
                            Locale.ROOT,
                            "%d,%d,%d,%d,%d,%d,%s,%s,%d,%d,%d,%d,%d,%d,%.2f%n",
                            tier,
                            x,
                            z,
                            dy,
                            offset,
                            delay,
                            r.estimate,
                            r.status,
                            r.ticks,
                            r.rockets,
                            r.separations,
                            r.work,
                            r.reversals,
                            r.turns,
                            r.pitchTravel);
                }
        }
    }

    public static void main(String[] args) {
        if (args.length == 2 && args[0].equals("--motion")) {
            motion(Long.parseLong(args[1]));
            return;
        }
        if (args.length != 0) throw new IllegalArgumentException("IgnitionStudy [--motion SEED]");
        System.out.println("tier,x,z,height,offset,result,ticks,rockets,separations,work");
        for (int t = 1; t <= 3; t++)
            for (int distance : new int[] {640, 2000})
                for (int a : new int[] {0, 23, 45, 126})
                    for (int h : new int[] {-30, 0, 70})
                        for (int offset : new int[] {0, 4, 8, 11})
                            run(
                                    t,
                                    (int) round(sin(toRadians(a)) * distance),
                                    (int) round(cos(toRadians(a)) * distance),
                                    h,
                                    offset);
    }
}
