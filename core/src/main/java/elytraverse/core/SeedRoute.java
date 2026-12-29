package elytraverse.core;

import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BiFunction;
import java.util.function.IntPredicate;

/** Bounded, disposable searches. No sampled cells escape to the pilot. */
public final class SeedRoute {
    private static final int MAX_COLUMNS = 2048;
    private static final int CORRECTED_COLUMNS = 384;
    private static final int LIMIT = 30_000_000;
    public static final int MIN_DISTANCE = 96;
    static final int HORIZON = 384;
    private static final int LIFT = 4;
    static final Block ROCK = new Block(Shape.SOLID, "");

    private SeedRoute() {}

    public record Result(String status, List<Cruise.Passage> hints, int columns) {
        public static Result empty(String status) {
            return new Result(status, List.of(), 0);
        }
    }

    /** Client-side scheduling for one flight, independent of the seed and the worker. */
    public static final class Window {
        private final Vec goal;
        private int remaining = 24;
        private Vec origin;
        private int started;

        public Window(Vec goal) {
            this.goal = goal;
        }

        public boolean reserve(Vec position, int tick) {
            if (remaining == 0 || goal.add(position.scale(-1)).horizontal() <= Corridor.RANGE) return false;
            if (origin != null && (tick - started < 32 || Guidance.dist(position, origin) < 48)) return false;
            origin = position;
            started = tick;
            remaining--;
            return true;
        }

        // Cruise only considers hints within 24 blocks of their origin.
        // Discard delayed advice instead of re-anchoring it on a different floor.
        public boolean stale(Vec position, int tick) {
            return origin == null || tick - started >= 20 || Guidance.dist(position, origin) > 24
                    || goal.add(position.scale(-1)).horizontal() <= Corridor.RANGE;
        }
    }

    // A visible landing is eligible only after local complete-route and
    // rolling trials have failed. Short trips still need a complete proof.
    public static boolean useful(Terrain map, Vec from, Vec goal) {
        return useful(map, from, goal, false);
    }

    public static boolean useful(Terrain map, Vec from, Vec goal, boolean retryVisible) {
        double distance = goal.add(from.scale(-1)).horizontal();
        if (distance < MIN_DISTANCE) return false;
        boolean visible = distance <= Corridor.RANGE
                && map.at((int) floor(goal.x()), (int) ceil(goal.y()) - 1, (int) floor(goal.z())).shape() != Shape.UNKNOWN;
        return (!visible || retryVisible) && Corridor.enclosed(map, from, goal, distance, true, visible);
    }

    public static List<Cruise.Passage> predict(Vec from, Vec goal, int bottom, int top,
            BiFunction<Integer, Integer, IntPredicate> air) {
        return search(from, goal, bottom, top, air, false).hints();
    }

    public static Result search(Vec from, Vec goal, int bottom, int top,
            BiFunction<Integer, Integer, IntPredicate> air, boolean airborne) {
        return search(from, goal, bottom, top, air, airborne, null);
    }

    public static Result search(Vec from, Vec goal, int bottom, int top,
            BiFunction<Integer, Integer, IntPredicate> air, boolean airborne, SeedSnapshot samples) {
        var delta = goal.add(from.scale(-1));
        double distance = delta.horizontal();
        if (distance < MIN_DISTANCE) return Result.empty("SHORT");
        var bounds = new Box(new Cell(-LIMIT, bottom, -LIMIT), new Cell(LIMIT, top, LIMIT));
        var columns = new HashMap<Column, IntPredicate>();
        int lift = airborne ? 0 : LIFT;
        var measured = samples == null ? null : new Terrain(bounds, c -> {
            var block = measuredBlock(samples, c, from);
            return block == null ? Block.UNKNOWN : block;
        });
        if (measured != null && !openAbove(measured, from, lift)) return Result.empty("START_BLOCKED");
        // If base noise already misses the observed cave entrance, bound
        // speculative detours more tightly so a local exit can still return
        // during preflight. Reuse the diagnostic column in the same budget.
        int budget = MAX_COLUMNS;
        if (measured != null && !airborne) {
            var origin = new Column((int) floor(from.x()), (int) floor(from.z()));
            var first = air.apply(origin.x(), origin.z());
            columns.put(origin, first);
            for (int h = 0; h <= LIFT; h++)
                if (!first.test((int) floor(from.y()) + h)) budget = CORRECTED_COLUMNS;
        }
        int limit = budget;
        var map = new Terrain(bounds, c -> {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            // Quantize horizontally only. Align to the departure column to
            // avoid shifting a narrow opening underneath the starting point.
            var key = new Column(sample(c.x(), from.x()), sample(c.z(), from.z()));
            if (samples != null) {
                var local = samples.at(c, key);
                if (local != null) return local;
            }
            var column = columns.get(key);
            if (column == null) {
                if (columns.size() >= limit || abs(key.x()) > LIMIT || abs(key.z()) > LIMIT)
                    return Block.UNKNOWN;
                column = air.apply(key.x(), key.z());
                columns.put(key, column);
            }
            return column.test(c.y()) ? Block.AIR : ROCK;
        });
        boolean partial = distance > HORIZON;
        // A glider already occupies the search layer. Lifting it again can
        // place the search on the other side of a thin roof.
        if (!openAbove(map, from, lift)) return new Result("START_BLOCKED", List.of(), columns.size());
        // An unloaded destination is not an air column. Stop short and
        // search for an intermediate direction instead of a landing.
        if (!partial && samples != null && map.at((int) floor(goal.x()), (int) floor(goal.y()),
                (int) floor(goal.z())).shape() == Shape.UNKNOWN) partial = true;
        if (!partial && !openAbove(map, goal, LIFT)) return new Result("GOAL_BLOCKED", List.of(), columns.size());
        var start = from.withY(from.y() + lift);
        var toward = start.add(delta.scale(min(1, HORIZON / distance)));
        if (airborne && !partial) toward = goal.withY(goal.y() + LIFT);
        var hints = Corridor.predictedPassages(map, from, start, toward, partial);
        if (hints.isEmpty() && measured != null && !airborne) {
            // A carved cave may never join the base-noise route. Try one
            // shorter frontier using just the measured grid, never a gap
            // inferred through solid or unobserved terrain.
            var exit = start.add(delta.scale(68 / distance));
            hints = Corridor.predictedPassages(measured, from, start, exit, true);
            if (!hints.isEmpty()) return new Result("LOCAL", hints, columns.size());
        }
        String status = !hints.isEmpty() ? "READY" : columns.size() >= limit ? "COLUMN_LIMIT" : "NO_ROUTE";
        return new Result(status, hints, columns.size());
    }

    private static Block measuredBlock(SeedSnapshot samples, Cell c, Vec from) {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
        return samples.at(c, new Column(sample(c.x(), from.x()), sample(c.z(), from.z())));
    }

    // A thin partition may separate the departure or landing from the search layer.
    private static boolean openAbove(Terrain map, Vec point, int lift) {
        int x = (int) floor(point.x()), y = (int) floor(point.y()), z = (int) floor(point.z());
        for (int h = 0; h <= lift; h++)
            if (map.at(x, y + h, z) != Block.AIR) return false;
        return true;
    }

    private static int sample(int value, double origin) {
        int base = (int) floor(origin);
        return base + 4 * floorDiv(value - base + 2, 4);
    }
}
