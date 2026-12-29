package elytraverse.client;

import elytraverse.core.Terrain.Cell;
import elytraverse.core.Vec;

import static java.lang.Math.*;

import java.util.*;
import java.util.function.Function;

/** A local, level walking connection for the player to inspect after landing. */
public record WallHint(Cell first, Cell last, int blocks) {
    public enum Material { AIR, ROCK, OTHER }

    private static final int RADIUS = 16, LENGTH = 6;
    private static final int[] DX = {1, 0, -1, 0}, DZ = {0, 1, 0, -1};

    private static Cell step(Cell from, int direction, int n) {
        return new Cell(from.x() + n * DX[direction], from.y(), from.z() + n * DZ[direction]);
    }

    private static double distance(Cell cell, Vec goal) {
        return hypot(cell.x() + .5 - goal.x(), cell.z() + .5 - goal.z());
    }

    public static WallHint find(Vec feet, Vec goal, Function<Cell, Material> read) {
        // Leave room for the local survey inside Terrain.Cell's coordinate bounds.
        if (abs(feet.x()) > 30_000_000 || abs(feet.y()) > 30_000_000 || abs(feet.z()) > 30_000_000)
            return null;
        double support = rint(feet.y());
        if (!FlightMonitor.atLandingHeight(feet.y(), support)) return null;
        var origin = new Cell((int) floor(feet.x()), (int) support, (int) floor(feet.z()));
        var view = new View(read);
        if (!view.stand(origin)) return null;
        // Finish the flood first so a pillar with an easy walk around it
        // cannot win a shortest-wall comparison.
        var reached = new LinkedHashSet<Cell>();
        var queue = new ArrayDeque<Cell>();
        reached.add(origin);
        queue.add(origin);
        while (!queue.isEmpty()) {
            var p = queue.remove();
            for (int dir = 0; dir < 4; dir++) {
                var q = step(p, dir, 1);
                if (abs(q.x() - origin.x()) + abs(q.z() - origin.z()) > RADIUS + LENGTH + 1
                        || reached.contains(q) || !view.stand(q)) continue;
                reached.add(q);
                queue.add(q);
            }
        }

        WallHint best = null;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (var p : reached) {
            if (abs(p.x() - origin.x()) + abs(p.z() - origin.z()) > RADIUS) continue;
            for (int dir = 0; dir < 4; dir++) {
                var first = step(p, dir, 1);
                if (reached.contains(first) || distance(first, goal) >= distance(p, goal)) continue;
                int blocks = 0;
                for (int i = 1; i <= LENGTH + 1; i++) {
                    var q = step(p, dir, i);
                    int cost = view.cost(q);
                    if (cost < 0) break;
                    if (cost > 0) {
                        blocks += cost;
                        if (best != null && blocks > best.blocks) break;
                        continue;
                    }
                    double left = distance(q, goal);
                    if (blocks > 0 && !reached.contains(q) && left < distance(origin, goal)
                            && view.stand(step(q, dir, 1))
                            && (best == null || blocks < best.blocks || blocks == best.blocks && left < bestDistance)) {
                        best = new WallHint(first, step(p, dir, i - 1), blocks);
                        bestDistance = left;
                    }
                    break;
                }
            }
        }
        return best;
    }

    private static final class View {
        private final Map<Cell, Material> seen = new HashMap<>();
        private final Function<Cell, Material> read;

        View(Function<Cell, Material> read) {
            this.read = read;
        }

        private Material at(Cell c, int dy) {
            return seen.computeIfAbsent(new Cell(c.x(), c.y() + dy, c.z()), read);
        }

        private boolean stand(Cell c) {
            return at(c, 0) == Material.AIR && at(c, 1) == Material.AIR && cost(c) == 0;
        }

        // The player also stands at the entrance and walks clear of the exit.
        // Check their surroundings as strictly as the cells being excavated.
        private int cost(Cell c) {
            if (at(c, -1) != Material.ROCK) return -1;
            // A short air gap leaves the walkway exposed to the block above it.
            if (at(c, 2) == Material.AIR && at(c, 3) == Material.OTHER) return -1;
            int blocks = 0;
            for (int y = 0; y <= 2; y++) {
                var material = at(c, y);
                if (material == Material.OTHER) return -1;
                for (int dir = 0; dir < 4; dir++) {
                    if (at(step(c, dir, 1), y) == Material.OTHER) return -1;
                }
                if (y < 2 && material == Material.ROCK) blocks++;
            }
            return blocks;
        }
    }
}
