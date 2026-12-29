package elytraverse.core;

import static elytraverse.core.Guidance.dist;
import static java.lang.Math.*;

import java.util.*;

/** Bounded, flight-local graph of observed positions and untried exits. */
final class Exploration {
    private static final int MAX_MARKS = 48;
    static final int MAX_RETURNS = 3;
    private static final int SPACING = 16;
    private static final int LEG = 64;
    private static final int STEP = 4, WIDTH = 33, HEIGHT = 13;
    private enum Link { FLOWN, REVERSE, JOIN }

    private static final class Mark {
        final Vec position;
        final List<Vec> exits = new ArrayList<>();
        final Map<Mark, Link> links = new LinkedHashMap<>();

        Mark(Vec position) {
            this.position = position;
        }

        void flewTo(Mark next) {
            if (this == next) return;
            links.put(next, Link.FLOWN);
            if (next.links.get(this) != Link.FLOWN) next.links.put(this, Link.REVERSE);
        }
    }

    private record Path(Mark at, Path previous, double distance, double unflown) {}

    private final List<Mark> marks = new ArrayList<>();
    private Mark current, fork;
    private final List<Mark> route = new ArrayList<>();
    private final List<Vec> retired = new ArrayList<>();
    private final List<Cruise.Passage> learned = new ArrayList<>();
    private int returns;
    private int nextMark, deadline;
    private Vec exit, alternate;
    private boolean outbound;
    private Vec checkpoint;
    private double probeDistance;
    private int checkpointTick, checkpointRockets, nextProbe;

    boolean active() {
        return exit != null;
    }

    List<Cruise.Passage> learned() {
        return List.copyOf(learned);
    }

    String phase() {
        return outbound ? "BRANCH" : "RETURN";
    }

    void observe(Vec p) {
        observe(null, p);
    }

    private static boolean clear(Terrain map, Vec a, Vec b) {
        return map.sweep(a, b.add(a.scale(-1)), Terrain.GLIDING, null).kind() == Terrain.Kind.CLEAR;
    }

    void observe(Terrain map, Vec p) {
        if (active()) return;
        for (var mark : marks)
            if (!mark.exits.isEmpty())
                mark.exits.removeIf(q -> sameOpening(p, q) && (map == null || clear(map, p, q)));
        if (current != null && dist(p, current.position) < SPACING) return;
        if (marks.size() == MAX_MARKS) {
            var oldest = marks.remove(marks.getFirst() == current ? 1 : 0);
            for (var neighbor : oldest.links.keySet()) neighbor.links.remove(oldest);
            oldest.links.clear();
        }
        var next = new Mark(p);
        if (current != null) current.flewTo(next);
        // Join at most one earlier visit in the same open space. Proximity
        // across a wall, another floor or an unloaded seam proves nothing.
        if (map != null) {
            Mark nearest = null;
            double gap = SPACING;
            for (var mark : marks) {
                double d = dist(p, mark.position);
                if (mark == current || d >= gap || !clear(map, p, mark.position)) continue;
                nearest = mark;
                gap = d;
            }
            if (nearest != null) {
                next.links.put(nearest, Link.JOIN);
                nearest.links.put(next, Link.JOIN);
            }
        }
        marks.add(next);
        current = next;
    }

