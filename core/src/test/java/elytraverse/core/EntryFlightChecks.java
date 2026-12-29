package elytraverse.core;

import elytraverse.core.Scenario.Control;
import elytraverse.core.Terrain.Block;
import elytraverse.core.Terrain.Shape;

import java.util.ArrayList;
import java.util.List;

import static elytraverse.core.KineticReplay.*;

final class EntryFlightChecks {
    private static final KineticChecks.Gate GATE = new KineticChecks.Gate(52, 8);
    private static final int BUDGET = 6000;

    private static void require(boolean passed, String message) {
        if (!passed) throw new AssertionError(message);
    }

    private static EntryFlight.Build build(List<List<Control>> paths, int budget) {
        return EntryFlight.compile(GATE.task(), GATE.map(Block.AIR), paths, budget);
    }

    // Every run starts on the ground. Only post-move observations can select
    // a different command, including the final possible removal impulse.
    private static void fly(List<List<Control>> paths, int i) {
        var flight = build(paths, BUDGET).flight();
        var map = GATE.map(Block.AIR);
        var commands = paths.get(i).iterator();
        var result = execute(GATE.task(), map, Timing.single(i, paths.size()), () -> {
            var check = flight.check(map, 18, true);
            require(check.accepted() && check.preview().size() >= 2, "lost entry");
            var c = flight.next();
            require(commands.hasNext() && commands.next().equals(c), "wrong entry command");
            return c;
        }, (p, v) -> require(flight.observe(p, v), "wrong entry observation"));
        require(result.status().equals("SUCCESS") && result.rockets() == 1 && !commands.hasNext(),
                "unconfirmed landing " + result);
    }

    // The ordinary corridor launch cannot pass both offset gates. A successful
    // flight must actually adopt the entry policy and return to ordinary
    // settlement when the client starts applying standing gravity.
    private static void throughCruise() {
        var task = CavernStudy.task(new CavernStudy.Pair(new Vec(.5, 64, .5), new Vec(.5, 42, 82.5)));
        var pad = new Block(Shape.SOLID, "pad");
        var wall = new Block(Shape.SOLID, "");
        var map = new Terrain(task.known(), cell -> {
            int x = cell.x(), y = cell.y(), z = cell.z();
            if (y == 41 && Math.abs(x) <= 1 && Math.abs(z - 82) <= 1) return pad;
            if (Math.abs(x) > 20 || z < -6 || z > 94 || y < (z < 14 ? 64 : 42) || y >= 79) return wall;
            if (z >= 14 && z < 17 && (Math.abs(x - 2) > 1 || y < 69 || y >= 78)) return wall;
            if (z >= 28 && z < 31 && (Math.abs(x - 6) > 1 || y < 65 || y >= 74)) return wall;
            return Block.AIR;
        });
        var pilot = new Cruise(task, map, 1);
        var result = execute(task, map, Timing.repeat(1, 2, 32), () -> pilot.decideLive(false, false).command(),
                (p, v) -> {
                    var f = pilot.frame();
                    if (f.contactTick() >= 0 && f.tick() == f.contactTick() + 2)
                        v = v.withY(-.0784000015258789);
                    var next = pilot.observeLive(v);
                    if (next.thrust() && !f.thrust())
                        require(next.boostLeft() == EntrySearch.LONGEST - 1, "entry not selected");
                });
        require(result.status().equals("SUCCESS") && result.rockets() == 1, "entry not flown " + result);
    }

    static void check() {
        throughCruise();
        var search = EntrySearch.solve(GATE.task(), GATE.map(Block.AIR), 85000);
        var paths = search.paths();
        var full = build(paths, BUDGET);
        require(paths.size() == 26 && full.flight() != null, "missing timing proof");
        for (int i = 0; i < paths.size(); i++) fly(paths, i);
        var shortfall = build(paths, full.steps() - 1);
        require(shortfall.flight() == null && shortfall.steps() < full.steps(), "partial budget");
        require(build(paths.subList(1, paths.size()), BUDGET).flight() == null, "missing duration");

        var malformed = new ArrayList<>(paths);
        var last = paths.getLast();
        malformed.set(paths.size() - 1, last.subList(0, last.size() - 1));
        require(build(malformed, BUDGET).flight() == null, "truncated final branch");
        var premature = new ArrayList<>(last);
        premature.set(2, last.getFirst());
        malformed.set(paths.size() - 1, premature);
        require(build(malformed, BUDGET).flight() == null, "diverged before delay observation");

        for (var block : List.of(Block.UNKNOWN, new Block(Shape.SOLID, ""))) {
            var flight = build(paths, BUDGET).flight();
            var jump = flight.usual().frame();
            require(flight.observe(jump, jump.velocity()), "missing jump");
            var before = flight.next();
            require(flight.check(GATE.map(Block.AIR), 44, false).accepted() && before.equals(flight.next()),
                    "preview consumed a command");
            require(!flight.check(GATE.map(block), 44, false).accepted()
                    && flight.next() == null && !flight.check(GATE.map(Block.AIR), 44, false).accepted(),
                    "entry survived gate closure");
        }

        // The live controller may have adopted an out-of-table successor.
        // Equal coordinates alone cannot establish the same timing state.
        var detached = build(paths, BUDGET).flight();
        var replacement = detached.usual().world().frame(Replay.Result.RUNNING);
        require(!detached.observe(replacement, replacement.velocity()) && detached.next() == null,
                "resumed an unverified successor");

        // A sample between the two ignition responses must not silently
        // select the nearest of two incompatible predicted motions.
        var flight = full.flight();
        for (int i = 0; i < 2; i++) {
            var next = flight.usual().frame();
            require(flight.observe(next, next.velocity())
                    && flight.check(GATE.map(Block.AIR), 18, false).accepted(), "initial control");
        }
        var late = flight.usual().frame();
        var early = flight.other().frame();
        var between = late.velocity().add(early.velocity()).scale(.5);
        require(!flight.observe(late.position(), between) && flight.next() == null, "accepted unknown delay");
    }
}
