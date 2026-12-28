package elytraverse.core;

import static elytraverse.core.Endurance.*;
import static elytraverse.core.EnduranceStudy.*;
import static elytraverse.core.Scenario.*;
import static java.lang.Math.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Supplier;

public final class EnduranceChecks {
    private static final Timing FIXED = new Timing(40, 2);

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void steady(int dive, double expectedRise, double expectedRange) {
        var path = cycle(0, dive);
        var v = new Vec(0, -.3, 0);
        for (int i = 0; i < 10; i++) {
            var arc = predict(path, v);
            if (i == 0 && dive == 220) check(arc.offset().y() < -9, "missing entry loss");
            if (i == 9) {
                check(abs(arc.offset().y() - expectedRise) < .001, "cycle rise " + arc);
                check(abs(arc.offset().z() - expectedRange) < .001, "cycle range " + arc);
                check(Guidance.dist(v, arc.end()) < 1e-9, "cycle still spending initial velocity");
            }
            v = arc.end();
        }
    }

    private static void feedback(double yaw) {
        // Both components start below the trim threshold. Exercise quantized
        // headings, then alternately hold and shorten the dive by one tick.
        var start = new Start(Mode.GLIDE, new Vec(0, 445, 0), new Vec(.002, .002, 0), new Physics.Look(yaw, -20));
        var task = new Scenario(
                new Terrain.Box(new Terrain.Cell(-14000, -64, -14000), new Terrain.Cell(14000, 560, 14000)),
                start, new Gear(432, 0, 0), new Target("pad", Vec.ZERO, .16, 0),
                new Limits(8000, 0, .35, .2), 2, List.of(), Map.of(), Set.of(), Map.of(), Set.of());
        var world = new Replay(task);
        var f = world.initial();
        for (int i = 0; i < 24; i++) {
            var arc = next(f.velocity(), f.position().y(), yaw, FLOOR, 561);
            check(arc != null, "unexpected envelope rejection");
            var commands = new ArrayList<>(arc.controls());
            for (int j = 0; j < commands.size(); j++) {
                var c = commands.get(j);
                if (c.look().pitch() == 40) {
                    commands.set(j, new Control(c.ticks() + (i % 2 == 0 ? 1 : -1), c.look(), Set.of()));
                    break;
                }
            }
            var p = predict(commands, f.velocity());
            var expected = f.position().add(p.offset());
            for (var c : commands) {
                check(abs(f.look().pitch() - c.look().pitch()) <= SLEW, "pitch jump");
                for (int j = 0; j < c.ticks(); j++) {
                    f = world.frame(world.step(c.look(), c.actions()));
                    check(f.result() == Replay.Result.RUNNING && f.position().y() >= FLOOR, "lost clearance");
                }
            }
            check(f.velocity().equals(p.end()) && Guidance.dist(f.position(), expected) < 1e-8, "cycle drift");
            if (i >= 8) check(abs(f.position().y() - 460) < 1, "unbounded height error");
        }
    }

    private static void complete(String task, Supplier<Timing> timing) {
        var flight = new EnduranceStudy(Scenario.parseTask(task)).solve(timing);
        var frames = flight.plan().trace();
        var end = frames.getLast();
        check(end.result() == Replay.Result.SUCCESS && end.stable() == 20, "failed to stand");
        check(flight.cycles() > 0 && flight.low() >= FLOOR, "no high cruise");
        check(end.requested() <= 5 && frames.get(flight.entry()).requested() == end.requested(), "reignition");
        for (int i = flight.entry(); i <= flight.exit(); i++) {
            var f = frames.get(i);
            check(!f.thrust() && f.position().y() >= FLOOR, "powered or low cycle");
        }
        var script = Scenario.parse(task + "\n" + flight.plan().script());
        var repeated = Replay.run(script, f -> check(f.equals(frames.get(f.tick())), "serialized trace"));
        check(end.equals(repeated), "missing final frame");
    }

