package elytraverse.core;

import static elytraverse.core.Guidance.dist;
import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

import java.util.*;

/** A bounded geometric fallback. Flight dynamics and landing still require a trial. */
final class Maze {
    // A three-cell-wide passage contains a lattice coordinate on every axis.
    // Use the same lattice from both ends, including at negative coordinates.
    private static final int STEP = 3;
    private static final int EXPANSIONS = 3600;
    private static final int SHORTCUT = 6;
    private static final double MARGIN = .1;
    private static final int LENGTH = 2 * Corridor.RANGE;
    private static final int[][] AXES = {
        {1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}
    };

    private final Terrain map;
    private final int weight;
    private int reads = 100_000;

    private Maze(Terrain map, double distance) {
        this.map = map;
        // Spend more of the fixed budget on local detours for short trips.
        // Longer routes need both fronts to make faster progress.
        weight = distance <= 128 ? 3 : 6;
    }

    static List<Vec> find(Terrain map, Vec start, Vec goal) {
        return find(map, start, goal, true);
    }

    static List<Vec> find(Terrain map, Vec start, Vec goal, boolean continueOnOverlap) {
        double distance = dist(start, goal);
        if (distance == 0 || distance > LENGTH) return List.of();
        return new Maze(map, distance).search(start, goal, continueOnOverlap);
    }

    enum Scale { LOCAL, BROAD }

    static Maze smoother(Terrain map) {
        // Both retries share this one allowance and the departure snapshot.
        var maze = new Maze(map, 0);
        maze.reads = 16_000;
        return maze;
    }

    // Retry a failed flight through the same passage. A clear straight
    // sweep can hug a wall or place a bend too close to a low ceiling.
    List<Vec> smooth(List<Vec> points, Scale scale) {
        // On a longer arc, spaced-out samples let a turn begin earlier
        // and avoid steering towards every small recess in the wall.
        int spacing = scale == Scale.LOCAL ? 4 : 8;
        int radius = scale == Scale.LOCAL ? 4 : 6;
        return adjust(points, spacing, radius, Double.POSITIVE_INFINITY);
    }

    // A tall shaft needs the full width of its entrance while climbing.
    // Wait until the route turns out of the shaft to round off the bends.
    static List<Vec> gates(Terrain map, List<Vec> points) {
        if (points.size() < 3 || points.size() > LENGTH
                || points.getLast().y() - points.getFirst().y() <= 36) return List.of();
        double climb = 0;
        for (int i = 1; i < points.size(); i++) {
            var delta = points.get(i).add(points.get(i - 1).scale(-1));
            climb = delta.y() >= delta.horizontal() ? climb + delta.y() : 0;
            if (climb >= 24) return smoother(map).adjust(points, STEP, 6, points.get(i).y());
        }
        return List.of();
    }

    private List<Vec> adjust(List<Vec> points, int spacing, int radius, double shaft) {
        if (reads <= 0 || points.size() < 2 || points.size() > LENGTH) return List.of();
        var path = new ArrayList<Vec>();
        path.add(points.getFirst());
        double length = 0;
        for (int i = 1; i < points.size(); i++) {
            var a = path.getLast();
            var b = points.get(i);
            double span = dist(a, b);
            length += span;
            if (length > LENGTH) return List.of();
            // Keep the original corners and sample the long shortcuts too.
            int n = max(1, (int) round(span / spacing));
            for (int j = 1; j < n; j++) path.add(a.add(b.add(a.scale(-1)).scale((double) j / n)));
            path.add(b);
        }

        boolean moved = false;
        length = 0;
        for (int i = 1; i < path.size(); i++) {
            var a = path.get(i - 1);
            var b = path.get(i);
            if (i + 1 < path.size()) {
                var c = path.get(i + 1);
                // Balance wall clearance with straightening the turn. The
                // axis probes are only a hint: sweep both new edges in full.
                var center = center(b, radius);
                var q = center.scale(.5).add(a.add(c).scale(.25));
                if (Double.isFinite(shaft)) {
                    q = center.add(b).scale(.5);
                    var axis = c.add(a.scale(-1));
                    if (b.y() >= shaft && axis.y() < axis.horizontal() * .5) {
                        // Align the exit with the next passage. Keep an
                        // eighth of the bend plus its clearance correction.
                        var bend = a.add(c).scale(.5).add(b.scale(-1));
                        q = q.add(bend.scale(.875));
                        if (points.getLast().add(b.scale(-1)).horizontal() < 12)
                            q = q.withY(q.y() + 2);
                    }
                }
                if (dist(b, q) > .1 && link(a, q) && link(q, c)) {
                    path.set(i, q);
                    length += dist(a, q);
                    moved = true;
                    continue;
                }
            } else if (Double.isFinite(shaft)) {
                // A late burnout above a low approach can leave too little
                // height to brake. Raise only the airborne aim, never the pad.
                var higher = b.withY(b.y() + STEP);
                if (!link(b, higher)) return List.of();
                path.set(i, higher);
                b = higher;
                moved = true;
            }
            if (!link(a, b)) return List.of();
            length += dist(a, b);
        }
        return moved && length <= LENGTH ? List.copyOf(path) : List.of();
    }

