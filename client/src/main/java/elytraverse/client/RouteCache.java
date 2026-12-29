package elytraverse.client;

import elytraverse.core.Cruise;
import elytraverse.core.Scenario;
import elytraverse.core.Terrain.Cell;
import elytraverse.core.Vec;

import java.util.LinkedHashMap;
import java.util.List;

/** One loaded world only. A return trip is a different key. */
public final class RouteCache {
    private static final int MAX_TRIPS = 128;

    public record Trip(Cell start, Cell goal) {
        public static Trip of(Vec start, Vec goal) {
            return new Trip(cell(start), cell(goal));
        }
    }

    private final LinkedHashMap<Trip, List<Cruise.Passage>> routes = new LinkedHashMap<>(16, .75f, true);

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
        return routes.getOrDefault(key, List.of());
    }

    public void clear() {
        routes.clear();
    }

    public void remember(Scenario task, List<Cruise.Passage> passages) {
        remember(trip(task), passages);
    }

    public void remember(Trip trip, List<Cruise.Passage> passages) {
        // A successful replay can avoid every reversal and learn no new passages.
        if (passages.isEmpty()) return;
        int count = Math.min(passages.size(), Cruise.MAX_PASSAGES);
        routes.put(trip, List.copyOf(passages.subList(0, count)));
        if (routes.size() > MAX_TRIPS) routes.pollFirstEntry();
    }
}
