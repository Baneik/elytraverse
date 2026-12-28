package elytraverse.core;

import static elytraverse.core.Scenario.*;

import static java.lang.Math.*;

import java.util.*;

/** One centre and independent Euclidean horizontal / absolute vertical radii. */
record Tube(Vec p, Vec v, double x, double y, double s, double w, double sx, double sz) {
    Tube(Vec p, Vec v, double x, double y, double s, double w) {
        this(p, v, x, y, s, w, s, s);
    }

    Tube(Vec p, Vec v) {
        this(p, v, 0, 0, 0, 0);
    }

    static double sep(Vec a, Vec b) {
        return hypot(a.x() - b.x(), a.z() - b.z());
    }

    static final double POS = 2e-8, VEL = 2e-12;

    Tube include(Tube z) {
        return new Tube(
                p,
                v,
                max(x, z.x + sep(z.p, p) + VEL),
                max(y, z.y + abs(z.p.y() - p.y()) + VEL),
                max(s, z.s + sep(z.v, v) + VEL),
                max(w, z.w + abs(z.v.y() - v.y()) + VEL));
    }

    Tube next(Physics.Look look, boolean powered) {
        var a = Physics.prepare(look);
        var b = Physics.glide(v, a, powered);
        // Piecewise trim can jump. Include zero and the untrimmed set if necessary.
        Vec trimmed = Physics.trim(v);
        boolean axis = Physics.MODEL == Physics.Model.AXIS;
        double hx = axis ? trimRadius(abs(v.x()), sx, abs(trimmed.x())) : 0;
        double hz = axis ? trimRadius(abs(v.z()), sz, abs(trimmed.z())) : 0;
        double h = axis ? hypot(hx, hz) : trimRadius(v.horizontal(), s, trimmed.horizontal());
        // Within a single trim region the map is a projection. Preserve the
        // Euclidean bound there, and propagate component bounds across jumps.
        if (axis && abs(abs(v.x()) - Physics.MIN_SPEED) > sx + VEL
                && abs(abs(v.z()) - Physics.MIN_SPEED) > sz + VEL) h = min(h, s);
        double j = trimRadius(abs(v.y()), w, abs(trimmed.y()));
        double lift = a.heading() == null ? 0 : a.lift(),
                climb = a.heading() == null ? 0 : max(0, a.sight().y());
        // Steering and the climb cost both multiply the same speed along the heading.
        // The dive term is constant zero when the whole interval is rising.
        double dive = trimmed.y() - j > .08 * (1 - .75 * lift) + VEL ? 0 : lift;
        double ds = (.990001 - .035639 * climb) * h + .089101 * dive * j + VEL;
        double dw =
                .980001
                                * ((trimmed.y() + j <= .08 * (1 - .75 * lift) - VEL
                                                        ? 1 - .1 * lift
                                                        : 1)
                                                * j
                                        + .128 * climb * h)
                        + VEL;
        double k = powered ? .5 : 1;
        double dx = ds, dz = ds;
        if (axis) {
            double along = (.099001 - .035639 * climb) * h + .089101 * dive * j;
            dx = min(ds, (a.heading() == null ? .990001 * hx
                    : .891001 * hx + abs(a.heading().x()) * along) + VEL);
            dz = min(ds, (a.heading() == null ? .990001 * hz
                    : .891001 * hz + abs(a.heading().z()) * along) + VEL);
            ds = min(ds, hypot(dx, dz));
        }
        return new Tube(
                p.add(b.move()),
                b.velocity(),
                x + ds + POS,
                y + dw + POS,
                k * ds + VEL,
                k * dw + VEL,
                k * dx + VEL,
                k * dz + VEL);
    }

    private static double trimRadius(double r, double d, double actual) {
        if (r + d < Physics.MIN_SPEED - VEL) return 0;
        if (r - d > Physics.MIN_SPEED + VEL) return d;
        return actual == 0 ? r + d + VEL : max(d, r) + VEL;
    }

    // Bound the whole swept body by an axis-aligned box. Unknown space fails closed.
    boolean clearTo(Tube n, Terrain map, Scenario task, boolean touch) {
        if (!(v.horizontal() + s < 10 && abs(v.y()) + w < 10 && n.x < 3 && n.y < 3)) return false;
        double dx = n.x + Terrain.HALF_WIDTH + POS;
        int x0 = (int) floor(min(p.x(), n.p.x()) - dx), x1 = (int) floor(max(p.x(), n.p.x()) + dx);
        int z0 = (int) floor(min(p.z(), n.p.z()) - dx), z1 = (int) floor(max(p.z(), n.p.z()) + dx);
        int y0 = (int) floor(min(p.y(), n.p.y()) - n.y - POS);
        int y1 = (int) floor(max(p.y(), n.p.y()) + n.y + Terrain.GLIDING + POS);
        if (touch) {
            double Y = task.target().center().y(), speed = n.v.horizontal() + n.s + VEL;
            if (Y != floor(Y)
                    || p.y() - y <= Y + POS
                    || n.p.y() + n.y >= Y - POS
                    || speed > task.limits().horizontal()
                    || speed >= Physics.MIN_SPEED - VEL
                    || -n.v.y() + n.w + VEL > task.limits().descent()
                    || max(task.target().distance(p), task.target().distance(n.p)) + n.x + POS
                            >= task.target().radius()) return false;
            y0 = (int) Y;
            y1 = max(y1, (int) floor(Y + Terrain.STANDING + POS));
        }
        for (int i = x0; i <= x1; i++)
            for (int k = z0; k <= z1; k++) {
                if (touch) {
                    var block = map.at(i, y0 - 1, k);
                    if (block.shape() != Terrain.Shape.SOLID
                            || !block.surface().equals(task.target().surface())) return false;
                }
                for (int j = y0; j <= y1; j++)
                    if (map.at(i, j, k).shape() != Terrain.Shape.AIR) return false;
            }
        return true;
    }
}
