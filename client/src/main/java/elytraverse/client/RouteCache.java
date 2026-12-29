package elytraverse.client;

import elytraverse.core.Cruise;
import elytraverse.core.Guidance;
import elytraverse.core.Scenario;
import elytraverse.core.Terrain.Cell;
import elytraverse.core.Vec;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/** One loaded world only. Reuse positions, never controls, collision data or a proof of safety. */
public final class RouteCache {
    private static final int MAX_TRIPS = 128;
    private static final int MAX_POINTS = 96, END_POINTS = 16;
    private static final Match MISS = new Match("NONE", List.of());

    public record Match(String source, List<Cruise.Passage> passages) {}

    private record Route(List<Cruise.Passage> detours, List<Vec> points) {}

    public record Trip(Cell start, Cell goal) {
        public static Trip of(Vec start, Vec goal) {
            return new Trip(cell(start), cell(goal));
        }
    }

    private final LinkedHashMap<Trip, Route> routes = new LinkedHashMap<>(16, .75f, true);
    private Object scope = new Object();

    /** Only the session that verified arrival can publish this unfinished flight. */
    public static final class Trace {
        private final Object scope;
        private final Trip trip;
        private final ArrayList<Vec> points = new ArrayList<>();

        private Trace(Object scope, Vec start, Vec goal) {
            this.scope = scope;
            trip = Trip.of(start, goal);
            points.add(start);
        }

        public void sample(Vec position) {
            if (Guidance.dist(position, points.getLast()) < 12) return;
            // Drop a loop only on a close 3D revisit, never on an X/Z crossing alone.
            for (int i = points.size() - 2; i >= 0; i--) {
                if (Guidance.dist(position, points.get(i)) < 6) {
                    points.subList(i + 1, points.size()).clear();
                    return;
                }
            }
            append(position);
        }

        private void append(Vec p) {
            points.add(p);
            if (points.size() <= MAX_POINTS) return;
            // Preserve both departures. In the middle, remove a closely spaced
            // point on a straight run before a sharp bend or a change of level.
            int remove = END_POINTS;
            double best = Double.POSITIVE_INFINITY;
            for (int i = END_POINTS; i < points.size() - END_POINTS; i++) {
                Vec a = points.get(i - 1), b = points.get(i), c = points.get(i + 1);
                double span = Guidance.dist(a, b) + Guidance.dist(b, c);
                double cost = span + 4 * (span - Guidance.dist(a, c));
                if (cost < best) {
                    remove = i;
                    best = cost;
                }
            }
            points.remove(remove);
        }
    }

    public Trace begin(Vec start, Vec goal) {
        return new Trace(scope, start, goal);
    }

    private static Cell cell(Vec p) {
        return new Cell((int) Math.floor(p.x()), (int) Math.floor(p.y()), (int) Math.floor(p.z()));
    }

    public static Trip trip(Scenario task) {
        return Trip.of(task.start().position(), task.target().center());
    }

    public List<Cruise.Passage> lookup(Scenario task) {
        return lookup(trip(task));
    }

    public List<Cruise.Passage> lookup(Trip key) {
        return match(key).passages();
    }

    public Match match(Trip key) {
        Vec start = center(key.start), goal = center(key.goal);
        var direct = routes.get(key);
        if (direct != null) {
            if (direct.points.isEmpty()) return new Match("DETOUR", direct.detours);
            return forward("FLOWN", start, direct.points, direct.detours);
        }

        // Both ends must match the same flight. A crossing or a nearby start
        // alone cannot establish which direction leads to this destination.
        Trip selected = null;
        Match result = MISS;
        double best = Double.POSITIVE_INFINITY;
        var reverse = new Trip(key.goal, key.start);
        for (var entry : routes.sequencedEntrySet().reversed()) {
            var route = entry.getValue();
            var points = route.points;
            if (points.isEmpty()) continue;
            if (entry.getKey().equals(reverse)) {
                var candidate = from("REVERSE", points.reversed());
                if (!candidate.passages.isEmpty()) {
                    selected = entry.getKey();
                    result = candidate;
                    break;
                }
            }
            int a = nearest(points, start);
            if (a < 0) continue;
            int b = nearest(points, goal);
            if (b < 0 || a == b) continue;
            double gap = Guidance.dist(start, points.get(a)) + Guidance.dist(goal, points.get(b));
            if (gap >= best) continue;
            var candidate = a < b ? forward("NEARBY", start, points.subList(a, b + 1),
                    key.goal.equals(entry.getKey().goal) ? route.detours : List.of())
                    : from("NEARBY_REVERSE", points.subList(b, a + 1).reversed());
            if (candidate.passages.isEmpty()) continue;
            result = candidate;
            best = gap;
            selected = entry.getKey();
        }
        if (selected != null) routes.get(selected); // Promote only the match after iteration.
        return result;
    }