    // Sample a vertical section across the selected frontier. Multiple
    // cells in one opening must not masquerade as independent escape routes.
    void discover(Terrain map, Vec from, Vec goal, Corridor route) {
        if (active() || !route.frontier() || returns >= MAX_RETURNS) return;
        observe(map, from);
        var end = route.endpoint();
        var axis = end.add(from.scale(-1));
        if (axis.horizontal() < 32) return;
        var across = new Vec(-axis.z(), 0, axis.x()).scale(STEP / axis.horizontal());
        var cells = new boolean[WIDTH * HEIGHT];
        for (int i = 0; i < cells.length; i++) {
            var q = end.add(across.scale(i % WIDTH - WIDTH / 2))
                    .withY(end.y() + STEP * (i / WIDTH - HEIGHT / 2));
            cells[i] = shape(map, q) == Terrain.Shape.AIR;
        }
        var candidates = new ArrayList<Vec>();
        var queue = new int[cells.length];
        for (int i = 0; i < cells.length; i++) {
            if (!cells[i]) continue;
            int x = 0, y = 0;
            boolean selected = false;
            int size = 1;
            queue[0] = i;
            cells[i] = false;
            // Mark on enqueue so the fixed-size queue holds each cell once.
            for (int j = 0; j < size; j++) {
                int k = queue[j];
                selected |= k == cells.length / 2;
                x += k % WIDTH;
                y += k / WIDTH;
                if (k % WIDTH > 0) size = enqueue(cells, queue, size, k - 1);
                if (k % WIDTH + 1 < WIDTH) size = enqueue(cells, queue, size, k + 1);
                if (k >= WIDTH) size = enqueue(cells, queue, size, k - WIDTH);
                if (k + WIDTH < cells.length) size = enqueue(cells, queue, size, k + WIDTH);
            }
            if (selected || size < 4) continue;
            var center = end.add(across.scale((double) x / size - WIDTH / 2))
                    .withY(end.y() + STEP * ((double) y / size - HEIGHT / 2));
            if (sameOpening(end, center) || shape(map, center) != Terrain.Shape.AIR) continue;
            candidates.add(center);
        }
        candidates.sort(Comparator.comparingDouble(q -> dist(from, q) + dist(q, goal)));
        var mark = current;
        int probes = 0;
        for (var q : candidates) {
            if (mark.exits.size() >= 2 || probes >= 2) break;
            if (retired(q) || mark.exits.stream().anyMatch(v -> sameOpening(v, q))) continue;
            // Don't invent a junction between parallel tunnels through a wall.
            probes++;
            if (Corridor.branch(map, mark.position, q)) mark.exits.add(q);
        }
    }

    // Two sampled floors can share an X/Z column inside the trail spacing.
    // Keep the full 10-block arrival radius accepted by the prefix trial.
    private static boolean sameOpening(Vec a, Vec b) {
        return abs(a.y() - b.y()) < 10 && dist(a, b) < SPACING;
    }

    private boolean retired(Vec point) {
        return retired.stream().anyMatch(v -> sameOpening(v, point));
    }

    private static int enqueue(boolean[] cells, int[] queue, int size, int index) {
        if (cells[index]) {
            cells[index] = false;
            queue[size++] = index;
        }
        return size;
    }

    private static Terrain.Shape shape(Terrain map, Vec p) {
        return map.at((int) floor(p.x()), (int) floor(p.y()), (int) floor(p.z())).shape();
    }

    // Track actual displacement through a room, independent of the current
    // guide. Crossing a chunk boundary can repeatedly replace the guide.
    boolean stalled(Replay.Frame frame, Vec goal) {
        var p = frame.position();
        if (checkpoint == null || dist(checkpoint, p) >= 2 * SPACING
                || dist(checkpoint, goal) - dist(p, goal) >= SPACING) {
            checkpoint = p;
            checkpointTick = frame.tick();
            checkpointRockets = frame.requested();
            probeDistance = 0;
        }
        return frame.tick() >= nextProbe && frame.tick() - checkpointTick >= 72
                && frame.requested() - checkpointRockets >= 2;
    }

    // A distant cross-section can be a single connected opening despite a
    // nearby bottleneck. Try a different floor or bearing in the current room.
    // These points are only candidates for Cruise's ordinary waypoint trials.
    boolean breakLoop(Terrain map, Replay.Frame frame, Vec goal, int rockets, int ticks) {
        if (active() || returns >= MAX_RETURNS || rockets < 3 || ticks < 120 || current == null) return false;
        nextProbe = frame.tick() + 24;
        // A coast can recover between probes before reaching the next checkpoint.
        // Defer one retry while it closes at least half the spacing to the goal.
        double previous = probeDistance;
        probeDistance = dist(frame.position(), goal);
        if (previous - probeDistance >= SPACING / 2) return false;
        if (begin(map, frame, goal, rockets, ticks, false)) return true;
        var p = frame.position();
        var delta = goal.add(p.scale(-1));
        if (delta.horizontal() < 2 * SPACING || !obstructed(map, p, goal, false)) return false;
        var along = delta.withY(0).scale(2 * SPACING / (sqrt(2) * delta.horizontal()));
        var across = new Vec(-along.z(), 0, along.x());
        var candidates = new ArrayList<Vec>();
        int probes = 0;
        search:
        for (int lift : new int[] {12, 0, -12}) {
            double y = p.y() + (delta.y() < 0 ? -lift : lift);
            for (int side : new int[] {1, -1}) {
                var q = p.add(along).add(across.scale(side)).withY(y);
                if (dist(p, q) + dist(q, goal) + 80 > ticks || shape(map, q) != Terrain.Shape.AIR
                        || retired(q) || marks.stream().anyMatch(m -> sameOpening(m.position, q))) continue;
                if (Corridor.branch(map, p, q)) candidates.add(q);
                if (++probes >= 4 || candidates.size() == 2) break search;
            }
        }
        if (candidates.isEmpty()) return false;
        fork = current;
        outbound = true;
        exit = candidates.getFirst();
        alternate = candidates.size() == 2 ? candidates.getLast() : null;
        retired.add(exit);
        returns++;
        deadline = frame.tick() + 120;
        return true;
    }

