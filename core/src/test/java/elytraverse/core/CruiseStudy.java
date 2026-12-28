package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;

import static java.lang.Math.*;

import java.util.*;

/** Compare complete, repeatable flights against different planner builds on the class path. */
public final class CruiseStudy {
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block GOAL = new Block(Shape.SOLID, "pad");
    private static final Box BOUNDS = new Box(new Cell(-800, -64, -800), new Cell(800, 319, 800));

    private enum Course {
        RIDGE,
        SLOPE,
        GAP,
        WINDOW,
        LAST,
        CANOPY,
        STEP,
        RESERVE
    }

    private record Trial(Course course, int angle, int extent, int height, int stock, int gap) {
        Trial(Course course, int angle, int extent, int height, int stock) {
            this(course, angle, extent, height, stock, 0);
        }

        Scenario task(double sx, double sz) {
            int distance =
                    switch (course) {
                        case RIDGE, SLOPE, GAP, WINDOW -> 480;
                        case CANOPY -> 192;
                        case STEP -> 42;
                        case RESERVE, LAST -> 160;
                    };
            boolean ground =
                    switch (course) {
                        case RIDGE, SLOPE, GAP, WINDOW, LAST -> true;
                        default -> false;
                    };
            var goal =
                    new Vec(
                            .5 + round(distance * sx),
                            ground && course != Course.LAST ? 92 : 64,
                            .5 + round(distance * sz));
            var start =
                    ground
                            ? new Start(
                                    Mode.GROUND,
                                    new Vec(.5, 64, .5),
                                    Vec.ZERO,
                                    new Physics.Look(0, 0))
                            : new Start(
                                    Mode.GLIDE,
                                    new Vec(.5, course == Course.STEP ? 96 : 88, .5),
                                    new Vec(.62 * sx, -.05, .62 * sz),
                                    new Physics.Look(-angle, 0));
            return new Scenario(
                    BOUNDS,
                    start,
                    new Gear(400, stock, 0),
                    new Target("pad", goal, .6, 0),
                    new Limits(1500, stock, .35, .2),
                    2,
                    List.of(),
                    Map.of(),
                    Set.of(),
                    Map.of(),
                    Set.of());
        }

        Block block(Cell c, Vec g, double sx, double sz) {
            int x = c.x(), y = c.y(), z = c.z();
            if (abs(x + .5 - g.x()) <= 2 && abs(z + .5 - g.z()) <= 2 && y == g.y() - 1) return GOAL;
            if (y == 63 && (course == Course.LAST || abs(x) <= 2 && abs(z) <= 2)) return WALL;
            return obstacle(c, sx, sz);
        }

        Block obstacle(Cell c, double sx, double sz) {
            int x = c.x(), y = c.y(), z = c.z();
            // Voxelize perpendicular to the flight axis, including at oblique headings.
            double d = x * sx + z * sz;
            boolean obstacle =
                    switch (course) {
                        case RIDGE, STEP ->
                                d >= extent
                                        && d < extent + (course == Course.RIDGE ? 22 : 6)
                                        && y <= height;
                        case SLOPE ->
                                d >= extent
                                        && d < extent + 48
                                        && y <= height - .75 * abs(d - extent - 24);
                        case GAP, WINDOW, LAST ->
                                d >= extent && d < extent + 22 && y <= height
                                        || d >= extent - (course == Course.LAST ? 18 : 64)
                                                && d < extent + (course == Course.LAST ? 40 : 80)
                                                && y == height + 1 + gap;
                        case CANOPY, RESERVE -> d < extent && y == height;
                    };
            return obstacle ? WALL : Block.AIR;
        }
    }

    private record Result(
            String estimate,
            String status,
            int ticks,
            int rockets,
            int first,
            int work,
            int peak,
            double clearance) {}

