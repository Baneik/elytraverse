package elytraverse.core;

import static java.lang.Math.*;

import java.util.*;

/** A spatial guide only. Cruise checks the swept body, thrust and braking independently. */
final class Corridor {
    static final int RANGE = 224;
    private static final int LOOK = 7;
    private final List<Vec> path;
    private enum End { LANDING, DETOUR, FRONTIER, WAYPOINT, SKY }
    private final End end;
    enum Tracking { NORMAL, CLOSE, DAMPED, COAST, THRUST, DIVE }
    final Tracking tracking;
    private int first;

    private Corridor(List<Vec> path, End end) {
        this(path, end, Tracking.NORMAL);
    }

    private Corridor(List<Vec> path, End end, Tracking tracking) {
        this.tracking = tracking;
        this.path = path;
        this.end = end;
    }

    Corridor copy() {
        var result = new Corridor(path, end, tracking);
        result.first = first;
        return result;
    }

    static Corridor trail(List<Vec> points, boolean last) {
        return new Corridor(points, last ? End.LANDING : End.WAYPOINT);
    }

    Corridor follow(Tracking mode) {
        return new Corridor(path, end, mode);
    }

    boolean closeTracking() {
        return tracking == Tracking.CLOSE || tracking == Tracking.DAMPED || thrustTracking();
    }

    boolean thrustTracking() {
        return tracking == Tracking.THRUST || tracking == Tracking.DIVE;
    }

    boolean reachedSky(Terrain map, Vec p) {
        if (end != End.SKY || p.y() <= path.getLast().y() - 6) return false;
        int height = map.heights.applyAsInt((int) floor(p.x()), (int) floor(p.z()));
        return height != Terrain.UNKNOWN_HEIGHT && p.y() > height;
    }

    static boolean belowSurface(Terrain map, Vec p, Vec goal) {
        if (map.heights == null || goal.y() < p.y() + 8 || roof(map, p) < 3) return false;
        int height = map.heights.applyAsInt((int) floor(p.x()), (int) floor(p.z()));
        return height >= p.y() + 18;
    }

    static final int COARSE = 6;
    static final int FINE = 4;
    static final int CORNER_STEP = 3;
    private static final int REFRESH = 40;
    private static final int FRONTIER_WIDTH = 64;
    private static final int PREFIX = 84;

    static Corridor escape(Terrain map, Vec p, Vec goal, int stride) {
        // Sample low launch layers on separate grids. The last pass centers
        // the guide vertically as well to test how much room turns will take.
        // Trials always launch from the true, unrounded player position.
        boolean refine = stride < COARSE;
        double lift = switch (stride) {
            case CORNER_STEP -> 1.5;
            case FINE -> 1;
            default -> 2.5;
        };
        var start = refine
                ? new Vec(floor(p.x()) + .5, p.y() + lift, floor(p.z()) + .5)
                : p.withY(p.y() + 2.5);
        return new Search(map, End.SKY, refine).find(start, goal, false, 0, stride);
    }

    boolean straight() {
        return path.size() == 2;
    }

    Vec endpoint() {
        return path.getLast();
    }

    boolean frontier() {
        return end == End.FRONTIER;
    }

    Corridor asWaypoint() {
        return new Corridor(path, End.WAYPOINT);
    }

    Corridor asFrontier() {
        return new Corridor(path, End.FRONTIER);
    }

    boolean waypoint() {
        return end == End.WAYPOINT;
    }

    boolean samePath(Corridor other) {
        return other != null && path.equals(other.path);
    }

    private boolean landing() {
        return end == End.LANDING || end == End.DETOUR;
    }

    boolean sameReach(Vec previous, Vec next) {
        return landing() && previous != null && next != null
                && Guidance.dist(previous, next) < LOOK;
    }

    double approachHeight(Vec goal) {
        // Hold back half a block below the final aim point so the
        // close-range controller cannot resume a climb into a low roof.
        if (end == End.SKY) return Double.POSITIVE_INFINITY;
        return frontier() || waypoint() ? goal.y() + 8 : min(path.getLast().y() - .5, goal.y() + 8);
    }

    // A low entry into the last gallery need not pin the glider to the
    // entrance height while it burns off speed above an open pad.
    static Vec mazeApproach(Terrain map, Vec goal) {
        var high = goal.withY(goal.y() + 9.5);
        return new Search(map, End.LANDING).passage(goal.withY(goal.y() + .5), high)
                ? high : goal.withY(goal.y() + 2.5);
    }

