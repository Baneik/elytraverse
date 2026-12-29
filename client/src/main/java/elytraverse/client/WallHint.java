package elytraverse.client;

import elytraverse.core.Terrain.Cell;
import elytraverse.core.Vec;

import static java.lang.Math.*;

import java.util.*;
import java.util.function.Function;

/** A local, level walking connection for the player to inspect after landing. */
public record WallHint(Cell first, Cell last, int blocks, Cell bend) {
    public enum Material { AIR, ROCK, OTHER }

    private static final int RADIUS = 16, LENGTH = 6;
    private static final int MIN_EXIT_AREA = 8, READ_LIMIT = 8192;
    private static final int[] DX = {1, 0, -1, 0}, DZ = {0, 1, 0, -1};

    public WallHint(Cell first, Cell last, int blocks) {
        this(first, last, blocks, null);
    }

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
        var view = new View(read, goal);
        if (!view.stand(origin)) return null;
        // Finish the flood first so a pillar with an easy walk around it
        // cannot win a shortest-wall comparison.
        view.flood(origin, view.reached, RADIUS + LENGTH + 1, Integer.MAX_VALUE);
        double initial = distance(origin, goal);
        for (var p : view.reached) {
            if (abs(p.x() - origin.x()) + abs(p.z() - origin.z()) > RADIUS) continue;
            double startDistance = min(distance(p, goal), initial);
            for (int dir = 0; dir < 4; dir++) {
                var first = step(p, dir, 1);
                if (!view.reached.contains(first))
                    view.scan(first, p, dir, null, LENGTH, 0, startDistance);
            }
        }
        return view.best;
    }

    private static final class View {
        private final Map<Cell, Material> seen = new HashMap<>();
        private final Map<Cell, Integer> costs = new HashMap<>();
        private final Set<Cell> reached = new LinkedHashSet<>();
        private final Function<Cell, Material> read;
        private final Vec goal;
        private WallHint best;
        private double bestDistance;

        View(Function<Cell, Material> read, Vec goal) {
            this.read = cell -> seen.size() < READ_LIMIT ? read.apply(cell) : Material.OTHER;
            this.goal = goal;
        }

        private void flood(Cell start, Set<Cell> area, int radius, int limit) {
            var queue = new ArrayDeque<Cell>();
            area.add(start);
            queue.add(start);
            while (!queue.isEmpty()) {
                var p = queue.remove();
                for (int dir = 0; dir < 4; dir++) {
                    var q = step(p, dir, 1);
                    if (abs(q.x() - start.x()) + abs(q.z() - start.z()) > radius
                            || area.contains(q) || !stand(q)) continue;
                    area.add(q);
                    if (area.size() == limit) return;
                    queue.add(q);
                }
            }
        }

        private boolean opening(Cell exit, int dir) {
            if (reached.contains(exit) || !stand(step(exit, dir, 1))) return false;
            // Two clear columns alone can be a sealed alcove. Stop as soon
            // as the far side has a small, independently walkable area.
            var area = new HashSet<Cell>();
            flood(exit, area, MIN_EXIT_AREA - 1, MIN_EXIT_AREA);
            return area.size() >= MIN_EXIT_AREA && Collections.disjoint(area, reached);
        }

        // Enumerate straight cuts and at most one right-angle turn. Both arms
        // share the same length budget; the corner is charged only once.
        private void scan(Cell first, Cell p, int dir, Cell bend, int remaining, int blocks,
                double startDistance) {
            for (int i = 0; i <= remaining; i++) {
                var q = step(p, dir, 1);
                int extra = cost(q);
                if (extra < 0) return;
                if (extra == 0) {
                    if (i == 0) return;
                    double left = distance(q, goal);
                    if (left < startDistance && better(blocks, bend, left) && opening(q, dir)) {
                        best = new WallHint(first, p, blocks, bend);
                        bestDistance = left;
                    }
                    return;
                }
                blocks += extra;
                if (i == remaining || best != null && blocks > best.blocks) return;
                if (bend == null && i + 1 < remaining) {
                    scan(first, q, (dir + 1) % 4, q, remaining - i - 1, blocks, startDistance);
                    scan(first, q, (dir + 3) % 4, q, remaining - i - 1, blocks, startDistance);
                }
                p = q;
            }
        }

        private boolean better(int blocks, Cell bend, double left) {
            if (best == null) return true;
            if (blocks != best.blocks) return blocks < best.blocks;
            if ((bend == null) != (best.bend == null)) return bend == null;
            return left < bestDistance;
        }

        private Material at(Cell c, int dy) {
            return seen.computeIfAbsent(new Cell(c.x(), c.y() + dy, c.z()), read);
        }

        private boolean stand(Cell c) {
            return cost(c) == 0;
        }

        private int cost(Cell c) {
            return costs.computeIfAbsent(c, this::inspect);
        }

        // The player also stands at the entrance and walks clear of the exit.
        // Check their surroundings as strictly as the cells being excavated.
        private int inspect(Cell c) {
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