    private static Result fly(Trial trial, int level, int delay, int offset) {
        double sx = sin(toRadians(trial.angle)), sz = cos(toRadians(trial.angle));
        var t = trial.task(sx, sz);
        var terrain = new Terrain(BOUNDS, c -> trial.block(c, t.target().center(), sx, sz));
        // Update only from the actual flight, never from a hypothetical branch.
        class View {
            Vec center = t.start().position();

            Block read(Cell c) {
                if (abs(c.x() - floor(center.x())) > 96 || abs(c.z() - floor(center.z())) > 96)
                    return Block.UNKNOWN;
                return trial.block(c, t.target().center(), sx, sz);
            }
        }
        boolean window = trial.course == Course.WINDOW || trial.course == Course.LAST;
        var view = new View();
        var pilot = new Cruise(t, window ? new Terrain(BOUNDS, view::read) : terrain, level);
        // Exclude the intentional takeoff and landing supports.
        var margin = new Clearance(new Terrain(BOUNDS, c -> trial.obstacle(c, sx, sz)));
        var real = new Replay(t, terrain);
        var f = real.initial();
        String estimate = pilot.estimate().status();
        int fire = -1000, work = 0, peak = 0, first = -1;
        int onset = delay, duration = offset;
        var timing = new SplittableRandom(((long) trial.angle << 32) + trial.extent);
        String status = "";
        while (f.result() == Replay.Result.RUNNING) {
            view.center = f.position();
            var d = pilot.decide(false);
            if (window && f.tick() == 0 && d.targetKnown())
                throw new AssertionError("visible goal");
            work += d.work();
            peak = max(peak, d.work());
            var c = d.command();
            if (c == null) {
                status = d.status();
                break;
            }
            if (c.actions().contains(Action.IGNITE)) {
                if (Cruise.mayLeaveOwner(f.velocity().scale(Plan.DELAY))
                        || f.awaitingThrust()
                        || f.boostLeft() > 0
                        || f.tick() + 1 < pilot.ignitionHoldUntil())
                    throw new AssertionError("invalid ignition");
                fire = f.tick() + 1;
                if (first < 0) first = fire;
                else if (window) {
                    onset = timing.nextInt(1, 3);
                    duration = timing.nextInt(12);
                } else duration = (duration + 7) % 12;
            }
            // Only the environment receives this schedule. In particular, the first impulse
            // is unknown to the pilot at the time of the request.
            int age = f.tick() + 1 - fire;
            int burn = 10 * (level + 1) + duration;
            var previous = f;
            f =
                    real.frame(
                            real.step(
                                    c.look(),
                                    c.actions(),
                                    age == Plan.ACK,
                                    age == onset ? burn : 0));
            if (f.mode() == Mode.GLIDE) margin.move(previous.position(), f.position());
            var r = pilot.observe(f.velocity());
            if (!r.position().equals(f.position())
                    || !r.velocity().equals(f.velocity())
                    || r.result() != f.result()
                    || r.requested() != f.requested()) throw new AssertionError("prediction");
            if (f.impact() != null && f.impact().horizontal() >= Physics.MIN_SPEED)
                throw new AssertionError("residual slide");
        }
        if (status.isEmpty()) status = f.result().name();
        return new Result(
                estimate, status, f.tick(), f.requested(), first, work, peak, margin.gap());
    }