    boolean nearFrontier(Vec p, double distance) {
        if (waypoint()) return Guidance.dist(p, endpoint()) < distance && remaining(p) < distance;
        return end == End.FRONTIER && path.getLast().add(p.scale(-1)).horizontal() < distance;
    }

    boolean retreats(Vec p, Vec goal) {
        return landing() && length(ahead(p, false).add(goal.scale(-1))) > length(p.add(goal.scale(-1)));
    }

    boolean refresh(Vec p, boolean finalVisible) {
        return end == End.FRONTIER && finalVisible || nearFrontier(p, REFRESH)
                || length(ahead(p, false).add(p.scale(-1))) > LOOK + 3;
    }

    // A provisional waypoint must never turn a forecast back toward an
    // already crossed frontier, including during the resource estimate.
    boolean active(Vec p) {
        if (end == End.SKY) return p.y() <= path.getLast().y() - 6;
        if (landing()) return true;
        if (waypoint()) return !nearFrontier(p, 9);
        var start = path.getFirst();
        var end = path.getLast();
        return end.add(p.scale(-1)).horizontal() > 9
                && projection(end.add(start.scale(-1)), p.add(start.scale(-1))) < 1;
    }

    private static int roof(Terrain map, Vec p) {
        int x = (int) floor(p.x()), y = (int) floor(p.y()), z = (int) floor(p.z());
        for (int h = 1; h <= 96; h++) {
            var shape = map.at(x, y + h, z).shape();
            if (shape != Terrain.Shape.AIR) return shape.hasGeometry() ? h : 0;
        }
        return 0;
    }

    static boolean enclosed(Terrain map, Vec p, Vec goal, double distance, boolean ground,
            boolean finalVisible) {
        int here = roof(map, p);
        if (here == 0 || ground && here < 3) return false;
        if (finalVisible) return roof(map, goal) >= 3;
        // With no landing column to anchor the route, keep ordinary climb
        // guidance if both probes have room above the entire cruise band.
        var front = p.add(goal.add(p.scale(-1)).scale(32 / distance));
        int next = roof(map, front);
        return next > 0 && min(here, next) <= Relief.ROOF_RANGE;
    }

    private static double length(Vec v) {
        return hypot(v.horizontal(), v.y());
    }

    static double projection(Vec delta, Vec p) {
        double square = delta.x() * delta.x() + delta.y() * delta.y() + delta.z() * delta.z();
        double dot = delta.x() * p.x() + delta.y() * p.y() + delta.z() * p.z();
        return square < 1e-6 ? 1 : clamp(dot / square, 0, 1);
    }

    // A short lead avoids cutting across the inside wall. Leave one tick
    // of extra travel at speed to damp rapid corrections near the next node.
    Vec aim(Vec p, Vec v) {
        return ahead(p, false, switch (tracking) {
            case NORMAL -> LOOK;
            case COAST, THRUST -> LOOK - 1;
            case CLOSE, DAMPED -> clamp(2.5 + length(v), 3, LOOK);
            // A longer chord through a descending bend can point below the lip.
            case DIVE -> min(2 + length(v), LOOK);
        });
    }

    Vec ahead(Vec p, boolean observed) {
        return ahead(p, observed, LOOK);
    }

    static boolean clearTrail(Terrain map, List<Vec> points) {
        return clearTrail(map, points, 1, points.getFirst());
    }

    private static boolean clearTrail(Terrain map, List<Vec> points, int next, Vec start) {
        var check = new Search(map, End.WAYPOINT);
        for (int i = next; i < points.size(); i++) {
            if (!check.passage(start, points.get(i))) return false;
            start = points.get(i);
        }
        return true;
    }

    boolean clearAhead(Terrain map, Vec p) {
        var at = project(p);
        var a = path.get(at.segment);
        var delta = path.get(at.segment + 1).add(a.scale(-1));
        return clearTrail(map, path, at.segment + 1, a.add(delta.scale(at.fraction)));
    }

    private record Projection(int segment, double fraction) {}

