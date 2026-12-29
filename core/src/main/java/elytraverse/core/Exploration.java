package elytraverse.core;

import static elytraverse.core.Guidance.dist;
import static java.lang.Math.*;

import java.util.*;

/** Bounded, flight-local stack of observed positions and untried exits. */
final class Exploration {
    private static final int MAX_MARKS = 48;
    static final int MAX_RETURNS = 3;
    private static final int SPACING = 16;
    private static final int LEG = 64;
    private static final int STEP = 4, WIDTH = 33, HEIGHT = 13;
    private record Mark(Vec position, List<Vec> exits) {}
    private final List<Mark> trail = new ArrayList<>();
    private final List<Vec> retired = new ArrayList<>();
    private final List<Cruise.Passage> learned = new ArrayList<>();
    private int returns;
    private int fork = -1, nextMark, deadline;
    private Vec exit, alternate;
    private boolean outbound;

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
        if (active()) return;
        for (var mark : trail)
            if (!mark.exits.isEmpty()) mark.exits.removeIf(q -> sameOpening(p, q));
        if (!trail.isEmpty() && dist(p, trail.getLast().position) < SPACING) return;
        if (trail.size() == MAX_MARKS) trail.removeFirst();
        trail.add(new Mark(p, new ArrayList<>()));
    }

    // Sample a vertical section across the selected frontier. Multiple
    // cells in one opening must not masquerade as independent escape routes.
    void discover(Terrain map, Vec from, Vec goal, Corridor route) {
        if (active() || !route.frontier() || returns >= MAX_RETURNS) return;
        observe(from);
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
        var mark = trail.getLast();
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

    boolean begin(Terrain map, Replay.Frame frame, Vec goal, int rockets, int ticks, boolean early) {
        if (active() || returns >= MAX_RETURNS || rockets < 3 || ticks < 120) return false;
        var p = frame.position();
        double back = 0;
        var previous = p;
        for (int i = trail.size() - 1; i >= 0; i--) {
            var mark = trail.get(i);
            back += dist(previous, mark.position);
            previous = mark.position;
            if (mark.exits.isEmpty() || back < LEG) continue;
            mark.exits.removeIf(this::retired);
            if (mark.exits.isEmpty()) continue;
            if (!obstructed(map, p, goal, early)) return false;
            // Reserve time for the approach and at least one subsequent
            // ignition. These are admission estimates, never collision proof.
            alternate = null;
            double travel = 0;
            for (var candidate : mark.exits) {
                double cost = back + dist(mark.position, candidate);
                if (cost > (rockets - 1) * 72.0 || cost + dist(candidate, goal) + 80 > ticks) continue;
                if (exit == null) exit = candidate;
                else alternate = candidate;
                travel = max(travel, cost);
            }
            if (exit == null) continue;
            fork = i;
            nextMark = trail.size() - 1;
            mark.exits.remove(exit);
            returns++;
            retired.add(exit);
            deadline = frame.tick() + (int) ceil(2 * travel) + 60;
            outbound = false;
            return true;
        }
        return false;
    }

    boolean expired(int tick) {
        return tick >= deadline;
    }

    void cancel() {
        exit = null;
    }

    boolean extendReturn(Corridor leg, Vec p) {
        return !outbound && nextMark > fork && leg.nearFrontier(p, 18);
    }

    // Only the real aircraft can retire the return trail or cross an exit.
    boolean advance(Corridor leg, Vec p) {
        if (!active() || !leg.waypoint()) return false;
        if (!outbound && nextMark == fork && leg.nearFrontier(p, SPACING)) {
            for (int i = fork + 1; i < trail.size(); i++) {
                var discarded = trail.get(i).position;
                retired.add(discarded);
                learned.removeIf(passage -> sameOpening(discarded, passage.to()));
            }
            trail.subList(fork + 1, trail.size()).clear();
            outbound = true;
            return true;
        }
        if (outbound && leg.nearFrontier(p, SPACING) && sameOpening(p, exit)) {
            learned.add(new Cruise.Passage(trail.get(fork).position, p));
            exit = null;
            observe(p);
            return true;
        }
        return false;
    }

    // A remembered exit may have closed or failed the flight trial. Only
    // switch at the fork, sharing the same return deadline and trial budget.
    Corridor nextAlternative(Terrain map, Vec p) {
        if (!active() || !outbound || alternate == null || retired(alternate)
                || dist(p, trail.get(fork).position) >= SPACING) return null;
        exit = alternate;
        alternate = null;
        trail.get(fork).exits.remove(exit);
        retired.add(exit);
        return Corridor.waypoint(map, p, exit);
    }

    Corridor next(Terrain map, Vec p) {
        if (outbound) return Corridor.waypoint(map, p, exit);
        while (nextMark > fork && dist(p, trail.get(nextMark).position) < SPACING) nextMark--;
        int i = nextMark;
        while (i > fork && dist(p, trail.get(i - 1).position) <= LEG) i--;
        nextMark = i;
        return Corridor.waypoint(map, p, trail.get(i).position);
    }
}
