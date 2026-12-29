package elytraverse.client;

import elytraverse.core.Terrain.Cell;
import elytraverse.core.Vec;

import static elytraverse.client.WallHint.Material.*;

final class WallHazardChecks {
    private static final Vec FEET = new Vec(.5, 64, .5);
    private static final Vec GOAL = new Vec(80.5, 64, .5);

    // A one-wide gallery has no other entrance when one column is unsafe.
    private static WallHint find(Vec feet, int length, Cell hazard) {
        return WallHint.find(feet, GOAL, c -> {
            if (c.equals(hazard)) return OTHER;
            if (c.z() != 0 || c.y() < 64) return ROCK;
            if (c.x() >= 2 && c.x() < 2 + length && c.y() == 65) return ROCK;
            return AIR;
        });
    }

    static void run() {
        var full = new WallHint(new Cell(2, 64, 0), new Cell(7, 64, 0), 6);
        if (!full.equals(find(FEET, 6, null)) || find(FEET, 7, null) != null)
            throw new AssertionError("six head-height blocks at the excavation limit");

        // Include the stance before the cut and both clear columns beyond it.
        for (int x = 1; x <= 5; x++) {
            for (int z = -1; z <= 1; z++) {
                for (int y = z == 0 ? 63 : 64; y <= 66; y++) {
                    var hazard = new Cell(x, y, z);
                    if (find(FEET, 2, hazard) != null)
                        throw new AssertionError("unsafe walking connection at " + hazard);
                }
            }
            if (find(FEET, 2, new Cell(x, 67, 0)) != null)
                throw new AssertionError("hazard over an air gap at " + x);
        }
        if (!full.equals(find(FEET.withY(64.0001), 6, null))
                || find(FEET.withY(64.001), 6, null) != null)
            throw new AssertionError("use the same height tolerance as verified ground contact");
        if (find(new Vec(32_000_001, 64, .5), 2, null) != null
                || find(FEET.withY(-32_000_001), 2, null) != null)
            throw new AssertionError("out-of-world coordinates");
    }
}