    private Vec center(Vec p, int radius) {
        int x = (int) floor(p.x()), y = (int) floor(p.y() + GLIDING / 2), z = (int) floor(p.z());
        var q = point(new Cell(x, y, z));
        for (var axis : AXES) {
            int i = 1;
            while (i <= radius && air(x + axis[0] * i, y + axis[1] * i, z + axis[2] * i)) i++;
            q = q.add(new Vec(axis[0], axis[1], axis[2]).scale((i - 1) * .5));
        }
        return q;
    }

    private static Vec point(Cell p) {
        return new Vec(p.x() + .5, p.y() + (1 - GLIDING) / 2, p.z() + .5);
    }

    private record Node(Cell cell, Node parent, double cost, double key) {}

    private final class Front {
        final Vec target;
        final Map<Cell, Node> best = new HashMap<>();
        final Set<Cell> closed = new HashSet<>();
        final PriorityQueue<Node> queue = new PriorityQueue<>(Comparator.comparingDouble(Node::key));

        Front(Vec target) {
            this.target = target;
        }

        void offer(Cell p, Node parent, double cost) {
            var old = best.get(p);
            if (old != null && old.cost <= cost) return;
            var node = new Node(p, parent, cost, cost + weight * dist(point(p), target));
            best.put(p, node);
            queue.add(node);
        }
    }

    private boolean air(int x, int y, int z) {
        return --reads >= 0 && map.at(x, y, z).shape() == Shape.AIR;
    }

    // A mathematically tangent corner can block after a leg is split at a
    // different arc length. Leave lateral and vertical room for the cut.
    private boolean link(Vec from, Vec to) {
        if (!sweep(from, to, GLIDING)) return false;
        var delta = to.add(from.scale(-1));
        double span = delta.horizontal();
        if (span == 0) return true;
        var side = new Vec(-delta.z(), 0, delta.x()).scale(MARGIN / span);
        return offset(from, to, side) && offset(from, to, side.scale(-1));
    }

    private boolean offset(Vec from, Vec to, Vec side) {
        var shift = side.withY(-MARGIN);
        return sweep(from.add(shift), to.add(shift), GLIDING + 2 * MARGIN);
    }

    // Reserve the full voxel bounding box of each short sweep. A long
    // diagonal must neither allocate nor scan a large enclosing volume.
    private boolean sweep(Vec from, Vec to, double body) {
        var delta = to.add(from.scale(-1));
        int n = max(1, (int) ceil(dist(from, to) / STEP));
        var p = from;
        for (int i = 1; i <= n; i++) {
            var q = i == n ? to : from.add(delta.scale((double) i / n));
            int width = (int) (floor(max(p.x(), q.x()) + HALF_WIDTH) - floor(min(p.x(), q.x()) - HALF_WIDTH)) + 1;
            int depth = (int) (floor(max(p.z(), q.z()) + HALF_WIDTH) - floor(min(p.z(), q.z()) - HALF_WIDTH)) + 1;
            int height = (int) (floor(max(p.y(), q.y()) + body) - floor(min(p.y(), q.y()))) + 2;
            reads -= width * depth * height;
            if (reads < 0 || map.sweep(p, q.add(p.scale(-1)), body, null).kind() != Kind.CLEAR)
                return false;
            p = q;
        }
        return true;
    }

