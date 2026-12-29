package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

import java.util.*;

/** A fork with a misleading straight branch and a parallel route to the pad. */
final class ExplorationChecks {
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");
    private static final Box MAP = new Box(new Cell(-512, 0, -512), new Cell(512, 255, 512));

    private record Fork(int distance, int deadEnd, int offset, boolean east) {
        Block block(Cell c) {
            int x = east ? c.z() : c.x();
            int z = east ? c.x() : c.z();
            if (c.y() == 63 && abs(z - distance) <= 1 && abs(x) <= 1) return PAD;
            if (c.y() < 64 || c.y() >= 88 || z < -28 || z > distance + 28) return WALL;
            double side = offset * clamp(min(z, distance - z) / 68.0, 0, 1);
            return abs(x - side) <= 15 || z <= deadEnd && abs(x) <= 12 ? Block.AIR : WALL;
        }

        Scenario task(int stock) {
            var start = new Start(Mode.GROUND, new Vec(.5, 64, .5), Vec.ZERO, new Physics.Look(0, 0));
            var goal = new Vec(east ? distance + .5 : .5, 64, east ? .5 : distance + .5);
            return new Scenario(MAP, start, new Gear(428, stock, 0),
                    new Target("pad", goal, .6, 0), new Limits(1500, stock, .35, .2), 2,
                    List.of(), Map.of(), Set.of(), Map.of(), Set.of());
        }

        void check(int stock) {
            var task = task(stock);
            for (int i = 0; i < 24; i++) {
                var r = EnclosureStudy.run(task, this::block, 1, i % 2 + 1, i / 2, 96, null,
                        east ? 1 : 0, east ? 0 : 1, distance);
                if (!r.status().equals("SUCCESS") || r.rockets() > stock)
                    throw new AssertionError(this + " timing=" + i + " " + r);
            }
        }
    }