    static void check() {
        // A ground launch with just one rocket must keep enough speed to
        // clear the far lip, including intermediate expiry observations.
        var single = new Trial(Course.LAST, 180, 60, 100, 1, 3);
        for (int delay = 1; delay <= 2; delay++)
            for (int offset = 0; offset < 12; offset++) {
                var r = fly(single, 1, delay, offset);
                if (!r.estimate.equals("PREFIX") || !r.status.equals("SUCCESS")
                        || r.rockets != 1 || r.clearance < .2)
                    throw new AssertionError(single + " " + delay + " " + offset + " " + r);
            }
        var high = new Trial(Course.RIDGE, 171, 340, 170, 8);
        for (int delay = 1; delay <= 2; delay++)
            for (int offset = 0; offset < 12; offset++) {
                var r = fly(high, 1, delay, offset);
                if (!r.status.equals("SUCCESS") || !r.estimate.equals("PREFIX"))
                    throw new AssertionError(high + " " + delay + " " + offset + " " + r);
            }
        for (var trial :
                List.of(
                        new Trial(Course.WINDOW, 288, 151, 180, 8, 13),
                        new Trial(Course.WINDOW, 178, 258, 154, 8, 6),
                        new Trial(Course.WINDOW, 88, 142, 181, 8, 6))) {
            for (int tier = 1; tier <= 3; tier++)
                for (int delay = 1; delay <= 2; delay++) {
                    var r = fly(trial, tier, delay, 6);
                    if (!r.status.equals("SUCCESS") || !r.estimate.equals("PREFIX"))
                        throw new AssertionError(trial + " " + tier + " " + delay + " " + r);
                }
        }
        // A late ceiling collision can consume the departure budget on the
        // climb fan. A blocked glide can require a full reversal before ignition.
        for (int delay = 1; delay <= 2; delay++) {
            var r = fly(new Trial(Course.WINDOW, 1, 75, 134, 8, 10), 3, delay, 2);
            if (!r.status.equals("SUCCESS")) throw new AssertionError("departure budget " + r);
        }
        for (int delay = 1; delay <= 2; delay++) {
            var brake = fly(new Trial(Course.WINDOW, 313, 103, 166, 8, 4), 1, delay, 11);
            if (!brake.status.equals("SUCCESS")) throw new AssertionError("glide brake " + brake);
            var ridge = fly(new Trial(Course.WINDOW, 66, 92, 124, 8, 16), 1, delay, 11);
            if (!ridge.status.equals("SUCCESS") || ridge.clearance < .2)
                throw new AssertionError("ridge clearance " + ridge);
            // During the second burn, level flight clips the floor on early
            // expiry while a steep climb can reach the roof under thrust.
            var gap = fly(new Trial(Course.WINDOW, 20, 104, 153, 8, 13), 2, delay, 7);
            if (!gap.status.equals("SUCCESS") || gap.rockets != 2 || gap.clearance < .2)
                throw new AssertionError("shallow climb during burnout " + gap);
        }
        var ascent = fly(new Trial(Course.WINDOW, 122, 362, 162, 8, 4), 3, 1, 11);
        if (!ascent.status.equals("SUCCESS")) throw new AssertionError("fast ascent " + ascent);
        var turn = fly(new Trial(Course.WINDOW, 235, 84, 156, 8, 8), 1, 1, 11);
        if (!turn.status.equals("SUCCESS")) throw new AssertionError("route budget " + turn);
        var narrow = fly(new Trial(Course.GAP, 128, 237, 197, 8, 5), 2, 2, 10);
        if (narrow.rockets >= 8 || !Set.of("SUCCESS", "ROUTE_SEARCH").contains(narrow.status))
            throw new AssertionError("repeated ignition without progress " + narrow);
        for (int tier = 1; tier <= 3; tier++)
            for (int delay = 1; delay <= 2; delay++) {
                for (var trial :
                        List.of(
                                new Trial(Course.RIDGE, 0, 340, 158, 8),
                                new Trial(Course.CANOPY, 41, 28, 91, 8),
                                new Trial(Course.STEP, 0, 10, 100, 8),
                                new Trial(Course.RESERVE, 0, 28, 91, 0),
                                new Trial(Course.RESERVE, 0, 28, 91, 8))) {
                    var r = fly(trial, tier, delay, 10);
                    if (!r.status.equals("SUCCESS")
                            || !r.estimate.equals("PREFIX")
                            || r.rockets > trial.stock
                            || trial.course == Course.CANOPY && r.first <= 1
                            || trial.course == Course.STEP && r.rockets != 1)
                        throw new AssertionError(trial + " " + tier + " " + delay + " " + r);
                }
            }
    }

