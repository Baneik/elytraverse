package elytraverse.core;

import static elytraverse.core.Replay.Result.*;
import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;

import static java.lang.Math.*;

import java.util.*;

/** Restart and retarget from the same reachable, coasting states. Synthetic outdoor platforms. */
public final class AirStudy {
    private static final Box BOUNDS = new Box(new Cell(-640, -64, -640), new Cell(640, 319, 800));
    private static final Target ORIGINAL = new Target("pad", new Vec(.5, 64, 480.5), .6, 0);

    private static Scenario task(Start start, Target goal, int ticks, int stock) {
        var edits = new ArrayList<Edit>();
        if (start.mode() == Mode.GROUND)
            edits.add(
                    new Edit(
                            new Box(new Cell(-3, 63, -3), new Cell(3, 63, 3)),
                            new Block(Shape.SOLID, "")));
        int x = (int) floor(goal.center().x()),
                z = (int) floor(goal.center().z()),
                y = (int) goal.center().y() - 1;
        edits.add(
                new Edit(
                        new Box(new Cell(x - 2, y, z - 2), new Cell(x + 2, y, z + 2)),
                        new Block(Shape.SOLID, "pad")));
        return new Scenario(
                BOUNDS,
                start,
                new Gear(400, stock, 0),
                goal,
                new Limits(ticks, stock, .35, .2),
                2,
                List.of(),
                Map.of(0, edits),
                Set.of(),
                Map.of(),
                Set.of());
    }

    private record Result(
            String estimate, String status, Replay.Frame end, Map<String, Replay.Frame> samples) {}

    // The environment has the burn schedule. The pilot only sees the observed velocity.
    private static Result fly(Scenario task, int tier, int delay, int offset, int used) {
        var real = new Replay(task);
        var f = real.initial();
        // Construct the independent snapshot exactly as for the real environment.
        var model = new Replay(task);
        model.initial();
        var pilot = new Cruise(task, model.snapshot(), tier);
        var estimate = pilot.estimate().status();
        int fire = -1000;
        var samples = new LinkedHashMap<String, Replay.Frame>();
        while (f.result() == RUNNING) {
            if (task.start().mode() == Mode.GROUND
                    && f.mode() == Mode.GLIDE
                    && !f.awaitingThrust()
                    && f.boostLeft() == 0
                    && !f.thrust()
                    && f.tick() + 1 >= pilot.ignitionHoldUntil()) {
                samples.putIfAbsent("coast", f);
                if (f.velocity().y() < -.08 && ORIGINAL.distance(f.position()) > 80)
                    samples.putIfAbsent("descent", f);
                if (ORIGINAL.distance(f.position()) < 32) samples.putIfAbsent("near", f);
                if (ORIGINAL.distance(f.position()) < 1 && f.position().y() < 69)
                    samples.putIfAbsent("final", f);
            }
            var d = pilot.decide(false);
            if (d.command() == null) return new Result(estimate, d.status(), f, samples);
            var c = d.command();
            if (c.actions().contains(Action.IGNITE)) {
                if (f.awaitingThrust()
                        || f.boostLeft() > 0
                        || f.tick() + 1 < pilot.ignitionHoldUntil())
                    throw new AssertionError("overlapping burn");
                fire = f.tick() + 1;
            }
            int age = f.tick() + 1 - fire;
            int duration = 10 * (tier + 1) + (offset + (used + f.requested() - 1) * 7) % 12;
            f =
                    real.frame(
                            real.step(
                                    c.look(),
                                    c.actions(),
                                    age == Plan.ACK,
                                    age == delay ? duration : 0));
            var expected = pilot.observe(f.velocity());
            if (!f.position().equals(expected.position())
                    || !f.velocity().equals(expected.velocity())
                    || f.requested() != expected.requested()
                    || f.result() != expected.result()) throw new AssertionError("state mismatch");
        }
        return new Result(estimate, f.result().name(), f, samples);
    }

    static void check() {
        run(2, 1, 0, true);
        run(3, 2, 8, true);
        resumeClimb();
    }

    private static void resumeClimb() {
        // Redirect after a 29-tick burn. High horizontal speed delays the
        // next safe request until the first climb has almost run out of room.
        var start = new Start(Mode.GLIDE, new Vec(.5, 158.40531, 39.42162),
                new Vec(0, -.031556, 1.672648), new Physics.Look(0, 0));
        var goal = new Target("pad", new Vec(.5, 245, 142.5), .16, 0);
        var input = task(start, goal, 1600, 5);
        var estimate = new Cruise(input, new Terrain(BOUNDS), 1).estimate();
        if (!estimate.enough() || estimate.rockets() != 2)
            throw new AssertionError("redirect climb " + estimate);
        var shortfall = new Cruise(task(start, goal, 1600, 1), new Terrain(BOUNDS), 1).estimate();
        if (shortfall.enough()) throw new AssertionError("unfunded climb " + shortfall);
        for (int delay = 1; delay <= 2; delay++)
            for (int offset = 0; offset < 12; offset++) {
                var result = fly(input, 1, delay, offset, 1);
                if (result.end.result() != SUCCESS || result.end.requested() != 2)
                    throw new AssertionError("redirect landing " + delay + "/" + offset + " " + result);
            }
    }

    private static void run(int tier, int delay, int offset, boolean regression) {
        var ground = new Start(Mode.GROUND, new Vec(.5, 64, .5), Vec.ZERO, new Physics.Look(0, 0));
        var original = fly(task(ground, ORIGINAL, 1600, 8), tier, delay, offset, 0);
        if (original.end.result() != SUCCESS || original.samples.size() != 4)
            throw new AssertionError("reference " + original.status);
        for (var item : original.samples.entrySet()) {
            var f = item.getValue();
            var p = f.position();
            var start = new Start(Mode.GLIDE, p, f.velocity(), f.look());
            for (int turn : new int[] {0, 90, 180}) {
                var goal =
                        turn == 0
                                ? ORIGINAL
                                : new Target(
                                        "pad",
                                        new Vec(
                                                floor(p.x()) + .5 + (turn == 90 ? 192 : 0),
                                                64,
                                                floor(p.z()) + .5 - (turn == 180 ? 192 : 0)),
                                        .6,
                                        0);
                var input = task(start, goal, 1600 - f.tick(), 8 - f.requested());
                var r = fly(input, tier, delay, offset, f.requested());
                if (regression) {
                    if (!r.estimate.equals("PREFIX") || r.end.result() != SUCCESS)
                        throw new AssertionError(item.getKey() + " " + turn + " " + r);
                    continue;
                }
                System.out.printf(
                        Locale.ROOT,
                        "%d,%d,%d,%s,%d,%d,%.4f,%.4f,%.4f,%.4f,%s,%s,%d,%d%n",
                        tier,
                        delay,
                        offset,
                        item.getKey(),
                        turn,
                        f.tick(),
                        p.y() - 64,
                        p.y() - floor(p.y()),
                        f.velocity().y(),
                        f.velocity().horizontal(),
                        r.estimate,
                        r.status,
                        r.end.tick(),
                        r.end.requested());
            }
        }
    }

    public static void main(String[] args) {
        System.out.println(
                "tier,delay,offset,sample,turn,tick,height,fraction,vy,speed,estimate,status,ticks,requests");
        for (int tier = 1; tier <= 3; tier++)
            for (int delay = 1; delay <= 2; delay++)
                for (int offset = 0; offset < 12; offset++) run(tier, delay, offset, false);
    }
}