    private Projection project(Vec p) {
        int best = first;
        double fraction = 0, error = Double.POSITIVE_INFINITY;
        for (int i = first; i + 1 < path.size(); i++) {
            // A switchback may revisit the same column on a different floor.
            // Only a nearby bend can advance an exploration leg.
            if (waypoint() && i > first && Guidance.dist(path.get(i), p) > LOOK + 3) break;
            var a = path.get(i);
            var delta = path.get(i + 1).add(a.scale(-1));
            double t = projection(delta, p.add(a.scale(-1)));
            double miss = length(a.add(delta.scale(t)).add(p.scale(-1)));
            if (miss < error) {
                best = i;
                fraction = t;
                error = miss;
            }
        }
        return new Projection(best, fraction);
    }

    double remaining(Vec p) {
        var at = project(p);
        double distance = 0;
        for (int i = at.segment; i + 1 < path.size(); i++) {
            double len = length(path.get(i + 1).add(path.get(i).scale(-1)));
            distance += i == at.segment ? len * (1 - at.fraction) : len;
        }
        return distance;
    }

    boolean approachingEntrance(Vec p) {
        return end == End.DETOUR && remaining(p) > LOOK + 2;
    }

    // Check only original air samples still ahead. A chunk leaving the
    // tracking view is not proof that a previously open passage was sealed.
    boolean blocked(Terrain map, Vec p) {
        if (!landing() || straight()) return false;
        var at = project(p);
        for (int i = at.segment + 1; i < path.size() - 1; i++)
            if (blockedAt(map, path.get(i))) return true;
        if (end != End.DETOUR || at.segment > 1) return false;
        // The two turn points sit outside the partition. A new obstruction
        // may be inside the shaft while both turn points remain clear.
        var a = path.get(1);
        var delta = path.get(2).add(a.scale(-1));
        int count = (int) ceil(length(delta));
        int passed = at.segment == 1 ? (int) floor(at.fraction * count) : 0;
        for (int i = passed + 1; i < count; i++)
            if (blockedAt(map, a.add(delta.scale((double) i / count)))) return true;
        return false;
    }

    private static boolean blockedAt(Terrain map, Vec p) {
        var shape = map.at((int) floor(p.x()), (int) floor(p.y()), (int) floor(p.z())).shape();
        return shape == Terrain.Shape.SOLID || shape == Terrain.Shape.DANGER;
    }

    // Project onto the remaining polyline, then follow it by arc length. Only
    // the observed position may retire a segment. Forecast branches share it.
    private Vec ahead(Vec p, boolean observed, double lead) {
        var at = project(p);
        int best = at.segment;
        double fraction = at.fraction;
        if (observed) first = best;

        for (int i = best; i + 1 < path.size(); i++) {
            var a = path.get(i);
            var delta = path.get(i + 1).add(a.scale(-1));
            double len = length(delta);
            if (lead < len * (1 - fraction)) return a.add(delta.scale(fraction + lead / len));
            lead -= len * (1 - fraction);
            fraction = 0;
        }
        return path.getLast();
    }

    // Weighted A* intentionally trades shortest-path guarantees for fewer
    // voxel reads. Sampling edges can miss thin walls or narrow openings.
    static Corridor search(Terrain map, Replay.Frame frame, Vec goal, boolean reverse, boolean gentle) {
        var p = frame.position();
        var start = frame.mode() == Scenario.Mode.GROUND ? p.withY(p.y() + 2.5) : p;
        return new Search(map, End.LANDING, gentle).find(start, goal, reverse, 0);
    }

    // A failed flight can still provide a useful first leg. The original
    // lattice sampled the centerline only. Check the entire connection,
    // including the descent to the real landing level, before reusing it.
    Corridor prefix(Terrain map, Vec goal) {
        var start = path.getFirst();
        double distance = remaining(start);
        if (distance < PREFIX + REFRESH || distance > 2 * RANGE) return null;
        var check = new Search(map, end);
        if (!check.passage(endpoint(), goal.withY(goal.y() + .5))) return null;
        var points = new ArrayList<Vec>();
        points.add(start);
        double left = PREFIX;
        for (int i = 1; i < path.size(); i++) {
            var a = path.get(i - 1);
            var b = path.get(i);
            if (!check.passage(a, b)) return null;
            if (left <= 0) continue;
            var delta = b.add(a.scale(-1));
            double length = length(delta);
            points.add(left < length ? a.add(delta.scale(left / length)) : b);
            left -= length;
        }
        var exit = points.getLast();
        if (exit.add(start.scale(-1)).horizontal() < 48 || !check.wide(exit, 2)) return null;
        return new Corridor(points, End.WAYPOINT);
    }