    private static void require(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    private static void guards() {
        var fork = new Fork(420, 260, 56, false);
        var task = fork.task(8);
        var goal = task.target().center();
        var start = new Vec(.5, 70, .5);
        var p = new Vec(.5, 75, 170.5);
        var terrain = new Terrain(MAP, c -> c.z() > 96 ? Block.UNKNOWN : fork.block(c));
        var frontier = Corridor.extend(terrain, start, goal, false, false, Corridor.Frontier.CENTER);
        var end = frontier.endpoint();
        var pinch = new Terrain(MAP, cell -> cell.y() == (int) floor(end.y()) + 2 ? WALL : Block.AIR);
        require(!frontier.openExit(pinch) && frontier.openExit(terrain), "room at a side exit");
        require(!frontier.asWaypoint().nearFrontier(end.withY(end.y() - 15), 10), "verify the exit floor");
        var memory = new Exploration();
        memory.discover(terrain, start, goal, frontier);
        for (int i = 1; i <= 10; i++) memory.observe(new Vec(.5, 70 + i * .5, .5 + 16 * i));
        var state = new Scenario(MAP, new Start(Mode.GLIDE, p, Vec.ZERO, new Physics.Look(0, 0)),
                task.gear(), task.target(), task.limits(), 2,
                List.of(), Map.of(), Set.of(), Map.of(), Set.of());
        var f = new Replay(state).initial();
        var loaded = new Terrain(MAP, c -> c.z() < 74 ? Block.UNKNOWN : fork.block(c));
        require(!memory.begin(terrain, f, goal, 6, 1200, false), "unloading is not a wall");
        require(!memory.begin(loaded, f, goal, 2, 1200, false), "protect ignition reserve");
        require(!memory.begin(loaded, f, goal, 6, 180, false), "protect flight time");
        require(memory.begin(loaded, f, goal, 6, 1200, true), "remember unloaded fork");
        require(!memory.expired(10) && memory.expired(1200), "bounded return");
        var blocked = new Terrain(MAP, c -> c.z() == 135 ? WALL : fork.block(c));
        require(memory.next(blocked, p) == null, "reject changed return terrain");
        var leg = memory.next(loaded, p);
        require(leg != null && leg.endpoint().z() < 135, "return along observed route");
        require(!memory.advance(leg, start), "no shortcut to another bend");
        var upper = Corridor.waypoint(new Terrain(MAP), start, start.withY(108));
        require(upper != null && !upper.nearFrontier(start, 16) && upper.active(start),
                "same column on a different floor");
    }

    private static void repeat() {
        var source = """
                # passage 0.5 70 0.5 52 75 85
                # rolling 38 52 75 85 60 75 150
                # rolling 38 60 75 150 53 70 245
                # rolling 90 53 70 245 30 70 320
                """;
        require(CruiseAudit.passages(source).equals(
                List.of(new Cruise.Passage(new Vec(.5, 70, .5), new Vec(52, 75, 85)))), "audit departure");
        var rolling = CruiseAudit.rolling(source);
        require(rolling.keySet().equals(Set.of(38, 90)) && rolling.get(38).size() == 2
                && rolling.get(38).getLast().to().equals(rolling.get(90).getFirst().from()),
                "keep later hints in decision order");
        for (var invalid : List.of("# rolling 0 52 75 85 60 75 150", source.repeat(2))) {
            try {
                CruiseAudit.rolling(invalid);
                throw new AssertionError("invalid rolling hints accepted");
            } catch (IllegalArgumentException expected) {
                // Tick zero is reserved for departure. Each decision has its own cap.
            }
        }
        var fork = new Fork(420, 260, 56, false);
        var task = fork.task(8);
        var learned = new ArrayList<Cruise.Passage>();
        var first = EnclosureStudy.run(task, fork::block, 1, 1, 0, 96, null, 0, 1, 420, List.of(), learned);
        require(first.status().equals("SUCCESS") && learned.size() == 1, "record a successful detour");
        for (int i = 0; i < 24; i++) {
            var again = EnclosureStudy.run(task, fork::block, 1, i % 2 + 1, i / 2, 96, null, 0, 1, 420, learned, null);
            require(again.status().equals("SUCCESS") && again.rockets() < first.rockets(),
                    "reuse opening " + i + " " + again);
        }
        var straight = new Fork(420, 420, 0, false);
        var changed = EnclosureStudy.run(task, straight::block, 1, 1, 0, 96, null, 0, 1, 420, learned, null);
        require(changed.status().equals("SUCCESS"), "ignore a stale passage");
    }

    private static void prediction() {
        var fork = new Fork(420, 260, 56, false);
        var task = fork.task(8);
        var start = task.start().position();
        var goal = task.target().center();
        var columns = new HashSet<Column>();
        var hints = SeedRoute.predict(start, goal, 0, 127, (x, z) -> {
            require(columns.add(new Column(x, z)) && columns.size() <= 2048, "bounded column memoization");
            return y -> fork.block(new Cell(x, y, z)) == Block.AIR;
        });
        require(!hints.isEmpty() && hints.getFirst().to().x() > 32, "look beyond the dead end " + hints);
        var result = EnclosureStudy.run(task, fork::block, 1, 1, 0, 96, null, 0, 1, 420, hints, null);
        require(result.status().equals("SUCCESS") && result.rockets() < 7, "predicted opening " + result);
        var changed = new Fork(420, 420, 0, false);
        result = EnclosureStudy.run(task, changed::block, 1, 1, 0, 96, null, 0, 1, 420, hints, null);
        require(result.status().equals("SUCCESS"), "prediction cannot replace observed cells");
        require(SeedRoute.predict(start, goal, 0, 127, (x, z) -> y -> false).isEmpty(), "no predicted air");
    }

    private static Block bend(Cell c, Fork fork, int split, int width) {
        int z = c.z();
        if (c.y() == 63 && abs(z - 320) <= 1 && abs(c.x()) <= 1) return PAD;
        if (c.y() < 64 || c.y() >= 88 || z < -28 || z > 348) return WALL;
        double side = fork.offset * clamp(min(z - split, 300 - z) / 64.0, 0, 1);
        return abs(c.x() - side) <= width || z <= fork.deadEnd && abs(c.x()) <= 12 ? Block.AIR : WALL;
    }

    private static void delayedFork(Fork fork, int split, int width, int limit) {
        var task = fork.task(8);
        var hints = SeedRoute.predict(task.start().position(), task.target().center(), 0, 127,
                (x, z) -> y -> bend(new Cell(x, y, z), fork, split, width) == Block.AIR);
        // The second hint commits to the bend. In the sharper fork a failed
        // refresh midway through the turn used to send us back into the trap.
        require(hints.size() == 3 && hints.getFirst().to().x() < 26 && hints.get(1).to().x() > 26,
                "split after the first hint");
        for (int i : new int[] {0, 11, 12, 23}) {
            var r = EnclosureStudy.run(task, c -> bend(c, fork, split, width), 1, i % 2 + 1, i / 2, 96, null,
                    0, 1, 320, hints, null);
            require(r.status().equals("SUCCESS") && r.rockets() <= limit, fork + " timing=" + i + " " + r);
        }
        // A mismatched prediction still fits at departure. The later two
        // suggested openings are now inside walls and must be discarded.
        var straight = new Fork(320, 320, 0, false);
        var r = EnclosureStudy.run(task, c -> bend(c, straight, 0, 26), 1, 1, 0, 96, null, 0, 1, 320, hints, null);
        require(r.status().equals("SUCCESS"), "stale second hint " + r);
    }

    static void check() {
        SeedRouteChecks.check();
        prediction();
        delayedFork(new Fork(320, 200, 56, false), 48, 18, 4);
        delayedFork(new Fork(320, 160, 96, false), 96, 12, 5);
        guards();
        repeat();
        new Fork(180, 45, 48, false).check(8);
        new Fork(260, 110, -56, true).check(8);
        new Fork(420, 260, 56, false).check(8);
        new Fork(420, 260, -48, true).check(8);
    }

    public static void main(String[] args) {
        check();
    }
}
