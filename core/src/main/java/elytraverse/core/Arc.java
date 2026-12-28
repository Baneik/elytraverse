package elytraverse.core;

import static elytraverse.core.Guidance.*;
import static elytraverse.core.Physics.Look;

import static java.lang.Math.*;

/**
 * Fit any sequence of guaranteed powered attitudes to an endpoint. Linear response suggests control
 * changes; only the tube authorizes them.
 */
final class Arc {
    static final Vec X = new Vec(1, 0, 0), Y = new Vec(0, 1, 0), Z = new Vec(0, 0, 1);
    static final Vec[] AXES = {X, Y, Z};
    static final Vec ZERO = Vec.ZERO;
    int left, work;

    final Look[] original;
    final int mutable;

    final Gain gain;

    static Vec sub(Vec a, Vec b) {
        return a.add(b.scale(-1));
    }

    static double inf(Vec a) {
        return max(abs(a.x()), max(abs(a.y()), abs(a.z())));
    }

    void charge(int n) {
        check(n <= left, "LIMIT");
        left -= n;
        work += n;
    }

    Arc(Tube entry, Look[] path, int mutable, int limit) {
        left = limit;
        original = path;
        this.mutable = mutable;

        gain = linear(entry.v(), path);
    }

    static Look shift(Look l, double yaw, double pitch) {
        return new Look(l.yaw() + yaw, clamp(l.pitch() + pitch, -89.999, 89.999));
    }

    record Mat(Vec a, Vec b, Vec c) {
        Vec apply(Vec v) {
            return a.scale(v.x()).add(b.scale(v.y())).add(c.scale(v.z()));
        }

        Vec solve(Vec v) {
            Vec n = cross(b, c);
            double det = dot(a, n);
            if (abs(det) < 1e-24) return ZERO;
            return new Vec(dot(n, v), dot(cross(c, a), v), dot(cross(a, b), v)).scale(1 / det);
        }
    }

    record Gain(Vec[] columns, Mat gram) {
        Look[] update(Look[] plan, Vec error) {
            Vec t = gram.solve(error);
            var out = plan.clone();
            double scale = 1;
            for (var c : columns) scale = max(scale, abs(dot(c, t)) / 13);
            for (int i = 0; i < columns.length / 2; i++)
                out[i] =
                        shift(
                                plan[i],
                                dot(columns[2 * i], t) / scale,
                                dot(columns[2 * i + 1], t) / scale);
            return out;
        }
    }

    // Partial derivative of final displacement from one local perturbation.
    static Vec response(Physics.Step plus, Physics.Step minus, Mat next, double delta) {
        return sub(plus.move(), minus.move())
                .add(next.apply(sub(plus.velocity(), minus.velocity())))
                .scale(1 / delta);
    }

    Gain linear(Vec startV, Look[] plan) {
        int n = plan.length;
        charge(7 * n + 4 * mutable);
        Vec[] v = new Vec[n + 1];
        v[0] = startV;
        for (int i = 0; i < n; i++) v[i + 1] = Physics.glide(v[i], plan[i], true).velocity();
        Mat next = new Mat(ZERO, ZERO, ZERO);
        Vec[] cols = new Vec[mutable * 2];
        for (int i = n - 1; i >= 0; i--) {
            Look l = plan[i];
            if (i < mutable) {
                double h = .2;
                cols[2 * i] =
                        response(
                                Physics.glide(v[i], shift(l, h, 0), true),
                                Physics.glide(v[i], shift(l, -h, 0), true),
                                next,
                                2 * h);
                cols[2 * i + 1] =
                        response(
                                Physics.glide(v[i], shift(l, 0, h), true),
                                Physics.glide(v[i], shift(l, 0, -h), true),
                                next,
                                2 * h);
            }
            Vec[] a = new Vec[3];
            for (int j = 0; j < 3; j++) {
                var dv = AXES[j].scale(1e-5);
                a[j] =
                        response(
                                Physics.glide(v[i].add(dv), l, true),
                                Physics.glide(sub(v[i], dv), l, true),
                                next,
                                2e-5);
            }
            next = new Mat(a[0], a[1], a[2]);
        }
        double damp = 1e-6;
        Vec a = X.scale(damp), b = Y.scale(damp), c = Z.scale(damp);
        for (var d : cols) {
            a = a.add(d.scale(d.x()));
            b = b.add(d.scale(d.y()));
            c = c.add(d.scale(d.z()));
        }
        return new Gain(cols, new Mat(a, b, c));
    }

    Tube run(Tube x, Look[] path) {
        charge(path.length);
        Vec p = x.p(), v = x.v();
        for (var l : path) {
            var z = Physics.glide(v, l, true);
            p = p.add(z.move());
            v = z.velocity();
        }
        return new Tube(p, v);
    }

    Look[] fit(Tube x, Vec goal, double tolerance, boolean update) {
        Look[] path = original, best = path;
        Gain m = gain;
        double score = Double.POSITIVE_INFINITY;

        for (int j = 0; j < 6; j++) {
            var y = run(x, path);
            Vec e = sub(goal, y.p());
            double d = inf(e);
            if (d < score) {
                score = d;
                best = path;
            }
            if (d <= tolerance || j == 5) break;
            if (update && (j == 2 || j == 4)) m = linear(x.v(), path);
            path = m.update(path, e);
        }
        return best;
    }

    static boolean clear(Terrain map, Tube a, Tube b) {
        Vec p = a.p(), q = b.p(), d = sub(q, p);
        if (!(a.v().horizontal() + a.s() < 10
                && abs(a.v().y()) + a.w() < 10
                && b.x() < 4
                && b.y() < 4)) return false;
        double h = Terrain.HALF_WIDTH + b.x() + Tube.POS, u = b.y() + Tube.POS;
        int x0 = (int) floor(min(p.x(), q.x()) - h), x1 = (int) floor(max(p.x(), q.x()) + h);
        int z0 = (int) floor(min(p.z(), q.z()) - h), z1 = (int) floor(max(p.z(), q.z()) + h);
        int y0 = (int) floor(min(p.y(), q.y()) - u),
                y1 = (int) floor(max(p.y(), q.y()) + Terrain.GLIDING + u);
        for (int i = x0; i <= x1; i++)
            for (int k = z0; k <= z1; k++)
                for (int j = y0; j <= y1; j++) {
                    var b0 = map.at(i, j, k);
                    if (b0.shape() == Terrain.Shape.AIR) continue;

                    var sx = Terrain.Span.inside(p.x(), d.x(), i - h, i + 1 + h);
                    var sz = Terrain.Span.inside(p.z(), d.z(), k - h, k + 1 + h);
                    var sy =
                            Terrain.Span.inside(
                                    p.y(), d.y(), j - Terrain.GLIDING - u, j + b0.height() + u);
                    if (sx.intersect(sz).intersect(sy).crossesTick()) return false;
                }
        return true;
    }
}
