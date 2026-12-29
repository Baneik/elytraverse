package elytraverse.client;

import elytraverse.core.Terrain.Cell;
import elytraverse.core.Vec;

import java.util.HashSet;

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

    // The destination gallery is offset in both axes. The cheapest entrance
    // passes under three low blocks before turning into the gallery.
    private static WallHint offset(int start, boolean straight, Cell hazard) {
        var reads = new HashSet<Cell>();
        return WallHint.find(FEET, GOAL, c -> {
            if (!reads.add(c) || reads.size() > 8192) throw new AssertionError("unbounded survey");
            if (c.equals(hazard)) return OTHER;
            if (c.y() < 64) return ROCK;
            if (c.z() == 0 && (c.x() <= 0 || straight && c.x() >= 6)) return AIR;
            if (c.x() == 3 && (c.z() >= start || c.y() == 64)) return AIR;
            return ROCK;
        });
    }

    private static void connections() {
        var corner = new Cell(3, 64, 0);
        var cut = offset(3, false, null);
        if (cut == null || !cut.first().equals(new Cell(1, 64, 0)) || !corner.equals(cut.bend())
                || !cut.last().equals(new Cell(3, 64, 2)) || cut.blocks() != 7)
            throw new AssertionError("one bend through a thinner opening " + cut);
        if (!cut.equals(offset(3, true, null))) throw new AssertionError("prefer fewer blocks over a straight cut");
        if (offset(4, false, null) == null || offset(5, false, null) != null)
            throw new AssertionError("both arms share the six-column limit");
        if (offset(3, false, new Cell(2, 65, 1)) != null)
            throw new AssertionError("hazard on the inside of a turn");

        var pocket = WallHint.find(FEET, GOAL, c -> {
            if (c.y() < 64) return ROCK;
            boolean room = c.x() >= 3 && c.x() <= 4 && c.z() >= 0 && c.z() <= 1;
            return room || c.x() <= 0 && c.z() == 0 ? AIR : ROCK;
        });
        if (pocket != null) throw new AssertionError("sealed two-by-two pocket");
    }

    static void run() {
        connections();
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
