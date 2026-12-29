package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;

import static java.lang.Math.*;

import java.util.*;
import java.util.function.Function;

/** Landing sites and fully checked unpowered alternatives from a trusted glide state. */
public final class Diversion {
    private static final int BUDGET = 64000;
    private static final Block PAD = new Block(Shape.SOLID, "alternate");

    public record Site(Cell support, int openSides) {
        public Vec center() {
            return new Vec(support.x() + .5, support.y() + 1, support.z() + .5);
        }

        public Block label(Cell cell, Block block) {
            return cell.equals(support) && block.shape() == Shape.SOLID ? PAD : block;
        }
    }

    public record Route(Site site, Scenario task, List<Control> path) {}

    public record Search(String status, int work, int candidates, int tried, Route route) {}

    static boolean recordedAlternate(Scenario task) {
        return task.limits().rockets() == 0 && PAD.surface().equals(task.target().surface());
    }

    public static int remaining(Scenario task, Replay.Frame frame, int durability) {
        return min(task.limits().ticks() - frame.tick(), (durability - 3) * 20);
    }

    private static Site column(Terrain map, int x, int y, int z, int floor) {
        for (; y >= floor; y--) {
            var shape = map.at(x, y, z).shape();
            if (shape == Shape.AIR) continue;
            if (shape != Shape.SOLID
                    || map.at(x, y + 1, z).shape() != Shape.AIR
                    || map.at(x, y + 2, z).shape() != Shape.AIR) return null;
            int open = 0;
            // Count clear drops beside the pad. Unknown space never earns isolation credit.
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    boolean clear = true;
                    for (int dy = -1; dy <= 1; dy++) {
                        var neighbor = map.at(x + dx, y + dy, z + dz).shape();
                        if (neighbor == Shape.DANGER || neighbor == Shape.UNKNOWN) return null;
                        if (neighbor != Shape.AIR) clear = false;
                    }
                    if (clear) open++;
                }
            }
            return new Site(new Cell(x, y, z), open);
        }
        return null;
    }

    // Search around the requested feet position, including floors above and
    // below it. Only expand the sphere if the inner one lacks alternatives.
    // A candidate is a destination for planning, never authorization to fly.
    public static List<Site> nearby(Terrain map, Vec goal, Vec from) {
        int x = (int) floor(goal.x()), y = (int) floor(goal.y()) - 1, z = (int) floor(goal.z());
        var sites = new ArrayList<Site>();
        int previous = -1;
        for (int r : new int[] {2, 4, 8, 12}) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    for (int dy = -r; dy <= r; dy++) {
                        int d = dx * dx + dz * dz + dy * dy;
                        if (d <= previous || d > r * r) continue;
                        var site = column(map, x + dx, y + dy, z + dz, y + dy);
                        if (site != null && clearApproach(map, site.support)) sites.add(site);
                    }
                }
            }
            if (sites.size() >= 3) break;
            previous = r * r;
        }
        sites.sort(Comparator.comparingDouble((Site site) -> Guidance.dist(site.center(), goal))
                .thenComparingDouble(site -> Guidance.dist(site.center(), from)));
        return sites.stream().limit(3).toList();
    }

    // A replacement pad must also have room around the standing player.
    private static boolean clearApproach(Terrain map, Cell pad) {
        for (int x = pad.x() - 1; x <= pad.x() + 1; x++)
            for (int z = pad.z() - 1; z <= pad.z() + 1; z++)
                for (int y = pad.y() + 1; y <= pad.y() + 2; y++)
                    if (map.at(x, y, z).shape() != Shape.AIR) return false;
        return true;
    }

    // Estimate whether a level-glide approach would pass below this pad.
    // This only changes search order. A rough turn and brake time uses the
    // settled steering impulse and sink rate, then every route is fully checked.
    private static boolean projectedBelowLanding(Site site, Vec brake, Vec velocity) {
        var p = site.center();
        int ticks = GlidePath.legTicks(Tube.sep(brake, p), .015);
        // A pad behind the stopping point needs room to reverse as well.
        if ((p.x() - brake.x()) * velocity.x() + (p.z() - brake.z()) * velocity.z() < 0)
            ticks += (int) ceil(Cruise.BRAKING_TICKS);
        return Guidance.half(brake.y() - p.y(), velocity.y(), ticks) < 0;
    }

    private static List<Site> ring(Terrain map, Vec brake, Vec velocity, int bottom, int radius) {
        int top = (int) floor(brake.y()) - 1;
        var sites = new ArrayList<Site>();
        // The inner grid covers 25 columns. Each wider perimeter adds 16 new ones.
        for (int i = -2; i <= 2; i++) {
            for (int j = -2; j <= 2; j++) {
                if (radius > 8 && max(abs(i), abs(j)) != 2) continue;
                var site = column(map, (int) floor(brake.x()) + i * radius / 2, top,
                        (int) floor(brake.z()) + j * radius / 2, max(top - 1024, bottom));
                if (site != null && site.center().y() < brake.y()) sites.add(site);
            }
        }
        var vertical = Vec.ZERO.withY(velocity.y());
        sites.sort(Comparator.comparing((Site s) -> projectedBelowLanding(s, brake, vertical))
                .thenComparingInt(s -> -(s.support.y() + s.openSides))
                .thenComparingDouble(s -> Tube.sep(brake, s.center())));
        // Try at most one forward alternative before the usual first choice.
        // Keep the two-site ledge shortlist and all later priorities intact.
        if (radius > 2 && sites.size() > 1 && projectedBelowLanding(sites.getFirst(), brake, velocity)
                && !projectedBelowLanding(sites.get(1), brake, velocity))
            Collections.swap(sites, 0, 1);
        return sites;
    }

    public static Search find(
            Scenario original,
            Replay.Frame frame,
            int holdUntil,
            Start actual,
            int durability,
            Function<Cell, Block> read) {
        return find(original, frame, holdUntil, actual, durability, read, List.of());
    }

    public static Search find(Scenario original, Replay.Frame frame, int holdUntil, Start actual,
            int durability, Function<Cell, Block> read, List<Site> preferred) {
        if (frame.mode() != Mode.GLIDE
                || actual.mode() != Mode.GLIDE
                || frame.pending()
                || frame.awaitingThrust()
                || frame.boostLeft() > 0
                || frame.tick() < holdUntil) return new Search("NOT_COASTING", 0, 0, 0, null);
        int ticks = remaining(original, frame, durability);
        if (ticks < original.glideTicks() + 22) return new Search("NO_RESERVE", 0, 0, 0, null);
        var map = new Terrain(original.known(), read);
        var brake = actual.position().add(actual.velocity().withY(0).scale(Cruise.BRAKING_TICKS));
        var velocity = actual.velocity();
        int bottom = original.known().min().y();
        List<Site> inner = List.of();
        int work = 0, tried = 0, candidates = 0;
        // A clear pad can still be unreachable. Share one proof budget across rings.
        for (int radius : new int[] {8, 2, 16, 32, 64}) {
            List<Site> sites;
            if (!preferred.isEmpty()) sites = preferred;
            else if (radius == 2) {
                // The first grid is four blocks apart. Before widening the
                // search, look between its samples for a small ledge beneath
                // the glider or its projected braking point.
                int localBottom = max(bottom, (int) floor(brake.y()) - 48);
                var ledges = new LinkedHashSet<>(ring(map, actual.position(), velocity, localBottom, radius));
                ledges.addAll(ring(map, brake, velocity, localBottom, radius));
                ledges.removeAll(inner);
                sites = ledges.stream().limit(2).toList();
            } else {
                sites = ring(map, brake, velocity, bottom, radius);
                if (radius == 8) inner = sites;
            }
            candidates += sites.size();
            for (var site : sites) {
                tried++;
                // Keep the entire 0.6-wide footprint on the chosen block, with margin.
                var goal = new Target(PAD.surface(), site.center(), .16, 0);
                var proof = verify(original, actual, goal, ticks, durability,
                        c -> site.label(c, read.apply(c)), BUDGET - work);
                work += proof.work;
                if (proof.path != null)
                    return new Search("VERIFIED", work, candidates, tried,
                            new Route(site, proof.task, proof.path));
                if (work >= BUDGET) return new Search("BUDGET", work, candidates, tried, null);
            }
            // An explicit list is restricted to replacements near the requested destination.
            if (!preferred.isEmpty()) break;
        }
        return new Search(candidates == 0 ? "NO_SITE" : "NO_ROUTE", work, candidates, tried, null);
    }

    public record Proof(Scenario task, int work, List<Control> path) {}

    public static Proof destination(Scenario original, Replay.Frame frame, Start actual, int durability,
            Function<Cell, Block> read) {
        return verify(original, actual, original.target(), remaining(original, frame, durability),
                durability, read, BUDGET);
    }

    private static Proof verify(Scenario original, Start start, Target goal, int ticks,
            int durability, Function<Cell, Block> read, int budget) {
        var limits = original.limits();
        var task = new Scenario(original.known(), start, new Gear(durability, 0, 0), goal,
                new Limits(ticks, 0, limits.horizontal(), limits.descent()), original.glideTicks(),
                List.of(), Map.of(0, List.of()), Set.of(), Map.of(), Set.of());
        var pilot = new Cruise(task, new Terrain(task.known(), read), 1);
        var path = new ArrayList<Control>();
        int work = 0;
        while (pilot.frame().result() == Replay.Result.RUNNING) {
            var d = pilot.proveGlideStep();
            work += d.work();
            if (work > budget || d.command() == null) break;
            if (!d.command().actions().isEmpty())
                throw new IllegalStateException("powered alternative");
            path.add(d.command());
            // Without thrust there is exactly one successor.
            pilot.observe(Vec.ZERO);
        }
        return new Proof(task, work,
                pilot.frame().result() == Replay.Result.SUCCESS ? List.copyOf(path) : null);
    }
}