    private static Vec center(Cell c) {
        return new Vec(c.x() + .5, c.y() + .5, c.z() + .5);
    }

    private static int nearest(List<Vec> points, Vec p) {
        int found = -1;
        double best = 20;
        for (int i = 0; i < points.size(); i++) {
            var q = points.get(i);
            if (Math.abs(p.y() - q.y()) >= 8 || Math.abs(p.x() - q.x()) >= best) continue;
            double distance = Guidance.dist(p, q);
            if (distance < best) {
                best = distance;
                found = i;
            }
        }
        return found;
    }

    // An actual fork can be far beyond the initial hint window. Offer it
    // when the rolling search reaches the fork, only in the learned direction.
    private static Match forward(String source, Vec start, List<Vec> points, List<Cruise.Passage> detours) {
        for (int i = 0; i < detours.size(); i++) {
            var hint = detours.get(i);
            if (Guidance.dist(start, hint.from()) > 23) continue;
            double lead = hint.to().add(start.scale(-1)).horizontal();
            if (lead >= 49 && lead <= 191) return new Match("DETOUR", detours.subList(i, detours.size()));
        }
        return from(source, points);
    }

    // Overlap the live controller's rolling refresh. Both endpoints are
    // measured positions, even after reversing or reducing a long trace.
    private static Match from(String source, List<Vec> points) {
        var hints = new ArrayList<Cruise.Passage>();
        for (int i = 0; i < points.size() && hints.size() < Cruise.MAX_PASSAGES;) {
            var origin = points.get(i);
            int next = -1, exit = -1;
            for (int j = i + 1; j < points.size(); j++) {
                double distance = points.get(j).add(origin.scale(-1)).horizontal();
                if (distance > 160) break;
                if (next < 0 && distance >= 40) next = j;
                // Even a nearby departure 20 blocks ahead of the sample
                // must still have 48 blocks of lead for a live flight trial.
                if (distance >= 70) exit = j;
                if (distance >= 80) break;
            }
            if (exit < 0) break;
            hints.add(new Cruise.Passage(origin, points.get(exit)));
            i = next;
        }
        return hints.isEmpty() ? MISS : new Match(source, List.copyOf(hints));
    }

    public void clear() {
        routes.clear();
        scope = new Object();
    }

    public void remember(Scenario task, List<Cruise.Passage> passages) {
        remember(trip(task), passages);
    }

    public void remember(Trip trip, List<Cruise.Passage> passages) {
        // A successful replay can avoid every reversal and learn no new passages.
        if (passages.isEmpty()) return;
        var previous = routes.get(trip);
        store(trip, passages, previous == null ? List.of() : previous.points);
    }

    public int remember(Trace trace, Trip trip, Vec landing, List<Cruise.Passage> detours) {
        if (scope != trace.scope || !trace.trip.equals(trip)) return 0;
        if (Guidance.dist(trace.points.getLast(), landing) < 1 && trace.points.size() > 1)
            trace.points.removeLast();
        trace.append(landing);
        if (from("FLOWN", trace.points).passages.isEmpty()) {
            remember(trip, detours);
            return 0;
        }
        store(trip, detours, List.copyOf(trace.points));
        return trace.points.size();
    }

    private void store(Trip trip, List<Cruise.Passage> detours, List<Vec> points) {
        int count = Math.min(detours.size(), Cruise.MAX_PASSAGES);
        routes.put(trip, new Route(List.copyOf(detours.subList(0, count)), points));
        if (routes.size() > MAX_TRIPS) routes.pollFirstEntry();
    }
}
