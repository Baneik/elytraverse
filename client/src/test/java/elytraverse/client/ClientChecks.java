package elytraverse.client;

import elytraverse.core.*;
import elytraverse.core.Terrain.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.IntBinaryOperator;

public final class ClientChecks {
    private static void check(boolean ok, String test) {
        if (!ok) throw new AssertionError(test);
    }

    private record Observation(int playerTick, Vec p, Vec v, boolean grounded,
                               boolean gliding) implements FlightMonitor.Sample {
        public boolean horizontalCollision() { return false; }
        public boolean verticalCollision() { return false; }
        public float health() { return 20; }
    }

    private static final class World implements Preflight.View {
        Cell changed;
        public Block read(Cell cell) {
            if (cell.equals(changed)) return Block.UNKNOWN;
            if (cell.y() == 9 && cell.z() < 2) return new Block(Shape.SOLID, "launch");
            if (cell.y() == -1 && cell.z() > 20) return new Block(Shape.SOLID, "pad");
            return Block.AIR;
        }

        public int surface(Column column) { return 10; }
        public IntBinaryOperator heights(Map<Column, Integer> observed) { return null; }
    }

    private static void launchRecheck() {
        class Roof implements Preflight.View {
            boolean closed;

            public Block read(Cell c) {
                if (c.y() < 64)
                    return new Block(Shape.SOLID, c.x() == 0 && c.z() == 100 ? "pad" : "");
                if (c.x() == 0 && c.y() == 68 && (c.z() == 32 || closed && c.z() == 0))
                    return new Block(Shape.SOLID, "");
                return Block.AIR;
            }

            public int surface(Column column) { return 64; }
            public IntBinaryOperator heights(Map<Column, Integer> observed) { return null; }
        }
        var task = Scenario.parseTask("""
                flight 1
                known -128 -64 -128 128 575 256
                start GROUND 0.5 64 0.5 0 0 0 0 0
                gear 432 1 0
                target pad 0.5 64 100.5 0.6 0 1
                limits 8580 1 0.35 0.2
                """);
        var roof = new Roof();
        var cache = new RouteCache();
        var hints = List.of(new Cruise.Passage(new Vec(.5, 70, .5), new Vec(30, 71, 80)));
        cache.remember(task, hints);
        var preview = Preflight.plan(roof, task, "1", null, cache.lookup(task));
        check(preview.status().equals("PREFIX") && preview.recheck(roof, "1", null) == preview,
                "reuse unchanged departure");
        roof.closed = true;
        var checked = preview.recheck(roof, "1", null);
        check(checked.decision().command() != null && checked.status().equals("ESTIMATE_SPENT")
                && checked.estimate().equals(Preflight.plan(roof, task, "1", null).estimate()),
                "a clear jump cannot override a failed fuel recheck");
        check(checked.task().target().equals(preview.landing()), "keep the locked landing height");
        check(checked.pilot().suggestions().equals(hints), "retain hints when rechecking changed terrain");
    }

    private static void nearbyGlide() {
        record Approach(boolean wall, boolean pad) implements Preflight.View {
            public Block read(Cell c) {
                if (pad && c.x() == 0 && c.y() == 63 && c.z() == 99)
                    return new Block(Shape.SOLID, "pad");
                if (wall && c.z() == 50 && Math.abs(c.x()) <= 24 && c.y() > 40 && c.y() <= 130)
                    return new Block(Shape.SOLID, "");
                return Block.AIR;
            }

            public int surface(Column column) { return Terrain.UNKNOWN_HEIGHT; }
            public IntBinaryOperator heights(Map<Column, Integer> observed) { return null; }
        }
        var task = Scenario.parseTask("""
                flight 1
                known -128 -64 -128 128 575 256
                start GLIDE 0.5 98 0.5 0 -0.15 0.9 0 0
                gear 400 0 0
                target pad 0.5 64 100.5 0.6 0 1
                limits 7940 0 0.35 0.2
                """);
        var blocked = new Approach(true, true);
        var original = Preflight.plan(blocked, task, "", null);
        var pad = new Scenario.Target("pad", new Vec(.5, 64, 99.5), .16, 0);
        check(original.status().equals("TARGET_SUPPORT")
                && Preflight.plan(blocked, task.withTarget(pad), "", null).status().equals("PREFIX")
                && original.nearbyGlide(blocked).route() == null, "reject a locally clear but blocked glide");
        var clear = new Approach(false, true);
        var route = Preflight.plan(clear, task, "", null).nearbyGlide(clear).route();
        check(route != null && route.site().center().equals(pad.center()) && !route.path().isEmpty()
                && route.task().limits().rockets() == 0, "verified nearby glide");
        var empty = new Approach(false, false);
        check(Preflight.plan(empty, task, "", null).nearbyGlide(empty).status().equals("NO_SITE"),
                "no nearby pad");
    }

    private static Scenario trip(int x, int y, int goal) {
        return trip(x, y, goal, 8);
    }

