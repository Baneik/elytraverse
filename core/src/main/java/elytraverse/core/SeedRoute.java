package elytraverse.core;

import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BiFunction;
import java.util.function.IntPredicate;

/** One disposable, approximate search. No sampled cells escape to the pilot. */
public final class SeedRoute {
    private static final int MAX_COLUMNS = 2048;
    private static final int LIMIT = 30_000_000;
    public static final int MIN_DISTANCE = 96;
    private static final int HORIZON = 384;
    private static final int LIFT = 4;
    private static final Block ROCK = new Block(Shape.SOLID, "");

    private SeedRoute() {}

    // Match the rolling planner's departure test. Short, fully observed
    // routes already require a complete flight proof and cannot use a hint.
    public static boolean useful(Terrain map, Vec from, Vec goal) {
        double distance = goal.add(from.scale(-1)).horizontal();
        if (distance < MIN_DISTANCE || distance <= Corridor.RANGE
                && map.at((int) floor(goal.x()), (int) ceil(goal.y()) - 1, (int) floor(goal.z())).shape() != Shape.UNKNOWN)
            return false;
        return Corridor.enclosed(map, from, goal, distance, true, false);
    }

    public static List<Cruise.Passage> predict(Vec from, Vec goal, int bottom, int top,
            BiFunction<Integer, Integer, IntPredicate> air) {
        var delta = goal.add(from.scale(-1));
        double distance = delta.horizontal();
        if (distance < MIN_DISTANCE) return List.of();
        var bounds = new Box(new Cell(-LIMIT, bottom, -LIMIT), new Cell(LIMIT, top, LIMIT));
        var columns = new HashMap<Column, IntPredicate>();
        var map = new Terrain(bounds, c -> {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            // Quantize horizontally only. Align to the departure column to
            // avoid shifting a narrow opening underneath the starting point.
            var key = new Column(sample(c.x(), from.x()), sample(c.z(), from.z()));
            var column = columns.get(key);
            if (column == null) {
                if (columns.size() >= MAX_COLUMNS || abs(key.x()) > LIMIT || abs(key.z()) > LIMIT)
                    return Block.UNKNOWN;
                column = air.apply(key.x(), key.z());
                columns.put(key, column);
            }
            return column.test(c.y()) ? Block.AIR : ROCK;
        });
        boolean partial = distance > HORIZON;
        if (!openAbove(map, from) || !partial && !openAbove(map, goal)) return List.of();
        var start = from.withY(from.y() + LIFT);
        var toward = start.add(delta.scale(min(1, HORIZON / distance)));
        return Corridor.predictedPassages(map, from, start, toward, partial);
    }

    // A thin partition may separate the departure or landing from the search layer.
    private static boolean openAbove(Terrain map, Vec point) {
        int x = (int) floor(point.x()), y = (int) floor(point.y()), z = (int) floor(point.z());
        for (int h = 0; h <= LIFT; h++)
            if (map.at(x, y + h, z) != Block.AIR) return false;
        return true;
    }

    private static int sample(int value, double origin) {
        int base = (int) floor(origin);
        return base + 4 * floorDiv(value - base + 2, 4);
    }
}
