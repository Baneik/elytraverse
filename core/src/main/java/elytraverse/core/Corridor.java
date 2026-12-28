package elytraverse.core;

import static java.lang.Math.*;

import java.util.*;

/** A spatial guide only. Cruise checks the swept body, thrust and braking independently. */
final class Corridor {
    static final int RANGE = 224;
    private static final int LOOK = 7;
    private final List<Vec> path;
    private enum End { LANDING, FRONTIER, SKY }
    private final End end;
    enum Tracking { NORMAL, CLOSE, COAST }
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

    Corridor follow(Tracking mode) {
        return new Corridor(path, end, mode);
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

    boolean samePath(Corridor other) {
        return other != null && path.equals(other.path);
    }

    boolean sameReach(Vec previous, Vec next) {
        return end == End.LANDING && previous != null && next != null
                && Guidance.dist(previous, next) < LOOK;
    }

    double approachHeight(Vec goal) {
        // Hold back half a block below the final aim point so the
        // close-range controller cannot resume a climb into a low roof.
        if (end == End.SKY) return Double.POSITIVE_INFINITY;
        return end == End.FRONTIER ? goal.y() + 8 : min(path.getLast().y() - .5, goal.y() + 8);
    }

    boolean nearFrontier(Vec p, double distance) {
        return end == End.FRONTIER && path.getLast().add(p.scale(-1)).horizontal() < distance;
    }

    boolean retreats(Vec p, Vec goal) {
        return end == End.LANDING && length(ahead(p, false).add(goal.scale(-1))) > length(p.add(goal.scale(-1)));
    }

    boolean refresh(Vec p, boolean finalVisible) {
        return end == End.FRONTIER && finalVisible || nearFrontier(p, REFRESH)
                || length(ahead(p, false).add(p.scale(-1))) > LOOK + 3;
    }

    // A provisional waypoint must never turn a forecast back toward an
    // already crossed frontier, including during the resource estimate.
    boolean active(Vec p) {
        if (end == End.SKY) return p.y() <= path.getLast().y() - 6;
        if (end == End.LANDING) return true;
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

    private static double projection(Vec delta, Vec p) {
        double square = delta.x() * delta.x() + delta.y() * delta.y() + delta.z() * delta.z();
        double dot = delta.x() * p.x() + delta.y() * p.y() + delta.z() * p.z();
        return square < 1e-6 ? 1 : clamp(dot / square, 0, 1);
    }

    // A short lead avoids cutting across the inside wall. Leave one tick
    // of extra travel at speed to damp rapid corrections near the next node.
    Vec aim(Vec p, Vec v) {
        return ahead(p, false, switch (tracking) {
            case NORMAL -> LOOK;
            case COAST -> LOOK - 1;
            case CLOSE -> clamp(2.5 + length(v), 3, LOOK);
        });
    }

    Vec ahead(Vec p, boolean observed) {
        return ahead(p, observed, LOOK);
    }

    // Project onto the remaining polyline, then follow it by arc length. Only
    // the observed position may retire a segment. Forecast branches share it.
    private Vec ahead(Vec p, boolean observed, double lead) {
        int best = first;
        double fraction = 0, error = Double.POSITIVE_INFINITY;
        for (int i = first; i + 1 < path.size(); i++) {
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

    // Seek an open point near the forward edge of the loaded region. No
    // height or support is inferred for the destination outside this view.
    static Corridor extend(Terrain map, Vec p, Vec goal, boolean ground,
            boolean finalVisible, boolean narrow) {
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
        return new Search(map, End.FRONTIER).find(start, toward, false, ground && !narrow ? 1 : 0);
    }

    private record Node(Vec p, double cost, Node parent, double key) {}

    private static final class Search {
        private final Terrain map;
        private final End end;
        private final boolean gentle;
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
            return true;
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
                if (partial && gap.horizontal() < 13) return shorten(node.parent, p);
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
                            double key = cost + (ascent ? -3 * q.y() + .4 * delta.horizontal()
                                    : 1.55 * length(delta));
                            var next = new Node(q, cost, node, key);
                            best.put(q, next);
                            queue.add(next);
                        }
            }
            return null;
        }
    }
}
