package elytraverse.core;

import elytraverse.core.Terrain.Column;

import java.util.HashSet;
import java.util.concurrent.CancellationException;

final class SeedRouteChecks {
    private static final Vec START = new Vec(-.2, -24, -16.25);

    private static void require(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    private static void automatic() {
        var box = new Terrain.Box(new Terrain.Cell(-512, -64, -512), new Terrain.Cell(512, 319, 512));
        var rock = new Terrain.Block(Terrain.Shape.SOLID, "");
        var cave = new Terrain(box, p -> p.x() < -128 ? Terrain.Block.UNKNOWN
                : p.y() >= 0 ? rock : Terrain.Block.AIR);
        var distant = START.add(new Vec(320, 0, 0));
        require(!SeedRoute.useful(cave, START, START.add(new Vec(95, 0, 0))), "short departure");
        require(!SeedRoute.useful(cave, START, START.add(new Vec(144, 0, 0))), "visible final target");
        require(SeedRoute.useful(cave, START, START.add(new Vec(-144, 0, 0))), "unknown landing in cave");
        require(SeedRoute.useful(cave, START, distant), "distant cave");
        require(!SeedRoute.useful(new Terrain(box, p -> Terrain.Block.AIR), START, distant), "open sky");
        require(!SeedRoute.useful(new Terrain(box, p -> Terrain.Block.UNKNOWN), START, distant), "unloaded");
    }

    private static void negativeCoordinates() {
        var columns = new HashSet<Column>();
        var shortGoal = START.add(new Vec(-95.99, 0, 0));
        require(SeedRoute.predict(START, shortGoal, -59, 319, (x, z) -> {
            throw new AssertionError("unnecessary short-range generation");
        }).isEmpty(), "short route");
        var goal = START.add(new Vec(-96, 0, 0));
        var hint = SeedRoute.predict(START, goal, -59, 319, (x, z) -> {
            require((x + 1) % 4 == 0 && (z + 17) % 4 == 0, "negative grid origin");
            require(columns.add(new Column(x, z)), "column generated twice");
            return y -> y >= -24 && y < -8;
        });
        require(columns.contains(new Column(-1, -17)) && columns.contains(new Column(-97, -17)),
                "negative endpoints");
        require(hint.size() == 1 && hint.getFirst().from().equals(START)
                && hint.getFirst().to().x() < -48, "westbound hint");

        var edge = new Vec(-29_999_996.75, 64, -12);
        SeedRoute.predict(edge, edge.add(new Vec(-3, 0, 120)), 5, 122, (x, z) -> {
            require(x >= -30_000_000, "quantized column outside the world");
            return y -> true;
        });
    }

    private static void floors() {
        var goal = START.add(new Vec(0, 0, 384));
        require(SeedRoute.predict(START, goal, -59, 319, (x, z) -> y -> y != -22 || z > 0).isEmpty(),
                "launch below a sealed search layer");
        require(SeedRoute.predict(START, goal, -59, 319, (x, z) -> y -> y != -22 || z < 320).isEmpty(),
                "landing below a sealed search layer");
        var upper = goal.withY(8);
        require(SeedRoute.predict(START, upper, -59, 319, (x, z) -> y -> y != 0).isEmpty(),
                "wrong floor at the horizon");
        var climb = SeedRoute.predict(START, START.add(new Vec(0, 32, 96)), -59, 319,
                (x, z) -> y -> y != 0 || z > 32 && z < 60);
        require(climb.size() == 1 && climb.getFirst().to().y() > 0, "connected upper floor");
        var distant = SeedRoute.predict(START, START.add(new Vec(0, 0, 4096)), -59, 319, (x, z) -> {
            require(z < 400, "generated the distant landing column");
            return y -> true;
        });
        require(distant.size() == 1 && distant.getFirst().to().z() > 0, "distant frontier");
    }

    private static void bends() {
        var from = new Vec(.5, 64, .5);
        var hints = SeedRoute.predict(from, new Vec(.5, 64, 320.5), 0, 127, (x, z) -> {
            double side = 56 * Math.clamp(Math.min(z - 48, 300 - z) / 64.0, 0, 1);
            return y -> y >= 64 && y < 88 && Math.abs(x - side) <= 18;
        });
        require(hints.size() == Cruise.MAX_PASSAGES && hints.getFirst().from().equals(from),
                "bounded sequence around a bend");
        var near = SeedRoute.predict(from, new Vec(.5, 64, 208.5), 0, 127, (x, z) -> {
            double side = 56 * Math.clamp(Math.min(z - 48, 200 - z) / 64.0, 0, 1);
            return y -> y >= 64 && y < 88 && Math.abs(x - side) <= 18;
        });
        require(near.size() == 1, "no speculative turns within final search range");
        for (int i = 1; i < hints.size(); i++) {
            var previous = hints.get(i - 1);
            var next = hints.get(i);
            require(next.from().z() > previous.from().z() && next.from().z() < previous.to().z()
                    && next.to().z() > previous.to().z() && next.to().x() > 32,
                    "overlapping turns in travel order");
        }
    }

    private static void columnBudget() {
        var columns = new HashSet<Column>();
        var result = SeedRoute.search(START, START.add(new Vec(0, 0, 256)), -24, -16, (x, z) -> {
            require(columns.add(new Column(x, z)) && columns.size() <= 2048, "column budget");
            return y -> z < 160 || z > 192;
        }, false);
        require(result.status().equals("COLUMN_LIMIT") && result.hints().isEmpty()
                && result.columns() == 2048 && columns.size() == result.columns(), "sealed plain " + result);
    }

    private static void airborne() {
        var goal = START.add(new Vec(0, 0, 512));
        var result = SeedRoute.search(START, goal, -59, 319, (x, z) -> y -> y < -21, true);
        require(result.status().equals("READY") && result.columns() > 0
                && result.hints().getFirst().from().equals(START)
                && result.hints().getFirst().to().y() == START.y(), "glide under low roof");
        var ground = SeedRoute.search(START, goal, -59, 319, (x, z) -> y -> y < -21, false);
        require(ground.status().equals("START_BLOCKED") && ground.columns() == 1, "ground clearance");
        var near = START.add(new Vec(0, 0, 256));
        var blocked = SeedRoute.search(START, near, -59, 319, (x, z) -> y -> z < 200, true);
        require(blocked.status().equals("GOAL_BLOCKED") && blocked.columns() == 2, "blocked landing");
        var sealed = SeedRoute.search(START, goal, -59, 319, (x, z) -> y -> x == -1 && z == -17, true);
        require(sealed.status().equals("NO_ROUTE") && sealed.hints().isEmpty(), "sealed glider");
    }

    private static void rolling() {
        var goal = START.add(new Vec(0, 0, 4096));
        var window = new SeedRoute.Window(goal);
        require(window.reserve(START, 1), "first airborne search");
        require(!window.stale(START.withY(0), 20) && window.stale(START.withY(1), 20)
                && window.stale(START, 21), "stale floor or deadline");
        require(!window.reserve(START.add(new Vec(0, 0, 48)), 32)
                && !window.reserve(START.add(new Vec(0, 0, 47)), 33), "rolling rate");
        for (int i = 1; i <= 24; i++)
            require(window.reserve(START.add(new Vec(0, 0, 48 * i)), 1 + 32 * i) == (i < 24),
                    "flight cap " + i);
        var approach = new SeedRoute.Window(START.add(new Vec(0, 0, 225)));
        var finalRange = START.add(new Vec(0, 0, 1));
        require(approach.reserve(START, 1) && approach.stale(finalRange, 2)
                && !approach.reserve(START.add(new Vec(0, 0, 48)), 33), "release on approach");
    }

    private static void cancel() {
        var columns = new HashSet<Column>();
        try {
            SeedRoute.predict(START, START.add(new Vec(128, 0, 0)), -59, 319, (x, z) -> {
                if (columns.add(new Column(x, z)) && columns.size() == 3) Thread.currentThread().interrupt();
                return y -> true;
            });
            throw new AssertionError("cancelled search returned a result");
        } catch (CancellationException expected) {
            require(Thread.currentThread().isInterrupted() && columns.size() == 3, "stop sampling on interrupt");
        } finally {
            Thread.interrupted();
        }
    }

    static void check() {
        automatic();
        negativeCoordinates();
        floors();
        bends();
        columnBudget();
        airborne();
        rolling();
        cancel();
    }

    public static void main(String[] args) {
        check();
    }
}