    private static Scenario trip(int x, int y, int goal, int rockets) {
        return Scenario.parseTask("""
                flight 1
                known -500 -64 -500 500 319 500
                start GROUND %d %d 0 0 0 0 0 0
                gear 430 %d 0
                target pad %d 64 0 0.6 0
                limits 1500 %d 0.35 0.2
                """.formatted(x, y, rockets, goal, rockets));
    }

    private static void detourBudget() {
        class Cave implements Preflight.View {
            final Block rock = new Block(Shape.SOLID, "");
            boolean blocked, sealed;
            int attempts;

            public Block read(Cell c) {
                if (Math.abs(c.x()) > 100 || Math.abs(c.z()) > 100) return Block.UNKNOWN;
                if (blocked && c.x() == 0 && c.y() == 64 || sealed && Math.abs(c.x()) > 20) return rock;
                return c.y() < 64 || c.y() >= 88 ? rock : Block.AIR;
            }

            public int surface(Column column) { return 88; }
            public IntBinaryOperator heights(Map<Column, Integer> observed) {
                attempts++;
                return null;
            }
        }
        var task = trip(0, 64, 240, 3);
        var cave = new Cave();
        var detour = new Cruise.Passage(task.start().position(), new Vec(-80, 70, 40));
        var normal = Preflight.plan(cave, task, "111", null);
        cave.attempts = 0;
        var retry = Preflight.plan(cave, task, "111", null, List.of(detour));
        check(cave.attempts == 2 && retry.status().equals("PREFIX") && retry.estimate().equals(normal.estimate())
                && retry.pilot().suggestions().isEmpty(), "a costly suggestion must not prevent departure");
        check(retry.decision().equals(normal.decision()) && retry.pilot().frame().equals(normal.pilot().frame())
                && retry.cells().equals(normal.cells()) && retry.columns().equals(normal.columns()),
                "only the selected controller and its observations belong in the departure replay");
        check(retry.recheck(cave, "111", null) == retry && cave.attempts == 2, "reuse verified fallback");
        cave.blocked = true;
        var changed = retry.recheck(cave, "111", null);
        check(cave.attempts == 3 && changed.decision().command() == null && changed.pilot().suggestions().isEmpty(),
                "reject a changed start without reintroducing the discarded detour");

        cave.blocked = false;
        var buried = new Cruise.Passage(task.start().position(), new Vec(0, 155, 80));
        var ignored = Preflight.plan(cave, task, "111", null, List.of(buried));
        check(ignored.decision().equals(normal.decision()) && ignored.cells().size() <= normal.cells().size() + 1,
                "a hint inside rock needs only one extra endpoint observation");
        cave.sealed = true;
        var shortLeg = new Cruise.Passage(task.start().position(), new Vec(15, 70, 0));
        for (var invalid : List.of(shortLeg, buried)) {
            cave.attempts = 0;
            var refused = Preflight.plan(cave, task, "111", null, List.of(invalid));
            check(cave.attempts == 1 && refused.status().equals("CORRIDOR_PREFIX"),
                    "skipping an invalid hint must not double an unsuccessful search");
        }
        var cache = new RouteCache();
        var trace = cache.begin(task.target().center(), task.start().position());
        for (int x = 239; x > 0; x--) trace.sample(new Vec(x, 70, 0));
        cache.remember(trace, RouteCache.Trip.of(task.target().center(), task.start().position()),
                task.start().position(), List.of());
        check(!cache.lookup(task).isEmpty()
                && Preflight.plan(cave, task, "111", null, cache.lookup(task)).status().equals("CORRIDOR_PREFIX"),
                "a newly sealed passage invalidates the return flight");
    }

    private static void routeCache() {
        var cache = new RouteCache();
        var task = trip(0, 64, 420);
        var learned = new ArrayList<Cruise.Passage>();
        for (int i = 0; i < 4; i++)
            learned.add(new Cruise.Passage(new Vec(i * 100, 70, 0), new Vec(i * 100 + 80, 71, 36)));
        var hints = List.copyOf(learned.subList(0, 3));
        cache.remember(RouteCache.Trip.of(new Vec(.8, 64, .1), new Vec(420.5, 64, .5)), learned);
        learned.clear();
        check(cache.lookup(task).equals(hints), "keep only the first three hints in travel order");
        cache.remember(task, List.of());
        check(cache.lookup(task).equals(hints), "a replay without new detours retains its hints");
        check(RouteCache.Trip.of(new Vec(-.1, 64, -.5), new Vec(-1.1, -3.5, .5)).equals(
                new RouteCache.Trip(new Cell(-1, 64, -1), new Cell(-2, -4, 0))), "floor negative coordinates");
        check(cache.lookup(trip(420, 64, 0)).isEmpty(), "return flight is independent");
        check(cache.lookup(trip(0, 96, 420)).isEmpty(), "same column, different floor");
        check(cache.lookup(trip(0, 64, 421)).isEmpty(), "different destination");
        var lower = task.withTarget(new Scenario.Target("pad", new Vec(420, 63.5, 0), .6, 0));
        check(cache.lookup(lower).isEmpty(), "a lower landing does not change the requested trip key");
        check(new RouteCache().lookup(task).isEmpty(), "new level, empty route cache");
        for (int i = 1; i < 128; i++) cache.remember(trip(i, 64, 420), hints);
        check(cache.lookup(task).equals(hints), "recent trip");
        var replacement = List.of(hints.getLast());
        cache.remember(trip(2, 64, 420), replacement);
        check(cache.lookup(trip(1, 64, 420)).equals(hints), "updating an entry does not evict another");
        cache.remember(trip(128, 64, 420), hints);
        check(cache.lookup(trip(3, 64, 420)).isEmpty() && cache.lookup(task).equals(hints)
                && cache.lookup(trip(2, 64, 420)).equals(replacement), "evict least recently used trip");
    }

