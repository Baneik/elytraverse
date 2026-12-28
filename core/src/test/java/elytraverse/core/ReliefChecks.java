package elytraverse.core;

import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

/** Height samples are steering hints. Only the independent voxel map can authorize movement. */
final class ReliefChecks {
    private static final Block ROCK = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");

    private static final class View {
        int width = 64, opening, scans, range = 192;
        boolean roof, unknownGap, rightBlocked, wall;

        int surface(int x, int z) {
            scans++;
            if (z > range || rightBlocked && x > 5) return UNKNOWN_HEIGHT;
            if (roof && z == 0) return 75;
            return z >= 76 && z <= 100 && abs(x) <= width ? 181 : 64;
        }

        Block at(Cell c) {
            if (c.y() == 63) return abs(c.z() - 640) <= 1 ? PAD : ROCK;
            if (wall && c.x() == 2 && c.z() < 30) return ROCK;
            if (c.z() < 76 || c.z() > 100 || abs(c.x()) > width || c.y() > 180)
                return Block.AIR;
            if (c.y() == opening) return unknownGap ? Block.UNKNOWN : Block.AIR;
            return ROCK;
        }
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    private static Scenario airborne(Scenario task, Vec velocity, int stock) {
        var start = new Scenario.Start(Scenario.Mode.GLIDE, new Vec(.5, 140, .5),
                velocity, new Physics.Look(0, 0));
        return new Scenario(task.known(), start, new Scenario.Gear(420, stock, 0),
                task.target(), task.limits(), 2, java.util.List.of(), java.util.Map.of(),
                java.util.Set.of(), java.util.Map.of(), java.util.Set.of());
    }

    private static void approach(Scenario task) {
        var view = new View();
        var map = new Terrain(task.known(), view::at, view::surface);
        var p = new Vec(.5, 140, .5);
        var goal = task.target().center();
        view.opening = 105;
        var ridge = Relief.CLEAR.ahead(map, task.known(), p, goal, 640, true);
        require(ridge.height() == 196 && ridge.climbY() > 160, "cave below glide");
        require(Relief.CLEAR.ahead(map, task.known(), p, goal, 640, false) == Relief.CLEAR,
                "retain lower passages on final glide");
        view.opening = 135;
        require(Relief.CLEAR.ahead(map, task.known(), p, goal, 640, true) == Relief.CLEAR,
                "opening on descending glide");
        var slope = new Terrain(task.known(),
                c -> c.z() >= 76 && c.z() <= 88 && c.y() <= 166 ? ROCK : view.at(c),
                (x, z) -> z >= 76 && z <= 88 ? 167 : view.surface(x, z));
        var shoulder = Relief.CLEAR.ahead(slope, task.known(), p, goal, 640, true);
        require(shoulder.height() > 167 && shoulder.height() < 181 && shoulder.climbY() > p.y()
                        && shoulder.via() == null,
                "a suspended crest must not hide the lower shoulder");
        view.opening = 105;
        // Diagonal travel can meet the overlap check above the low-speed threshold.
        var diagonal = new Vec(.66, 0, .68);
        var flight = airborne(task, diagonal, 12);
        var direct = new Cruise(flight, new Terrain(task.known(), view::at), 1).decide(false);
        var early = new Cruise(flight, map, 1).decide(false);
        require(!direct.command().actions().contains(Scenario.Action.IGNITE)
                        && early.command().actions().contains(Scenario.Action.IGNITE)
                        && early.command().look().pitch() < -45,
                "terrain advances ignition before a collision is imminent");
        var limited = new Cruise(airborne(task, diagonal, 1), map, 1).decide(false);
        require(limited.command().equals(direct.command()), "protect last rocket");
        var fast = new Cruise(airborne(task, new Vec(0, 0, 1.4), 12), map, 1).decide(false);
        require(fast.ignitionDeferred() && !fast.command().actions().contains(Scenario.Action.IGNITE)
                        && fast.command().look().pitch() < 0 && fast.command().look().pitch() >= -30,
                "trade speed for lift before safe attachment");
    }

