package elytraverse.core;

import static elytraverse.core.Guidance.dist;
import static java.lang.Math.*;

import java.util.ArrayList;
import java.util.List;

/** One flight's ordered bends. A forecast may advance only its own cursor. */
final class MazeRoute {
    private static final int LEG = 64, TAIL = 24, CAPTURE = 10;
    private final List<Vec> points;
    private final double[] arc;
    private double passed, issued;
    private boolean last;
    private int leg;

    MazeRoute(List<Vec> points) {
        this.points = List.copyOf(points);
        arc = new double[points.size()];
        for (int i = 1; i < arc.length; i++)
            arc[i] = arc[i - 1] + dist(points.get(i - 1), points.get(i));
    }

    private MazeRoute(MazeRoute source) {
        points = source.points;
        arc = source.arc;
        passed = source.passed;
        issued = source.issued;
        last = source.last;
        leg = source.leg;
    }

    MazeRoute copy() {
        return new MazeRoute(this);
    }

    boolean last() {
        return last;
    }

    int leg() {
        return leg;
    }

    double remaining() {
        return arc.length == 0 ? 0 : arc[arc.length - 1] - passed;
    }

    private Vec point(int i, double at) {
        var a = points.get(i);
        var b = points.get(i + 1);
        if (at <= arc[i]) return a;
        if (at >= arc[i + 1]) return b;
        return a.add(b.add(a.scale(-1)).scale((at - arc[i]) / (arc[i + 1] - arc[i])));
    }

    // A nearby return tunnel must not retire the outward leg. Project only
    // inside the issued span and stop at the first distant intervening bend.
    private double progress(Terrain map, Vec p) {
        double best = -1, error = Double.POSITIVE_INFINITY;
        Vec nearest = null;
        for (int i = 0; i + 1 < arc.length && arc[i] <= issued; i++) {
            if (arc[i + 1] < passed) continue;
            var a = points.get(i);
            var b = points.get(i + 1);
            double t = Corridor.projection(b.add(a.scale(-1)), p.add(a.scale(-1)));
            double at = clamp(arc[i] + (arc[i + 1] - arc[i]) * t, passed, issued);
            var q = point(i, at);
            double miss = dist(p, q);
            if (miss < error) {
                best = at;
                error = miss;
                nearest = q;
            }
            if (error <= CAPTURE && dist(p, b) > CAPTURE) break;
        }
        if (nearest == null || error > CAPTURE) return -1;
        if (map.sweep(p, nearest.add(p.scale(-1)), Terrain.GLIDING, null).kind() != Terrain.Kind.CLEAR)
            return -1;
        return best;
    }

    List<Vec> next(Terrain map, Vec actual) {
        last = false;
        if (remaining() <= 0) return List.of();
        double at = progress(map, actual);
        if (at < 0) return List.of();
        double length = arc[arc.length - 1];
        if (at >= length) {
            passed = at;
            return List.of();
        }
        double end = length - at < LEG + TAIL ? length : at + LEG;
        var result = new ArrayList<Vec>();
        result.add(actual);
        for (int i = 0; i + 1 < arc.length && arc[i] < end; i++) {
            if (arc[i + 1] <= at) continue;
            var q = point(i, end);
            if (!q.equals(result.getLast())) result.add(q);
        }
        if (result.size() < 2 || !Corridor.clearTrail(map, result)) return List.of();
        passed = at;
        issued = end;
        last = end == length;
        leg++;
        return List.copyOf(result);
    }
}