    // Attach off-grid endpoints to nearby air, without snapping through
    // floors or turning a blocked endpoint into a passable lattice point.
    private Front seed(Vec p, Vec target) {
        var front = new Front(target);
        int x = floorDiv((int) floor(p.x() - .5), STEP) * STEP;
        // A cave snapshot stores its lowest layer at zero. Align the live
        // lattice to the same layer, including worlds beginning below zero.
        int y = map.bottom() + floorDiv((int) floor(p.y() - (1 - GLIDING) / 2) - map.bottom(), STEP) * STEP;
        int z = floorDiv((int) floor(p.z() - .5), STEP) * STEP;
        for (int i = 0; i < 8; i++) {
            var c = new Cell(x + (i & 1) * STEP, y + (i >> 1 & 1) * STEP, z + (i >> 2) * STEP);
            var q = point(c);
            if (air(c.x(), c.y(), c.z()) && link(p, q)) front.offer(c, null, dist(p, q));
        }
        return front;
    }

    private boolean wide(int x, int y, int z) {
        for (var axis : AXES)
            if (!air(x + axis[0], y + axis[1], z + axis[2])) return false;
        return true;
    }

    private List<Vec> search(Vec start, Vec goal, boolean continueOnOverlap) {
        var forward = seed(start, goal);
        var reverse = seed(goal, start);
        var side = forward;
        var other = reverse;
        int limit = EXPANSIONS;
        for (int i = 0; i < limit && reads > 0;) {
            var node = side.queue.poll();
            if (node == null) break;
            var p = node.cell;
            if (side.best.get(p) != node) continue;
            side.closed.add(p);
            i++;
            var meet = other.best.get(p);
            if (meet != null)
                return side == forward ? join(start, node, meet, goal) : join(start, meet, node, goal);
            // Axis edges join voxel centers. The gliding body fits entirely
            // inside the traversed cells, so checking every cell suffices.
            for (var axis : AXES) {
                int x = axis[0], y = axis[1], z = axis[2];
                var next = new Cell(p.x() + x * STEP, p.y() + y * STEP, p.z() + z * STEP);
                if (side.closed.contains(next)) continue;
                var old = side.best.get(next);
                double cost = node.cost + (y == 0 ? STEP : STEP + 1);
                if (old != null && old.cost <= cost) continue;
                if (!air(next.x(), next.y(), next.z()) || !air(p.x() + x, p.y() + y, p.z() + z)
                        || !air(next.x() - x, next.y() - y, next.z() - z)) continue;
                if (!wide(next.x(), next.y(), next.z())) cost += 6 * STEP;
                side.offer(next, node, cost);
            }
            // The first shared cell can be a tight squeeze. Give the queues
            // one chance to settle a better crossing in the usual priority
            // order, only if they overlap and within the same read budget.
            if (continueOnOverlap && i == EXPANSIONS && reads > 0
                    && !Collections.disjoint(forward.best.keySet(), reverse.best.keySet()))
                limit += EXPANSIONS / 8;
            var swap = side;
            side = other;
            other = swap;
        }
        return List.of();
    }

    private List<Vec> join(Vec start, Node a, Node b, Vec goal) {
        var path = new ArrayList<Vec>();
        for (var n = a; n != null; n = n.parent) path.add(point(n.cell));
        if (!start.equals(path.getLast())) path.add(start);
        Collections.reverse(path);
        for (var n = b.parent; n != null; n = n.parent) path.add(point(n.cell));
        if (!goal.equals(path.getLast())) path.add(goal);

        // Retain the verified axis edges whenever a shortcut clips a corner.
        var result = new ArrayList<Vec>();
        result.add(start);
        double length = 0;
        for (int i = 0; i + 1 < path.size();) {
            int j = i + 1;
            while (j + 1 < path.size() && j < i + SHORTCUT && link(path.get(i), path.get(j + 1))) j++;
            length += dist(path.get(i), path.get(j));
            if (length > LENGTH) return List.of();
            result.add(path.get(j));
            i = j;
        }
        return List.copyOf(result);
    }
}