    // The lower endpoint is where a roof distinguishes a different floor
    // from an ordinary climb up a hill. Unknown cells cannot establish a roof.
    private static int partition(Terrain map, Vec p, Vec goal) {
        Vec low = p.y() < goal.y() ? p : goal;
        int x = (int) floor(low.x()), z = (int) floor(low.z());
        int bottom = (int) floor(low.y());
        int top = min(bottom + RANGE, (int) ceil(max(p.y(), goal.y())) - 1);
        for (int y = bottom + 1; y <= top; y++) {
            var shape = map.at(x, y, z).shape();
            if (shape != Terrain.Shape.AIR) return shape.hasGeometry() ? y : Terrain.UNKNOWN_HEIGHT;
        }
        return Terrain.UNKNOWN_HEIGHT;
    }

    static boolean separated(Terrain map, Vec p, Vec goal) {
        int y = partition(map, p, goal);
        if (y == Terrain.UNKNOWN_HEIGHT) return false;
        if (p.y() < goal.y()) return true;
        // A small overhang is already handled by local approach steering.
        int x = (int) floor(goal.x()), z = (int) floor(goal.z()), covered = 0;
        for (int d : new int[] {-FINE, FINE}) {
            if (map.at(x + d, y, z).shape().hasGeometry()) covered++;
            if (map.at(x, y, z + d).shape().hasGeometry()) covered++;
        }
        return covered >= 3;
    }

    static Corridor detour(Terrain map, Replay.Frame frame, Vec goal) {
        var p = frame.position();
        int bottom = partition(map, p, goal);
        if (bottom == Terrain.UNKNOWN_HEIGHT) return null;
        var low = p.y() < goal.y() ? p : goal;
        int x = (int) floor(low.x()), z = (int) floor(low.z());
        int top = bottom;
        while (top < bottom + RANGE && top < max(p.y(), goal.y())
                && map.at(x, top, z).shape().hasGeometry()) top++;
        var start = frame.mode() == Scenario.Mode.GROUND ? p.withY(p.y() + 2.5) : p;
        return new Search(map, End.DETOUR).through(start, goal, bottom, top);
    }

    enum Frontier { CENTER, NARROW, SIDE, REFINED }

    // Seek an open point near the forward edge of the loaded region. No
    // height or support is inferred for the destination outside this view.
    static Corridor extend(Terrain map, Vec p, Vec goal, boolean ground,
            boolean finalVisible, Frontier mode) {
        boolean narrow = mode == Frontier.NARROW || mode == Frontier.REFINED;
        var start = ground ? p.withY(p.y() + 2.5) : p;
        if (finalVisible) return new Search(map, End.LANDING).find(start, goal, false, 0);
        var delta = goal.add(p.scale(-1));
        double distance = delta.horizontal();
        int range = 0;
        for (int k = 8; k <= min(distance, 152); k += 8) {
            var q = p.add(delta.scale(k / distance));
            if (map.at((int) floor(q.x()), (int) floor(p.y()), (int) floor(q.z())).shape()
                    == Terrain.Shape.UNKNOWN) break;
            range = k;
        }
        // For a narrow departure require enough observed terrain for the
        // launch, a full follow-up burn and the normal replanning margin.
        if (range < 56 || narrow && range < 3 * REFRESH) return null;
        var toward = p.add(delta.scale((range - 5) / distance)).add(new Vec(0, LOOK, 0));
        // Before leaving the ground for an unknown destination, favor a
        // wider passage. In flight retain narrow alternatives for recovery.
        var search = new Search(map, End.FRONTIER);
        search.lateral = mode == Frontier.SIDE;
        if (mode == Frontier.REFINED) {
            // A half-block feet height puts the head in the cell above.
            // Center the gliding body in a voxel and change the lattice
            // spacing to reach openings between the original five-block rows.
            var center = new Vec(floor(start.x()) + .5, floor(start.y()) + (1 - Terrain.GLIDING) / 2,
                    floor(start.z()) + .5);
            search.swept = true;
            return search.find(center, toward, false, 0, FINE);
        }
        return search.find(start, toward, false, ground && !narrow ? 1 : 0);
    }

