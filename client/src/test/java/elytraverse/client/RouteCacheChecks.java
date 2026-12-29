package elytraverse.client;

import elytraverse.core.Cruise;
import elytraverse.core.Guidance;
import elytraverse.core.Vec;

import java.util.List;

final class RouteCacheChecks {
    private static void check(boolean ok, String test) {
        if (!ok) throw new AssertionError(test);
    }

    private static Vec point(int x) {
        return new Vec(x + .5, 64 + Math.min(24, Math.min(x, 480 - x) / 6), .5);
    }

    private static RouteCache.Trace trace(RouteCache cache) {
        var trace = cache.begin(point(0), point(480));
        for (int i = 1; i < 480; i++) trace.sample(point(i));
        return trace;
    }

    private static void direction(RouteCache cache, Vec start, Vec goal, String source) {
        var match = cache.match(RouteCache.Trip.of(start, goal));
        check(match.source().equals(source), "expected " + source + ", got " + match.source());
        check(!match.passages().isEmpty() && match.passages().size() <= Cruise.MAX_PASSAGES, "hint budget");
        var first = match.passages().getFirst();
        double lead = first.to().add(start.scale(-1)).horizontal();
        check(Guidance.dist(first.from(), start) <= 24 && lead >= 48 && lead <= 192, "live suggestion range");
        for (var passage : match.passages()) {
            check((passage.to().x() - passage.from().x()) * (goal.x() - start.x()) > 0, "flight direction");
            check(passage.to().equals(point((int) passage.to().x())), "use measured 3D samples");
        }
    }

    static void run() {
        var cache = new RouteCache();
        var trip = RouteCache.Trip.of(point(0), point(480));
        var trace = trace(cache);
        check(cache.lookup(trip).isEmpty(), "unsettled flights publish nothing");
        check(cache.remember(trace, RouteCache.Trip.of(point(0), point(420)), point(420), List.of()) == 0,
                "a redirect cannot change the destination of the existing trace");
        check(new RouteCache().remember(trace, trip, point(480), List.of()) == 0, "new world rejects old trace");
        check(cache.remember(trace, trip, point(480), List.of()) > 0, "ordinary arrival learns a route");
        direction(cache, point(0), point(480), "FLOWN");
        direction(cache, point(480), point(0), "REVERSE");
        direction(cache, point(0).add(new Vec(0, 1, -8)), point(480).add(new Vec(0, 0, 10)), "NEARBY");
        direction(cache, point(480).add(new Vec(0, 1, 8)), point(0).add(new Vec(0, -1, 8)), "NEARBY_REVERSE");
        direction(cache, point(247), point(480), "NEARBY");
        direction(cache, point(247), point(0), "NEARBY_REVERSE");
        direction(cache, point(336), point(122), "NEARBY_REVERSE");
        check(cache.lookup(RouteCache.Trip.of(point(247).withY(104), point(480))).isEmpty(),
                "do not join another floor in the same column");
        check(cache.lookup(RouteCache.Trip.of(point(247), point(480).withY(110))).isEmpty(),
                "a common origin does not imply a common destination");
        check(cache.lookup(RouteCache.Trip.of(point(247), point(280))).isEmpty(), "too close for a waypoint");

        var fork = new Cruise.Passage(point(216), new Vec(295, 84, 45));
        cache.remember(trace(cache), trip, point(480), List.of(fork));
        direction(cache, point(0), point(480), "FLOWN");
        var atFork = cache.match(RouteCache.Trip.of(point(218), point(480)));
        check(atFork.source().equals("DETOUR") && atFork.passages().equals(List.of(fork)),
                "offer the learned branch on reaching it");
        direction(cache, point(218), point(0), "NEARBY_REVERSE");

        var interrupted = trace(cache);
        cache.clear();
        check(cache.lookup(trip).isEmpty() && cache.lookup(RouteCache.Trip.of(point(480), point(0))).isEmpty(),
                "clear both directions");
        check(cache.remember(interrupted, trip, point(480), List.of()) == 0, "clear invalidates flights in progress");

        // Many times the sample budget, with turns and changes of level.
        var start = new Vec(0, 64, 0);
        var goal = new Vec(12000, 96, 0);
        var longTrip = RouteCache.Trip.of(start, goal);
        var longTrace = cache.begin(start, goal);
        for (int x = 1; x < 12000; x++)
            longTrace.sample(new Vec(x, 64 + x / 375, 30 * Math.sin(x * .01)));
        int count = cache.remember(longTrace, longTrip, goal, List.of());
        check(count == 96, "bounded trace");
        var back = RouteCache.Trip.of(goal, start);
        check(cache.lookup(longTrip).size() == 3 && cache.lookup(back).size() == 3, "preserve both departure windows");
        check(cache.lookup(longTrip).getFirst().from().equals(start)
                && cache.lookup(back).getFirst().from().equals(goal), "preserve both endpoints");
    }
}
