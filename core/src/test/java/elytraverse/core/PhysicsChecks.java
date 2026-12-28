package elytraverse.core;

import elytraverse.core.Physics.Look;

public final class PhysicsChecks {
    static void near(String label, double expected, double actual) {
        if (!(Math.abs(expected - actual) < 1e-11)) {
            throw new AssertionError(label + " expected=" + expected + " actual=" + actual);
        }
    }

    static void report(String label, double expected, double actual) {
        near(label, expected, actual);
        System.out.println(label + " expected=" + expected + " actual=" + actual);
    }

    public static void main(String... args) {
        Look level = new Look(0, 0);
        var jump = Physics.travel(Vec.ZERO, true, true);
        report("jump.dy", 0.41999998688697815, jump.move().y());
        report("jump.vy", 0.33319999363422365, jump.velocity().y());

        var coast = Physics.glide(Vec.ZERO, level, false);
        report("coast.dy", -0.018 * 0.98f, coast.move().y());
        report("coast.dz", 0.0018 * 0.99f, coast.move().z());
        var reverse = Physics.glide(new Vec(0, 0, 1), new Look(180, 0), false);
        report("reverse.dz", 0.7982 * 0.99f, reverse.move().z());
        var powered = Physics.glide(Vec.ZERO, level, true);
        report("ignition.dz", 0.0018 * 0.99f, powered.move().z());
        report("ignition.vz", 0.85 + 0.0009 * 0.99f, powered.velocity().z());
        var tilted = Physics.glide(new Vec(0.2, -0.1, 0.3), new Look(37, -45), true);
        near("quantized sight", 0.6268980818744248, tilted.velocity().z());
        near("continuous lift", -0.10766895379574921, tilted.move().y());
        var slide = Physics.slide(new Vec(0, 0, 0.25), level, 3, 2);
        report("upright.dz", 0.25, slide.move().z());
        report("upright.vz", 0.1365000158548355, slide.velocity().z());
        var late = Physics.slide(new Vec(0, 0, 0.25), level, 5, 4);
        near("delayed transition", slide.velocity().z(), late.velocity().z());
        near("one airborne drag", 0.25 * 0.91f, Physics.slide(new Vec(0, 0, 0.25), level, 6, 4).velocity().z());

        var tiny = Physics.glide(new Vec(0.002, -0.002, 0.002), level, false);
        near("zero tiny speeds", coast.move().z(), tiny.move().z());
        near("joint threshold", 0.9 * 0.99f * 0.0022,
                Physics.glide(new Vec(0.0022, 0, 0.0022), level, false).move().x());
        near("inclusive threshold", 0.9 * 0.99f * 0.003,
                Physics.glide(new Vec(0.003, 0, 0), level, false).move().x());

        // Cardinal headings preserve exact symmetry. Other headings can round to adjacent bins.
        Vec v = new Vec(0.2, -0.12, 0.7);
        Vec rotated = new Vec(-0.7, -0.12, 0.2);
        Vec mirror = new Vec(-0.2, -0.12, 0.7);
        for (int i = 0; i <= 90; i++) {
            double yaw = (i % 3 - 1) * 90, pitch = i * 2 - 90;
            boolean thrust = i >= 11 && i < 30;
            v = Physics.glide(v, new Look(yaw, pitch), thrust).velocity();
            rotated = Physics.glide(rotated, new Look(yaw + 90, pitch), thrust).velocity();
            mirror = Physics.glide(mirror, new Look(-yaw, pitch), thrust).velocity();
            near("rotated x", -v.z(), rotated.x());
            near("rotated y", v.y(), rotated.y());
            near("rotated z", v.x(), rotated.z());
            near("mirror x", -v.x(), mirror.x());
            near("mirror y", v.y(), mirror.y());
            near("mirror z", v.z(), mirror.z());
        }
    }
}