    private static void floors(String input) {
        var task = Scenario.parseTask(input);
        for (double invalid : new double[] {Double.NaN, Double.POSITIVE_INFINITY, -65, 561}) {
            try {
                new EnduranceStudy(task, invalid);
                throw new AssertionError("accepted invalid floor " + invalid);
            } catch (IllegalArgumentException | IllegalStateException expected) {
                check(expected.getMessage().contains("floor"), "wrong rejection");
            }
        }
        double first = Double.NaN;
        for (double floor : new double[] {256, 272.5, 320, FLOOR}) {
            var flight = new EnduranceStudy(task, floor).solve(() -> FIXED);
            var trace = flight.plan().trace();
            double lowest = Double.POSITIVE_INFINITY;
            for (int t = flight.entry(); t <= flight.exit(); t++)
                lowest = min(lowest, trace.get(t).position().y());
            check(lowest >= floor && lowest == flight.low(), "cruise floor breached");
            if (floor == 256) first = lowest;
            check(trace.getLast().result() == Replay.Result.SUCCESS, "approach did not finish");
        }
        check(first < FLOOR, "unchanged cruise altitude");
    }

    private static void reject(String task, String cause) {
        try {
            new EnduranceStudy(Scenario.parseTask(task)).solve(() -> FIXED);
            throw new AssertionError("accepted " + cause);
        } catch (IllegalStateException expected) {
            check(expected.getMessage().contains(cause), "expected " + cause + " got " + expected);
        }
    }

    // The rolling controller sees the same 96-block window as the study.
    // Only the simulator sees the sampled onset and lifetime of each rocket.
    private static void rolling(Scenario t, int floor, String levels, boolean early) {
        var sim = new Replay(t);
        var f = sim.initial();
        var terrain = sim.snapshot();
        var position = new Vec[] {f.position()};
        var view = new Terrain(t.known(), cell -> {
            var p = position[0];
            if (abs(cell.z() - floor(p.z())) > 96 || abs(cell.x() - floor(p.x())) > 96)
                return Terrain.Block.UNKNOWN;
            return terrain.at(cell.x(), cell.y(), cell.z());
        });
        var pilot = new Cruise(t, view, levels, floor);
        check(!pilot.decide(true).targetKnown(), "premature disclosure of remote terrain");
        check(pilot.estimate().enough(), "rejected the open-air route");
        int launch = -100, onset = 0, burn = 0, cycles = 0;
        boolean visible = false;
        while (f.result() == Replay.Result.RUNNING) {
            position[0] = f.position();
            var d = pilot.decide(true);
            check(d.command() != null, d.status() + " at " + f.tick());
            visible |= d.targetKnown();
            var c = d.command();
            if (c.actions().contains(Action.IGNITE)) {
                check(pilot.phase() == Phase.CLIMB, "powered cruise or descent");
                launch = f.tick() + 1;
                check(launch >= pilot.ignitionHoldUntil(), "early reignition");
                onset = 1 + f.requested() % 2;
                burn = (levels.charAt(f.requested()) - '0' + 1) * 10;
                check(d.preview().size() == burn + 20, "short ignition check");
                if (early && f.requested() == 0) burn = 3;
            }
            if (pilot.phase() == Phase.CYCLE) {
                check(f.position().y() >= floor && !f.thrust(), "low or powered arc");
                check(d.preview().size() == 19, "short glide check");
                cycles++;
            }
            if (f.tick() > 0 && t.target().distance(f.position()) > 45)
                check(abs(c.look().pitch() - f.look().pitch()) <= SLEW, "abrupt pitch at " + f.tick());
            int age = f.tick() + 1 - launch;
            f = sim.frame(sim.step(c.look(), c.actions(), age == Plan.ACK, age == onset ? burn : 0));
            var expected = pilot.observe(f.velocity());
            check(f.velocity().equals(expected.velocity()) && f.position().equals(expected.position()),
                    "rolling velocity or position drift");
        }
        check(visible && f.result() == Replay.Result.SUCCESS && f.stable() == 20, "not settled");
        check(cycles > 3000 && pilot.phase() == Phase.APPROACH, "missing high glide");
        check(!early || pilot.ignitionHoldUntil() > 0, "missed premature burnout");
    }

