package elytraverse.client;

import elytraverse.core.*;
import elytraverse.core.Terrain.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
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

    public static void main(String... args) throws Exception {
        FlightLogChecks.run();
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
