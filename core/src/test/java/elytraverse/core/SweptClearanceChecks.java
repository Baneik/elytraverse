package elytraverse.core;

import static elytraverse.core.Terrain.*;

/** Conservative clearance along the actual glide, including client substeps. */
final class SweptClearanceChecks {
    private static void margin(boolean expected, Vec a, Vec b) {
        if (Cruise.sweepsMargin(a, b, 0, 0, 0) != expected)
            throw new AssertionError("margin from " + a + " to " + b);
    }

    private static void corners() {
        // Both descents clear the lip. Reversing the same segment can lift
        // into the lip before the player has moved horizontally.
        var a = new Vec(-1.01, -.78, 2.46);
        var b = new Vec(-.06, -1.42, 1.36);
        margin(false, a, b);
        margin(true, b, a);
        margin(false, new Vec(2.68, -.48, .09), new Vec(1.21, -1.34, -.21));

        // The diagonal alone intersects. The next pairs only intersect on
        // the larger horizontal substep, once for each ordering.
        margin(true, new Vec(-2, 0, -2), new Vec(3, 0, 3));
        var p = new Vec(-2, 0, .5);
        var q = new Vec(.5, 0, 2.7);
        margin(true, p, q);
        margin(false, q, p);
        margin(true, new Vec(.5, 0, -2), new Vec(2.7, 0, .5));
        margin(false, new Vec(2.7, 0, .5), new Vec(.5, 0, -2));
        margin(true, new Vec(.5, 1.24, .5), new Vec(.5, 1.24, .5));
        margin(false, new Vec(.5, 1.25, .5), new Vec(.5, 1.25, .5));
    }

    // After a forced retreat in a rolling corridor, a checked forward
    // command has to win before the rest of the burn is spent in reverse.
    private static void rejoin() {
        var task = Scenario.parseTask("""
                flight 1
                known -64 0 -128 64 128 512
                start GLIDE 0.5 70 0.5 0 0 -1.3 180 0
                gear 420 12 18
                target pad 0.5 64 320.5 0.6 0
                limits 1000 12 0.35 0.2
                """);
        var wall = new Block(Shape.SOLID, "");
        var tunnel = new Terrain(task.known(), c -> Math.abs(c.z()) > 96 ? Block.UNKNOWN
                : Math.abs(c.x()) <= 18 && c.y() >= 64 && c.y() < 78 ? Block.AIR : wall);
        var pilot = new Cruise(task, tunnel, 1);
        var real = new Replay(task, tunnel);
        var f = real.initial();
        for (int i = 0; i < 4; i++) {
            var d = pilot.decide(false);
            var command = d.command();
            if (command == null || !command.actions().isEmpty())
                throw new AssertionError("no checked glide " + d);
            f = real.frame(real.step(command.look(), command.actions(), false, 0));
            var expected = pilot.observeLive(f.velocity());
            if (f.result() != Replay.Result.RUNNING || !f.position().equals(expected.position())
                    || !f.velocity().equals(expected.velocity()))
                throw new AssertionError("rejoin " + f);
        }
        if (f.position().z() <= task.start().position().z() || f.velocity().z() <= 0)
            throw new AssertionError("prolonged retreat " + f);
    }

    static void check() {
        corners();
        rejoin();
    }

    public static void main(String[] args) {
        check();
    }
}