    // Coarse predictions may suggest a bearing, never a landing or a
    // flight plan. The live controller has to rebuild the entire prefix.
    static List<Cruise.Passage> predictedPassages(Terrain map, Vec from, Vec start, Vec toward, boolean partial) {
        var search = new Search(map, partial ? End.FRONTIER : End.WAYPOINT);
        search.lateral = partial;
        var route = search.find(start, toward, false, 0, 8);
        if (route == null) return List.of();

        // Overlap the probes at the distance where live guidance normally
        // refreshes. Skip later points that merely repeat the direct bearing.
        var hints = new ArrayList<Cruise.Passage>();
        for (int i = 0; i < Cruise.MAX_PASSAGES; i++) {
            int advance = i * (PREFIX - REFRESH);
            var origin = i == 0 ? from : route.ahead(start, false, advance);
            // Near the destination, let newly visible geometry drive the
            // approach instead of chaining turns toward a speculative pad.
            if (i > 0 && toward.add(origin.scale(-1)).horizontal() <= RANGE) break;
            var exit = route.ahead(start, false, advance + PREFIX);
            var leg = exit.add(origin.scale(-1));
            if (leg.horizontal() < 48) break;
            if (i > 0) {
                var direct = toward.add(origin.scale(-1));
                if (length(leg.add(direct.scale(-projection(direct, leg)))) < 16) continue;
            }
            hints.add(new Cruise.Passage(origin, exit));
        }
        return List.copyOf(hints);
    }

    // Keep enough room to correct the exit if the newly loaded terrain
    // does not continue straight ahead.
    boolean openExit(Terrain map) {
        return new Search(map, end).wide(endpoint(), 2);
    }

    // A remembered position is only a search target. Rebuild each direction
    // from the loaded cells, without the lift used for a landing pad.
    static Corridor waypoint(Terrain map, Vec start, Vec point) {
        if (Guidance.dist(start, point) < 1) return null;
        var search = new Search(map, End.WAYPOINT);
        // A fixed waypoint must be air even on the last edge of a detour.
        // Avoid exhausting the lattice when a hint ends in rock or unloaded space.
        if (!search.clear(point)) return null;
        return search.find(start, point, false, 0);
    }

    static boolean branch(Terrain map, Vec start, Vec point) {
        var search = new Search(map, End.WAYPOINT);
        search.remaining = 8_000;
        var path = search.find(start, point, false, 0);
        return path != null && path.remaining(start) <= 1.25 * Guidance.dist(start, point);
    }

    private record Node(Vec p, double cost, Node parent, double key) {}

    private static final class Search {
        private final Terrain map;
        private final End end;
        private final boolean gentle;
        private boolean lateral, swept;
        private int remaining = 65_000;

        Search(Terrain map, End end) {
            this(map, end, false);
        }

        Search(Terrain map, End end, boolean gentle) {
            this.map = map;
            this.end = end;
            this.gentle = gentle;
        }

        private boolean clear(Vec p) {
            return --remaining >= 0 && map.at((int) floor(p.x()), (int) floor(p.y()), (int) floor(p.z()))
                    .shape() == Terrain.Shape.AIR;
        }

        private boolean wide(Vec p, double m) {
            return clear(p.withY(p.y() + m)) && clear(p.withY(p.y() - m))
                    && clear(p.add(new Vec(m, 0, 0))) && clear(p.add(new Vec(-m, 0, 0)))
                    && clear(p.add(new Vec(0, 0, m))) && clear(p.add(new Vec(0, 0, -m)));
        }

        private boolean line(Vec a, Vec b, double margin) {
            Vec d = b.add(a.scale(-1));
            int n = max(1, (int) ceil(length(d)));
            for (int i = 1; i <= n; i++) {
                var p = a.add(d.scale((double) i / n));
                if (!clear(p) || margin > 0 && !wide(p, margin)) return false;
            }
            if (!swept) return true;
            // Charge the second pass to this search, including shortcuts:
            // smoothing must not reintroduce a corner the body cannot clear.
            remaining -= n;
            return remaining >= 0 && passage(a, b);
        }

        // Look for an aperture on each face of the partition. The two need
        // not overlap in X/Z: a sloped passage has staggered openings.
        private Vec opening(Vec goal, double y, Vec other) {
            var center = goal.withY(y);
            double direct = length(other.add(center.scale(-1)));
            Vec best = null;
            double score = Double.POSITIVE_INFINITY;
            for (int r = 0; r <= RANGE / 2 && remaining > 0; r += CORNER_STEP) {
                // At most half the lateral offset can be recovered on the other leg.
                if (r * .5 >= score) break;
                for (int x = -r; x <= r; x += CORNER_STEP) {
                    int step = abs(x) == r ? CORNER_STEP : 2 * r;
                    for (int z = -r; z <= r; z += step) {
                        var q = center.add(new Vec(x, 0, z));
                        if (!clear(q) || !wide(q, 1)) continue;
                        double cost = hypot(x, z) + .5 * (length(other.add(q.scale(-1))) - direct);
                        for (int k = 2; k <= LOOK; k++) {
                            if (!wide(q, k)) {
                                cost += (LOOK + 1 - k) * CORNER_STEP;
                                break;
                            }
                        }
                        if (cost < score) {
                            score = cost;
                            best = q;
                        }
                    }
                }
            }
            return best;
        }

