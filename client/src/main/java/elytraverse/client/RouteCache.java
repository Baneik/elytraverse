package elytraverse.client;

import elytraverse.core.Cruise;
import elytraverse.core.Scenario;
import elytraverse.core.Terrain.Cell;
import elytraverse.core.Vec;

import java.util.LinkedHashMap;
import java.util.List;

/** One loaded world only. A return trip is a different key. */
public final class RouteCache {
    private record Trip(Cell start, Cell goal) {}
    private final LinkedHashMap<Trip, List<Cruise.Passage>> routes = new LinkedHashMap<>(16, .75f, true);

    private static Cell cell(Vec p) {
        return new Cell((int) Math.floor(p.x()), (int) Math.floor(p.y()), (int) Math.floor(p.z()));
    }

    private static Trip trip(Scenario task) {
        return new Trip(cell(task.start().position()), cell(task.target().center()));
    }

    public List<Cruise.Passage> lookup(Scenario task) {
        return routes.getOrDefault(trip(task), List.of());
    }

    public void remember(Scenario task, List<Cruise.Passage> passages) {
        if (passages.isEmpty()) return;
        routes.put(trip(task), List.copyOf(passages));
        if (routes.size() > 128) routes.pollFirstEntry();
    }
}