    // A failed lattice search alone (including exhaustion or an unloading
    // chunk) cannot establish a dead end. Require a real obstruction ahead.
    private static boolean obstructed(Terrain map, Vec p, Vec goal, boolean early) {
        var delta = goal.add(p.scale(-1)).withY(0);
        double distance = delta.horizontal();
        if (distance < 1) return false;
        for (int k = 1; k <= min(distance, 152); k++) {
            var q = p.add(delta.scale(k / distance));
            var shape = shape(map, q);
            if (shape == Terrain.Shape.UNKNOWN) return false;
            if (shape == Terrain.Shape.AIR) continue;
            if (!early) return true;
            // Leave room to reverse before the normal refresh distance. A
            // single obstacle, low gate or unloaded column must not trigger it.
            var across = new Vec(-delta.z(), 0, delta.x()).scale(1 / distance);
            for (int x = -24; x <= 24; x += STEP)
                for (int y = -20; y <= 20; y += STEP)
                    if (shape(map, q.add(across.scale(x)).withY(q.y() + y)) != Terrain.Shape.SOLID)
                        return false;
            return true;
        }
        return false;
    }

    // The graph only ranks alternatives. Even a previously flown link must
    // be rebuilt and tested from the actual velocity before it can be used.
    private Map<Mark, Path> paths(Terrain map, Vec p) {
        var order = Comparator.comparingDouble(Path::distance).thenComparingDouble(Path::unflown);
        var queue = new PriorityQueue<>(order);
        var best = new HashMap<Mark, Path>();
        var root = new Path(current, null, dist(p, current.position), 0);
        best.put(current, root);
        queue.add(root);
        while (!queue.isEmpty()) {
            var path = queue.remove();
            if (path != best.get(path.at)) continue;
            var from = path.at.position;
            for (var edge : path.at.links.entrySet()) {
                var to = edge.getKey();
                double length = dist(from, to.position);
                var next = new Path(to, path, path.distance + length,
                        path.unflown + (edge.getValue() == Link.FLOWN ? 0 : length));
                var old = best.get(to);
                if (old != null && order.compare(old, next) <= 0) continue;
                // A junction outside the current view is still a candidate.
                // Recheck as soon as either end loads, and always before use.
                if (edge.getValue() == Link.JOIN
                        && (shape(map, from) != Terrain.Shape.UNKNOWN || shape(map, to.position) != Terrain.Shape.UNKNOWN)
                        && !clear(map, from, to.position)) continue;
                best.put(to, next);
                queue.add(next);
            }
        }
        return best;
    }

