package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

import java.util.*;

/** Exercise the fork state machine with a fixed return trail and changing terrain. */
final class BranchChecks {
    private static final Box MAP = new Box(new Cell(-256, 0, -256), new Cell(256, 255, 512));
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Vec START = new Vec(.5, 70, .5);
    private static final Vec GOAL = new Vec(.5, 64, 420.5);
    private static final Vec TURN = new Vec(.5, 77, 170.5);

    private static Replay.Frame glide(Vec p) {
        var task = new Scenario(MAP, new Start(Mode.GLIDE, p, Vec.ZERO, new Physics.Look(0, 0)),
                new Gear(428, 8, 0), new Target("pad", GOAL, .6, 0), new Limits(1500, 8, .35, .2),
                2, List.of(), Map.of(), Set.of(), Map.of(), Set.of());
        return new Replay(task).initial();
    }

    private static Exploration discover(Terrain map, int ticks) {
        var window = new Terrain(MAP, c -> c.z() > 96 ? Block.UNKNOWN : map.at(c.x(), c.y(), c.z()));
        var route = Corridor.extend(window, START, GOAL, false, false, Corridor.Frontier.CENTER);
        var memory = new Exploration();
        memory.discover(window, START, GOAL, route);
        for (int i = 1; i <= 10; i++) memory.observe(new Vec(.5, 77, .5 + i * 16));
        if (!memory.begin(map, glide(TURN), GOAL, 8, ticks, false))
            throw new AssertionError("missed an alternate opening");
        if (memory.nextAlternative(map, START) != null) throw new AssertionError("premature switch");
        returnToFork(memory, map, TURN);
        return memory;
    }

    private static Vec returnToFork(Exploration memory, Terrain map, Vec p) {
        while (true) {
            var leg = memory.next(map, p);
            if (leg == null || leg.endpoint().z() >= p.z()) throw new AssertionError("invalid return");
            p = leg.endpoint();
            if (memory.advance(map, leg, p)) return p;
        }
    }

    private static void stacked() {
        var map = new Terrain(MAP, c -> {
            if (abs(c.x()) > 12 || c.y() < 64 || c.y() > 92 || c.z() > 200) return WALL;
            return c.z() >= 84 && c.y() >= 81 && c.y() < 85 ? WALL : Block.AIR;
        });
        var memory = discover(map, 1200);
        var leg = memory.next(map, START);
        if (leg == null || leg.endpoint().y() < 85) throw new AssertionError("upper passage lost");
        if (memory.advance(leg, leg.endpoint().withY(77))) throw new AssertionError("wrong floor");
        if (!memory.advance(leg, leg.endpoint())) throw new AssertionError("missed upper crossing");
    }

    private static void replacement() {
        var map = new Terrain(MAP, c -> {
            if (c.y() < 64 || c.y() >= 88 || c.z() > 200) return WALL;
            return c.z() < 60 || abs(c.x()) <= 12 || abs(abs(c.x()) - 48) <= 16 ? Block.AIR : WALL;
        });
        var memory = discover(map, 1200);
        var closed = new Terrain(MAP, c -> c.z() >= 60 && c.x() > 12 ? WALL : map.at(c.x(), c.y(), c.z()));
        if (memory.next(closed, START) != null) throw new AssertionError("sealed exit");
        var leg = memory.nextAlternative(closed, START);
        if (leg == null || leg.endpoint().x() >= -30) throw new AssertionError("lost remaining exit");
        if (!memory.advance(leg, leg.endpoint()) || memory.learned().size() != 1
                || !memory.learned().getFirst().to().equals(leg.endpoint()))
            throw new AssertionError("remember only the crossed exit");
        if (memory.begin(closed, glide(TURN), GOAL, 8, 1200, false))
            throw new AssertionError("tried the same exit again");

        // Both routes have geometry, but the first can fail the flight trial.
        memory = discover(map, 1200);
        var first = memory.next(map, START);
        if (first == null || memory.nextAlternative(map, TURN) != null)
            throw new AssertionError("switch away from the fork");
        var second = memory.nextAlternative(map, START);
        if (second == null || second.endpoint().equals(first.endpoint())
                || memory.nextAlternative(map, START) != null || !memory.learned().isEmpty())
            throw new AssertionError("retry only one untried exit");
    }

    private static void budget() {
        var map = new Terrain(MAP, c -> {
            if (c.y() < 64 || c.y() >= 88 || c.z() > 200) return WALL;
            return c.z() < 80 || abs(c.x()) <= 12 || abs(c.x() - 40) <= 12 || abs(c.x() + 60) <= 12
                    ? Block.AIR : WALL;
        });
        // The nearer exit fits both budgets. The longer route needs more time.
        for (int ticks : new int[] {688, 1200}) {
            var memory = discover(map, ticks);
            var first = memory.next(map, START);
            if (first == null || first.endpoint().x() < 20
                    || (memory.nextAlternative(map, START) != null) != (ticks == 1200))
                throw new AssertionError("alternative admission at " + ticks);
        }
    }