    private static void wallHints() {
        var feet = new Vec(.5, 64, .5);
        var goal = new Vec(80.5, 64, .5);
        Function<Cell, WallHint.Material> cave = c -> {
            if (Math.abs(c.z()) > 3) return WallHint.Material.OTHER;
            if (c.y() < 64 || c.x() >= 3 && c.x() <= (c.z() == 1 ? 4 : 6))
                return WallHint.Material.ROCK;
            return WallHint.Material.AIR;
        };
        var hint = WallHint.find(feet, goal, cave);
        check(hint != null && hint.first().equals(new Cell(3, 64, 1))
                && hint.last().equals(new Cell(4, 64, 1)) && hint.blocks() == 4, "prefer a thinner walking exit");
        for (var dangerous : List.of(new Cell(3, 64, 0), new Cell(3, 66, 0),
                new Cell(3, 65, 1), new Cell(7, 63, 0))) {
            var rejected = WallHint.find(feet, goal, c -> {
                if (c.equals(dangerous)) return WallHint.Material.OTHER;
                if (c.z() != 0) return WallHint.Material.ROCK;
                return cave.apply(c);
            });
            check(rejected == null, "unsafe or unknown tunnel " + dangerous);
        }
        check(WallHint.find(feet, goal, c -> c.z() == 0 ? cave.apply(c)
                : c.y() == 63 ? WallHint.Material.ROCK : WallHint.Material.AIR) == null, "walk around pillar");
        check(WallHint.find(feet.withY(64.5), goal, cave) == null, "fractional floor");
    }

    public static void main(String... args) throws Exception {
        routeCache();
        RouteCacheChecks.run();
        wallHints();
        WallHazardChecks.run();
        FlightLogChecks.run();
        launchRecheck();
        detourBudget();
        nearbyGlide();
        check(Unbreaking.bonus(427, 0) == 0 && Unbreaking.bonus(427, 4) == 0
                && Unbreaking.bonus(-1, 3) == 0 && Unbreaking.bonus(5, 3) == 0
                && Unbreaking.bonus(433, 3) == 0, "unknown or depleted wings");
        // Independently computed binomial quantiles, excluding five points for swapping.
        check(Unbreaking.bonus(427, 1) == 311 && Unbreaking.bonus(427, 2) == 652
                && Unbreaking.bonus(427, 3) == 996 && Unbreaking.bonus(43, 3) == 51,
                "conservative unbreaking estimates");
        for (int d = 1; d <= 432; d++)
            for (int level = 1; level <= 3; level++) {
                int extra = Unbreaking.bonus(d, level);
                check(extra >= Unbreaking.bonus(d - 1, level)
                        && extra >= Unbreaking.bonus(d, level - 1)
                        && extra < d * level, "monotonic, below average lifetime");
            }
        var home = new Place("Home", 5, 76, -3, 0, null);
        check(home.withPin(2).matches("#2  home"), "pinned search");
        check(home.target().center().equals(new Vec(5.5, 76, -2.5)), "block center");
        var task = Scenario.parseTask(Files.readString(Path.of("testing/scenarios/tasks", "glide.task")));
        var world = new World();
        var probe = Preflight.plan(world, task, "", null);
        check(probe.matches(world) && !probe.cells().isEmpty(), "record consulted cells");
        world.changed = probe.cells().keySet().iterator().next();
        check(!probe.matches(world), "invalidate a changed cell");
        world.changed = null;
        probe.columns().put(new Column(0, 0), 9);
        check(!probe.matches(world), "invalidate a changed height");

        var frame = probe.pilot().frame();
        var start = new Observation(5, frame.position(), frame.velocity(), true, false);
        check("TICK_GAP".equals(FlightMonitor.check(start, start, frame)), "repeated tick");
        var moved = new Observation(6, start.p().add(new Vec(.1, 0, 0)), start.v(), true, false);
        check("POSITION_DRIFT".equals(FlightMonitor.check(start, moved, frame)), "drift");
        check(FlightMonitor.atLandingHeight(76.0002, 76)
                && !FlightMonitor.atLandingHeight(75.9998, 76), "one-sided contact tolerance");
        System.out.println("Client checks passed");
    }
}
