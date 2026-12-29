package elytraverse.core;

import elytraverse.core.Terrain.Column;

import java.util.HashSet;
import java.util.concurrent.CancellationException;

final class SeedRouteChecks {
    private static final Vec START = new Vec(-.2, -24, -16.25);

    private static void require(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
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

    private static void columnBudget() {
        var columns = new HashSet<Column>();
        var hint = SeedRoute.predict(START, START.add(new Vec(0, 0, 256)), -24, -16, (x, z) -> {
            require(columns.add(new Column(x, z)) && columns.size() <= 2048, "column budget");
            return y -> z < 160 || z > 192;
        });
        require(hint.isEmpty() && columns.size() == 2048, "sealed plain " + columns.size());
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
        negativeCoordinates();
        floors();
        columnBudget();
        cancel();
    }

    public static void main(String[] args) {
        check();
    }
}