    private static Terrain loop(Block divider) {
        return new Terrain(MAP, c -> {
            if (c.y() < 64 || c.y() >= 88 || c.z() > 200) return WALL;
            if (c.x() == 4 && c.z() >= -60) return divider;
            return c.z() < 60 || abs(c.x()) <= 12 || abs(c.x() + 48) <= 16 ? Block.AIR : WALL;
        });
    }

    private static Exploration around(Terrain map, int forward) {
        var window = new Terrain(MAP, c -> c.z() > 96 ? Block.UNKNOWN : map.at(c.x(), c.y(), c.z()));
        var route = Corridor.extend(window, START, GOAL, false, false, Corridor.Frontier.CENTER);
        var memory = new Exploration();
        memory.discover(window, START, GOAL, route);
        // Return to the first room eight blocks east of the original fork.
        // Retracing the entire loop costs more than the remaining rockets.
        for (int z = -16; z >= -96; z -= 16) memory.observe(map, new Vec(.5, 70, z + .5));
        for (int x = 16; x <= 128; x += 16) memory.observe(map, new Vec(x + .5, 70, -95.5));
        for (int z = -80; z <= 0; z += 16) memory.observe(map, new Vec(128.5, 70, z + .5));
        for (int x = 120; x >= 8; x -= 16) memory.observe(map, new Vec(x + .5, 70, .5));
        for (int z = 16; z <= forward; z += 16) memory.observe(map, new Vec(8.5, 70, z + .5));
        return memory;
    }

    private static void reentry() {
        var turn = new Vec(8.5, 70, 170.5);
        var map = loop(Block.AIR);
        for (var divider : List.of(WALL, Block.UNKNOWN, new Block(Shape.DANGER, ""))) {
            var closed = loop(divider);
            if (around(closed, 160).begin(map, glide(turn), GOAL, 5, 1200, false))
                throw new AssertionError("unobserved shortcut across " + divider);
            if (around(map, 160).begin(closed, glide(turn), GOAL, 5, 1200, false))
                throw new AssertionError("stale shortcut across " + divider);
        }
        var memory = around(map, 160);
        var distant = new Terrain(MAP, c -> c.z() < 74 ? Block.UNKNOWN : map.at(c.x(), c.y(), c.z()));
        if (!memory.begin(distant, glide(turn), GOAL, 5, 1200, false))
            throw new AssertionError("return to the fork without retracing the loop");
        var p = returnToFork(memory, map, turn);
        var branch = memory.next(map, p);
        if (branch == null || branch.endpoint().x() >= -30 || !memory.advance(map, branch, branch.endpoint()))
            throw new AssertionError("missed the original branch");

        // Reaching the junction itself needs no additional return burn.
        var shortView = new Terrain(MAP, c -> c.z() == 130 ? WALL : map.at(c.x(), c.y(), c.z()));
        var here = new Vec(8.5, 70, .5);
        memory = around(map, 0);
        if (!memory.begin(shortView, glide(here), GOAL, 3, 1200, false) || !memory.phase().equals("BRANCH"))
            throw new AssertionError("returned inside the old fork");
        branch = memory.next(shortView, here);
        if (branch == null || branch.endpoint().x() >= -30) throw new AssertionError("lost nearby fork");
        var gate = new Terrain(MAP, c -> c.z() == 87 ? WALL : map.at(c.x(), c.y(), c.z()));
        if (memory.advance(gate, branch, branch.endpoint().add(new Vec(0, 0, -8))))
            throw new AssertionError("crossed an exit through a new wall");
    }

    private static void rankForks() {
        var map = new Terrain(MAP, c -> {
            if (c.y() < 64 || c.y() >= 88 || c.z() > 200) return WALL;
            return abs(c.z()) < 60 || abs(c.x()) <= 12 || abs(c.x() + 48) <= 16 ? Block.AIR : WALL;
        });
        var memory = new Exploration();
        for (int sign : new int[] {1, -1}) {
            var from = new Vec(.5, 70, sign > 0 ? .5 : 16.5);
            var window = new Terrain(MAP, c -> abs(c.z() - floor(from.z())) > 96
                    ? Block.UNKNOWN : map.at(c.x(), c.y(), c.z()));
            var bearing = new Vec(.5, 70, sign * 420.5);
            var route = Corridor.extend(window, from, bearing, false, false, Corridor.Frontier.CENTER);
            memory.discover(window, from, GOAL, route);
        }
        for (int z = 32; z <= 160; z += 16) memory.observe(map, new Vec(.5, 70, z + .5));
        if (!memory.begin(map, glide(TURN), GOAL, 8, 1200, false))
            throw new AssertionError("failed to rank reachable exits");
        var p = returnToFork(memory, map, TURN);
        var branch = memory.next(map, p);
        if (branch == null || branch.endpoint().z() < 60) throw new AssertionError("preferred a longer detour");
    }

    static void check() {
        reentry();
        rankForks();
        replacement();
        stacked();
        budget();
    }

    public static void main(String[] args) {
        check();
    }
}
