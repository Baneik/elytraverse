package elytraverse.core;

import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

/** Client-thread samples only. Neither the reader nor any world object is retained. */
public final class SeedSnapshot {
    private record Strip(int bottom, Block[] cells) {
        Block at(int y) {
            int i = y - bottom;
            return i < 0 || i >= cells.length ? null : cells[i];
        }
    }

    private final Map<Column, Strip> columns = new HashMap<>();

    private SeedSnapshot() {}

    public static SeedSnapshot capture(Vec from, Vec goal, boolean airborne, Function<Cell, Block> read) {
        var samples = new SeedSnapshot();
        int x = (int) floor(from.x()), y = (int) floor(from.y()), z = (int) floor(from.z());
        var delta = goal.add(from.scale(-1));
        if (!airborne && delta.horizontal() >= SeedRoute.MIN_DISTANCE) {
            // A diagonal destination may share the last grid column but
            // stand on another floor. Preserve its exact vertical range.
            if (delta.horizontal() <= SeedRoute.HORIZON)
                samples.take((int) floor(goal.x()), (int) floor(goal.y()), (int) floor(goal.z()), 5, read);
            // Follow the dominant axis on the same four-block grid as base
            // noise. Keep full vertical resolution to preserve thin floors.
            boolean alongX = abs(delta.x()) >= abs(delta.z());
            double forward = alongX ? delta.x() : delta.z();
            double across = alongX ? delta.z() : delta.x();
            for (int i = -1; i <= 17; i++) {
                int a = (int) signum(forward) * i * 4;
                int center = 4 * (int) round(i * across / abs(forward));
                for (int b = center - 12; b <= center + 12; b += 4)
                    samples.take(x + (alongX ? a : b), y - 20, z + (alongX ? b : a), 33, read);
            }
        }
        // Up to 4,434 reads at launch, only 27 on a rolling request.
        for (int dx = -1; dx <= 1; dx++)
            for (int dz = -1; dz <= 1; dz++)
                samples.take(x + dx, airborne ? y - 1 : y, z + dz, airborne ? 3 : 5, read);
        return samples;
    }

    private void take(int x, int y, int z, int height, Function<Cell, Block> read) {
        var key = new Column(x, z);
        if (columns.containsKey(key)) return;
        var cells = new Block[height];
        for (int i = 0; i < height; i++) {
            var block = read.apply(new Cell(x, y + i, z));
            cells[i] = switch (block.shape()) {
                case AIR -> Block.AIR;
                case UNKNOWN -> Block.UNKNOWN;
                default -> SeedRoute.ROCK;
            };
        }
        columns.put(key, new Strip(y, cells));
    }

    // An unmeasured sample can use base noise. Explicit UNKNOWN is a
    // measurement and must not be replaced with speculative air.
    Block at(Cell c, Column grid) {
        var exact = columns.get(new Column(c.x(), c.z()));
        if (exact != null && exact.at(c.y()) != null) return exact.at(c.y());
        var strip = columns.get(grid);
        return strip == null ? null : strip.at(c.y());
    }
}