    private static void live(String input) {
        var task = Scenario.parseTask(input);
        check(useful(task.start(), task.target(), 336), "long leg");
        check(!useful(task.start(), new Target("pad", new Vec(0, 64, 480), .6, 0), 336), "short leg");
        rolling(task, 336, "33333333", false);
        rolling(task, 256, "12223333", true);
        var air = Scenario.parseTask(input.replace("GROUND 0.5 64 0.5 0 0 0 0 -50",
                "GLIDE 0.5 460 0.5 0 -0.1 0.3 0 -20").replace("gear 432 8", "gear 432 0"));
        rolling(air, 336, "", false);
        var scarce = Scenario.parseTask(input.replace("gear 432 8", "gear 432 3"));
        var fuel = new Cruise(scarce, new Terrain(scarce.known()), "333", 336).estimate();
        check(fuel.status().equals("ESTIMATE_SPENT"), "underfunded climb accepted");
        var shortLife = Scenario.parseTask(input.replace("limits 8000", "limits 2000"));
        var time = new Cruise(shortLife, new Terrain(shortLife.known()), "33333333", 336).estimate();
        check(time.status().equals("ESTIMATE_TIME"), "underfunded duration accepted");
        // A complete free-space orbit does not override a single unknown or
        // occupied cell. Change the observation after a successful preview.
        var obstruction = new Terrain.Block[] {Terrain.Block.AIR};
        var map = new Terrain(air.known(), c -> c.z() > 96 ? Terrain.Block.UNKNOWN
                : c.z() == 3 ? obstruction[0] : Terrain.Block.AIR);
        var pilot = new Cruise(air, map, "", 336);
        check(pilot.decide(true).command() != null, "missing first preview");
        for (var b : List.of(Terrain.Block.UNKNOWN, new Terrain.Block(Terrain.Shape.SOLID, ""))) {
            obstruction[0] = b;
            var d = pilot.decide(false);
            check(d.command() == null && d.evidence().cell().z() == 3, "stale high-altitude clearance");
        }
        check(CruiseAudit.floor("# cycle-floor 256\n") == 256 && CruiseAudit.floor(input) == null,
                "cycle floor not reproducible");
    }

    public static void main(String... args) throws IOException {
        if (Physics.MODEL == Physics.Model.ROUNDED) {
            steady(220, 2.304, 464.366);
            steady(229, .020, 488.723);
            steady(230, -.247, 491.444);
        } else {
            steady(220, 2.296, 464.379);
            steady(229, .011, 488.736);
            steady(230, -.255, 491.457);
        }
        for (int yaw : new int[] {0, 37, -73, 180}) feedback(yaw);
        var v = new Vec(0, .66745, .31556);
        check(next(v, 360, 0, FLOOR, 561) == null, "accepted insufficient pull-out height");
        var shortArc = next(v, 390, 0, FLOOR, 561);
        check(shortArc != null && shortArc.offset().y() > 0 && 390 + shortArc.low() >= FLOOR,
                "lost short, height-gaining pull-out");
        check(next(v, 460, 0, FLOOR, 465) == null, "accepted overshoot above roof");

        var input = Files.readString(Path.of("testing/scenarios/tasks/endurance.task"));
        live(input);
        complete(input, () -> FIXED);
        floors(input);
        for (int level = 1; level <= 3; level++) complete(input, varied(level, 20280202));
        reject(input.replace("256 560", "256 319"), "UNKNOWN");
        reject(input.replace("gear 432", "gear 100"), "TIME_LIMIT");
        reject(input.replace("gear 432 8", "gear 432 3"), "NO_ROCKETS");
        reject(input.replace("limits 8000 8", "limits 8000 3"), "ROCKET_LIMIT");
        reject(input.replace("SOLID:pad", "UNKNOWN"), "TARGET_UNKNOWN");
        for (var entry : Map.of("UNKNOWN", "UNKNOWN", "SOLID", "BLOCKED", "DANGER", "DANGER").entrySet()) {
            reject(input + "\nfill 0 " + entry.getKey() + " -2 326 2000 2 560 2000", "cruise prefix " + entry.getValue());
        }
        System.out.println("Endurance checks passed");
    }
}