        // Sweep short sections so a long diagonal never scans its entire
        // bounding volume. A sampled centerline can skip a thin obstruction.
        private boolean passage(Vec a, Vec b) {
            var delta = b.add(a.scale(-1));
            if (length(delta) > 2 * RANGE) return false;
            int count = max(1, (int) ceil(length(delta) / CORNER_STEP));
            var p = a;
            for (int i = 1; i <= count; i++) {
                var q = a.add(delta.scale((double) i / count));
                if (map.sweep(p, q.add(p.scale(-1)), Terrain.GLIDING, null).kind() != Terrain.Kind.CLEAR)
                    return false;
                p = q;
            }
            return true;
        }

        private Corridor through(Vec start, Vec goal, int bottom, int top) {
            boolean climb = start.y() < goal.y();
            double lift = 1.5;
            while (lift < 8 && clear(goal.withY(goal.y() + lift + 2))) lift++;
            var aim = goal.withY(goal.y() + lift);
            double inset = min(2.5, (top - bottom) * .5);
            var lower = opening(goal, bottom + inset, start);
            if (lower == null) return null;
            // On a thin floor both probes are in the same plane. Reuse the
            // opening so separate apertures cannot imply a horizontal shaft.
            double rise = top - bottom - 2 * inset;
            var upper = rise > 0 ? opening(goal, top - inset, lower) : lower;
            if (upper == null) return null;
            // Start the turn clear of the lips, not against the block edge.
            Vec axis = rise > 0 ? upper.add(lower.scale(-1)).scale(1 / rise) : new Vec(0, 1, 0);
            var in = lower.add(axis.scale(-inset - FINE));
            var out = upper.add(axis.scale(inset + FINE));
            var path = List.of(start, climb ? in : out, climb ? out : in, aim);
            for (int i = 1; i < path.size(); i++)
                if (!passage(path.get(i - 1), path.get(i))) return null;
            return new Corridor(path, end);
        }

        private Corridor shorten(Node last, Vec goal) {
            var chain = new ArrayList<Vec>();
            for (var c = last; c != null; c = c.parent) chain.add(c.p);
            Collections.reverse(chain);
            chain.add(goal);
            var path = new ArrayList<Vec>();
            path.add(chain.getFirst());
            for (int i = 0; i + 1 < chain.size();) {
                int j = i + 1;
                while (j + 1 < chain.size() && line(chain.get(i), chain.get(j + 1), 1.9)) j++;
                path.add(chain.get(j));
                i = j;
            }
            return new Corridor(path, end);
        }

        private int penalty(Vec q) {
            if (!clear(q)) return -1;
            if (!wide(q, 2)) return 15;
            return wide(q, 3) ? 0 : 2;
        }

        // Lost forward progress over one lookahead at a bend. This is a
        // preference, not a turn-radius constraint: retain one label per
        // position and let the flight replay check the actual momentum.
        private double bend(Node node, int x, int y, int z) {
            if (node.parent == null) return 0;
            var v = node.p.add(node.parent.p.scale(-1));
            double cosine = (v.x() * x + v.y() * y + v.z() * z)
                    / (length(v) * sqrt(x * x + y * y + z * z));
            return LOOK * (1 - clamp(cosine, -1, 1));
        }

        // Approximate a powered turn by the chord between points one short
        // stride either side of the corner. Its midpoint lies inside the bend.
        // Penalize a blocked chord, but let the real flight prove clearance.
        private double cornerCost(Node node, Vec q) {
            var in = node.p.add(node.parent.p.scale(-1));
            var out = q.add(node.p.scale(-1));
            double half = CORNER_STEP * .5;
            var cut = node.p.add(out.scale(half / length(out))).add(in.scale(-half / length(in)));
            return clear(cut) && wide(cut, Terrain.GLIDING) ? 0 : 2 * LOOK;
        }