    private static void headroom(Scenario task) {
        var p = task.start().position();
        var g = task.target().center();
        var canopy = new Terrain(task.known(),
                c -> c.z() < 12 && c.y() >= 76 ? ROCK : Block.AIR);
        require(!Double.isFinite(Relief.headroom(canopy, p, g, 640, true)), "short canopy");
        var prefix = new Terrain(task.known(), c -> {
            if (c.z() > 40) throw new AssertionError("looked beyond the unknown column");
            if (c.z() == 40) return Block.UNKNOWN;
            return c.y() >= 88 ? ROCK : Block.AIR;
        });
        require(Relief.headroom(prefix, p, g, 640, false) == 85, "visible roof");
        int[] reads = {0};
        var gate = new Terrain(task.known(), c -> {
            reads[0]++;
            return c.y() >= 128 || c.z() == 80 && c.y() >= 72 ? ROCK : Block.AIR;
        });
        require(Relief.headroom(gate, p, g, 640, false) == 70 && reads[0] <= 225,
                "track a lower opening with bounded reads");
        for (var obstacle : new Block[] {Block.UNKNOWN, new Block(Shape.DANGER, "")}) {
            var map = new Terrain(task.known(), c -> {
                if (c.y() == 63 && c.z() == 640) return PAD;
                if (c.y() == 63 || c.y() >= 76) return ROCK;
                if (c.y() < 75 && (abs(c.x()) == 3 || abs(c.z()) == 3)) return obstacle;
                return Block.AIR;
            });
            var pilot = new Cruise(task, map, 1);
            var decision = pilot.decide(false);
            require(decision.command() == null && Double.isFinite(Relief.headroom(map, p, g, 640, false)),
                    "unsafe flight " + obstacle + " " + decision.status() + " roof=" + pilot.ceilingY());
        }
    }

    static void check(Scenario task) {
        headroom(task);
        approach(task);
        var view = new View();
        var map = new Terrain(task.known(), view::at, view::surface);
        var p = task.start().position();
        var g = task.target().center();
        var ridge = Relief.CLEAR.ahead(map, task.known(), p, g, 640, true);
        require(ridge.via() == null && ridge.height() == 196, "broad ridge");
        view.opening = 117;
        require(Relief.CLEAR.ahead(map, task.known(), p, g, 640, true) == Relief.CLEAR, "one-cell gap");
        view.unknownGap = true;
        require(Relief.CLEAR.ahead(map, task.known(), p, g, 640, true) == Relief.CLEAR, "unknown gap");
        view.opening = 0;
        view.roof = true;
        require(Relief.CLEAR.ahead(map, task.known(), p, g, 640, true) == Relief.CLEAR, "covered start");
        view.roof = false;
        view.width = 5;
        view.scans = 0;
        view.range = 48;
        var prefix = Relief.CLEAR.ahead(map, task.known(), p, g, 640, true);
        require(prefix.via() == null && abs(prefix.height() - 73.8) < 1e-6 && view.scans == 13,
                "retain only the visible prefix before the first unknown");
        view.range = 192;
        var side = Relief.CLEAR.ahead(map, task.known(), p, g, 640, true);
        require(side.via() != null && side.via().x() > 5, "narrow ridge");
        require(!side.approaching(new Vec(.5, 100, 101), g), "never steer back to a waypoint");
        view.rightBlocked = true;
        var other = side.ahead(map, task.known(), p, g, 640, true);
        require(other.via() != null && other.via().x() < -5, "abandon unloaded side");
        view.rightBlocked = false;
        view.wall = true;
        // A wall missing from the heightmap intersects the proposed side route.
        // The checked launch should recover the original straight continuation.
        var actual = new Cruise(task, map, 1);
        var direct = new Cruise(task, new Terrain(task.known(), view::at), 1);
        var decision = actual.decide(true);
        require(decision.command() != null && actual.via() == null
                        && decision.preview().equals(direct.decide(true).preview()),
                "sampled bypass cannot displace a clear straight route");
        int calls = view.scans;
        require(actual.estimate().equals(direct.estimate()) && view.scans == calls,
                "resource estimate queried the terrain");
        actual.observe(decision.preview().get(1).velocity());
        require(actual.decide(false).command() != null && view.scans == calls,
                "sampled a forecast or refreshed ahead of schedule");
    }
}