    private static void row(Trial t, int level, int delay, int offset) {
        var r = fly(t, level, delay, offset);
        System.out.printf(
                "%s,%d,%d,%d,%d,%d,%d,%d,%s,%s,%d,%d,%d,%d,%d,%d,%s%n",
                t.course,
                t.angle,
                t.extent,
                t.height,
                t.stock,
                level,
                delay,
                offset,
                r.estimate,
                r.status,
                r.ticks,
                r.rockets,
                r.first,
                r.work,
                r.peak,
                t.gap,
                r.clearance);
    }

    private static void relief(SplittableRandom random, String group) {
        for (int i = 0; i < 120; i++) {
            int angle = random.nextInt(360);
            List<Trial> trials;
            if (group.equals("--last")) {
                // One rocket from takeoff through landing. Vary the obstacle
                // independently of both the tier and the sampled burn time.
                trials =
                        List.of(
                                new Trial(
                                        Course.LAST,
                                        angle,
                                        random.nextInt(45, 121),
                                        random.nextInt(80, 128),
                                        1,
                                        random.nextInt(3, 17)));
            } else {
                boolean near = group.equals("--near"), window = !group.equals("--relief");
                int extent = random.nextInt(64, near ? 121 : 401);
                int height = near ? random.nextInt(124, 171) : random.nextInt(130, 211);
                int gap = random.nextInt(window ? 4 : 5, window ? 17 : 37);
                trials =
                        window
                                ? List.of(new Trial(Course.WINDOW, angle, extent, height, 8, gap))
                                : List.of(
                                        new Trial(Course.RIDGE, angle, extent, height, 8),
                                        new Trial(Course.SLOPE, angle, extent, height, 8),
                                        new Trial(Course.GAP, angle, extent, height, 8, gap));
            }
            int offset = random.nextInt(12);
            for (var trial : trials)
                for (int level = 1; level <= 3; level++)
                    for (int delay = 1; delay <= 2; delay++) row(trial, level, delay, offset);
        }
    }

    public static void main(String[] args) {
        boolean grouped = args.length == 2
                && Set.of("--last", "--window", "--near", "--relief").contains(args[0]);
        if (!grouped && args.length > 1)
            throw new IllegalArgumentException(
                    "CruiseStudy [SEED | --relief SEED | --window SEED | --near SEED | --last"
                        + " SEED]");
        var random =
                args.length == 0
                        ? null
                        : new SplittableRandom(Long.parseLong(args[args.length - 1]));
        System.out.println(
                "group,angle,extent,height,stock,tier,delay,offset,estimate,status,ticks,rockets,first,work,peak,gap,clearance");
        if (grouped) {
            relief(random, args[0]);
            return;
        }
        for (int level = 1; level <= 3; level++)
            for (int delay = 1; delay <= 2; delay++)
                for (int offset : new int[] {0, 5, 10})
                    for (int angle : new int[] {0, 41, 117, 249}) {
                        int a = random == null ? angle : random.nextInt(360);
                        int k = random == null ? offset : random.nextInt(12);
                        for (int z : new int[] {180, 260, 340})
                            row(
                                    new Trial(
                                            Course.RIDGE,
                                            a,
                                            z,
                                            random == null ? 158 : random.nextInt(146, 171),
                                            8),
                                    level,
                                    delay,
                                    k);
                        for (int z : new int[] {10, 18, 28}) {
                            int y = random == null ? 91 : random.nextInt(90, 95);
                            row(new Trial(Course.CANOPY, a, z, y, 8), level, delay, k);
                            for (int stock : new int[] {0, 8})
                                row(new Trial(Course.RESERVE, a, z, y, stock), level, delay, k);
                        }
                        for (int z : new int[] {10, 18, 26})
                            row(
                                    new Trial(
                                            Course.STEP,
                                            a,
                                            z,
                                            random == null ? 100 : random.nextInt(98, 104),
                                            8),
                                    level,
                                    delay,
                                    k);
                    }
    }
}