    boolean begin(Terrain map, Replay.Frame frame, Vec goal, int rockets, int ticks, boolean early) {
        if (active() || returns >= MAX_RETURNS || rockets < 3 || ticks < 120 || current == null) return false;
        var p = frame.position();
        if (marks.stream().noneMatch(mark -> !mark.exits.isEmpty()) || !obstructed(map, p, goal, early))
            return false;
        var paths = paths(map, p);
        Path best = null;
        double score = Double.POSITIVE_INFINITY, travel = 0;
        for (var mark : marks.reversed()) {
            var path = paths.get(mark);
            if (mark.exits.isEmpty() || path == null) continue;
            // A loop can bring us back inside an old fork. Do not launch
            // another return leg from a point already in the same room.
            boolean here = current.links.get(mark) == Link.JOIN && sameOpening(p, mark.position)
                    && clear(map, p, mark.position);
            if (path.distance < LEG && !here) continue;
            mark.exits.removeIf(this::retired);
            // Rank the whole detour, keeping a separate reserve for the
            // approach. Only a second exit from the chosen fork is a backup.
            Vec primary = null, backup = null;
            double estimate = Double.POSITIVE_INFINITY, longest = 0;
            for (var candidate : mark.exits) {
                double cost = path.distance + dist(mark.position, candidate);
                double total = cost + dist(candidate, goal);
                if (cost > (rockets - 1) * 72.0 || total + 80 > ticks) continue;
                var shape = shape(map, candidate);
                if (shape != Terrain.Shape.AIR && shape != Terrain.Shape.UNKNOWN) continue;
                if (total < estimate) {
                    backup = primary;
                    primary = candidate;
                    estimate = total;
                } else backup = candidate;
                longest = max(longest, cost);
            }
            double value = estimate + path.unflown * .1;
            if (value < score) {
                alternate = backup;
                travel = longest;
                score = value;
                best = path;
                exit = primary;
                outbound = here;
            }
        }
        if (best == null) return false;
        fork = best.at;
        route.clear();
        for (var path = best; path != null; path = path.previous) route.add(path.at);
        nextMark = route.size() - 1;
        fork.exits.remove(exit);
        returns++;
        retired.add(exit);
        deadline = frame.tick() + (int) ceil(2 * travel) + 60;
        return true;
    }

    boolean expired(int tick) {
        return tick >= deadline;
    }

    void cancel() {
        exit = null;
        route.clear();
    }

    boolean extendReturn(Corridor leg, Vec p) {
        return !outbound && nextMark > 0 && leg.nearFrontier(p, 18);
    }

    // Only the real aircraft can retire the return trail or cross an exit.
    boolean advance(Corridor leg, Vec p) {
        return advance(null, leg, p);
    }

    boolean advance(Terrain map, Corridor leg, Vec p) {
        if (!active() || !leg.waypoint()) return false;
        if (!leg.nearFrontier(p, SPACING) || !sameOpening(p, leg.endpoint())
                || map != null && !clear(map, p, leg.endpoint())) return false;
        if (!outbound) {
            var reached = route.get(nextMark);
            if (!reached.position.equals(leg.endpoint())) return false;
            current.flewTo(reached);
            current = reached;
            if (nextMark > 0) return false;
            // A different untried branch may still need these older visits.
            for (int i = 1; i < route.size(); i++) {
                var passed = route.get(i).position;
                retired.add(passed);
                learned.removeIf(passage -> sameOpening(passed, passage.to()));
            }
            outbound = true;
            return true;
        }
        if (leg.endpoint().equals(exit)) {
            // A local probe has no return trail and is too short to reuse
            // as a passage. It still contributes to the actual flight trace.
            if (!route.isEmpty()) learned.add(new Cruise.Passage(fork.position, p));
            exit = null;
            checkpoint = null;
            route.clear();
            observe(map, p);
            return true;
        }
        return false;
    }

    // A remembered exit may have closed or failed the flight trial. Only
    // switch at the fork, sharing the same return deadline and trial budget.
    Corridor nextAlternative(Terrain map, Vec p) {
        if (!active() || !outbound || alternate == null || retired(alternate)
                || dist(p, fork.position) >= SPACING) return null;
        exit = alternate;
        alternate = null;
        fork.exits.remove(exit);
        retired.add(exit);
        return Corridor.waypoint(map, p, exit);
    }

    Corridor next(Terrain map, Vec p) {
        if (outbound) return Corridor.waypoint(map, p, exit);
        int i = nextMark;
        double distance = dist(p, route.get(i).position);
        while (i > 0) {
            var from = route.get(i);
            var to = route.get(i - 1);
            distance += dist(from.position, to.position);
            if (distance > LEG && dist(p, from.position) >= SPACING) break;
            if (from.links.get(to) == Link.JOIN && !clear(map, from.position, to.position)) return null;
            i--;
        }
        var leg = Corridor.waypoint(map, p, route.get(i).position);
        if (leg != null) nextMark = i;
        return leg;
    }
}