        Corridor find(Vec start, Vec goal, boolean reverse, double margin) {
            return find(start, goal, reverse, margin, reverse ? 4 : 5);
        }

        Corridor find(Vec start, Vec goal, boolean reverse, double margin, int stride) {
            boolean ascent = end == End.SKY;
            boolean partial = end == End.FRONTIER;
            double lift = 1.5;
            while (end == End.LANDING && lift < 9 && clear(goal.withY(goal.y() + lift + 2))) lift++;
            var aim = end == End.LANDING ? goal.withY(goal.y() + lift) : goal;
            if (!ascent && line(start, aim, 1.25)) return new Corridor(List.of(start, aim), end);
            // A finer lattice anchored at the other end can reach doorways
            // missed on the outbound search. Only geometry runs backwards.
            var a = reverse ? aim : start;
            var b = reverse ? start : aim;
            // The frontier is a strip, not a particular column. A parallel
            // passage can leave the loaded area far to the side of the bearing.
            var axis = b.add(a.scale(-1)).withY(0);
            var forward = partial ? axis.scale(1 / axis.horizontal()) : Vec.ZERO;
            var queue = new PriorityQueue<Node>(Comparator.comparingDouble(Node::key));
            var best = new HashMap<Vec, Node>();
            var penalties = new HashMap<Vec, Integer>();
            var closed = new HashSet<Vec>();
            var root = new Node(a, 0, null, 0);
            queue.add(root);
            best.put(a, root);
            while (!queue.isEmpty() && remaining > 0) {
                var node = queue.remove();
                var p = node.p;
                if (best.get(p) != node || !closed.add(p)) continue;
                var gap = b.add(p.scale(-1));
                if (ascent) {
                    int h = map.heights.applyAsInt((int) floor(p.x()), (int) floor(p.z()));
                    if (h != Terrain.UNKNOWN_HEIGHT && p.y() >= h && wide(p.withY(p.y() + 2), 2)) {
                        // Carry the refined climb above the lip before turning
                        // back. A single open column can still be inside a ravine.
                        return shorten(node, p.withY(p.y() + (gentle ? 24 : 12)));
                    }
                }
                if (partial && (lateral ? gap.horizontal() < FRONTIER_WIDTH && Guidance.dot(gap, forward) < 13
                                        : gap.horizontal() < 13))
                    return shorten(node.parent, p);
                if (!ascent && !partial && length(gap) < 15 && line(p, b, 0)) {
                    var guide = shorten(node, b);
                    return reverse ? new Corridor(guide.path.reversed(), end) : guide;
                }
                for (int x = -1; x <= 1; x++)
                    for (int z = -1; z <= 1; z++)
                        for (int y = -1; y <= 1; y++) {
                            if (x == 0 && y == 0 && z == 0) continue;
                            var q = p.add(new Vec(x * stride, y * stride, z * stride));
                            var old = best.get(q);
                            double cost = node.cost + stride * sqrt(x * x + z * z + 1.9 * y * y);
                            if (closed.contains(q) || old != null && old.cost <= cost) continue;
                            if (gentle) {
                                cost += bend(node, x, y, z);
                                // A narrow throat can sit between two wide lattice nodes.
                                if (!wide(p.add(q).scale(.5), 1)) cost += LOOK;
                            }
                            int extra = penalties.computeIfAbsent(q, this::penalty);
                            if (extra < 0) continue;
                            cost += extra;
                            if (old != null && old.cost <= cost || !line(p, q, margin)) continue;
                            if (ascent && stride == CORNER_STEP && node.parent != null) {
                                cost += cornerCost(node, q);
                                if (old != null && old.cost <= cost) continue;
                            }
                            // For an exit any loaded surface column will do. Gain
                            // altitude even if the passage initially goes backwards.
                            var delta = b.add(q.scale(-1));
                            // Charge mostly for the distance to the strip. A
                            // small radial cost still favors a centered exit.
                            double estimate = lateral
                                    ? hypot(max(0, Guidance.dot(delta, forward)), delta.y()) + .1 * delta.horizontal()
                                    : length(delta);
                            double key = cost + (ascent ? -3 * q.y() + .4 * delta.horizontal()
                                    : 1.55 * estimate);
                            var next = new Node(q, cost, node, key);
                            best.put(q, next);
                            queue.add(next);
                        }
            }
            return null;
        }
    }
}
