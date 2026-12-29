package elytraverse.core;

import static elytraverse.core.Terrain.*;

/** A residual burn in a short, sealed tunnel with no room for a straight hold. */
final class CoastChecks {
    private static final Scenario TASK = Scenario.parseTask("""
            flight 1
            known -64 0 -64 64 128 64
            start GLIDE 0.5 64 0.5 0 0 1.6 0 0
            gear 400 1 17
            target pad 0.5 64 48.5 0.6 0
            limits 200 1 0.35 0.2
            """);
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Terrain TUNNEL = new Terrain(TASK.known(), c ->
            Math.abs(c.x()) <= 1 && Math.abs(c.z()) <= 19 && c.y() >= 60 && c.y() <= 67 ? Block.AIR : WALL);

    private static boolean clear(int burn, Physics.Look first, int switchAfter) {
        var p = TASK.start().position();
        var v = TASK.start().velocity();
        for (int t = 1; t <= 25; t++) {
            var step = Physics.glide(v, t <= switchAfter ? first : TASK.start().look(), t <= burn);
            if (TUNNEL.sweep(p, step.move(), GLIDING, null).kind() != Kind.CLEAR) return false;
            p = p.add(step.move());
            v = step.velocity();
        }
        return true;
    }

    private static void coast(int burn) {
        var pilot = new Cruise(TASK, TUNNEL, 1);
        int t = 0;
        while (pilot.awaitingCoast()) {
            var before = pilot.frame();
            var decision = pilot.waitForCoast();
            var c = decision.command();
            if (++t > 17 || c == null || !c.actions().isEmpty())
                throw new AssertionError("burn " + burn + " tick " + t + " " + decision);
            var step = Physics.glide(before.velocity(), c.look(), t <= burn);
            if (t == 1 && step.velocity().horizontal() >= .4)
                throw new AssertionError("did not brake " + c);
            var frame = pilot.observeLive(step.velocity());
            if (frame.result() != Replay.Result.RUNNING || frame.mode() != Scenario.Mode.GLIDE
                    || !frame.position().equals(before.position().add(step.move()))
                    || !frame.velocity().equals(step.velocity()) || frame.requested() != 0)
                throw new AssertionError("coast mismatch " + frame);
        }
        // An early burnout is observable on the first unpowered tick.
        if (t != Math.min(17, burn + 1) || pilot.frame().boostLeft() != 0)
            throw new AssertionError("burn " + burn + " ended at " + t);
    }

    static void check() {
        // The longest burn alone rules out every fixed heading and pitch.
        for (int turn = -3; turn <= 4; turn++)
            for (int pitch : new int[] {0, -25, 25})
                if (clear(17, new Physics.Look(turn * 45, pitch), 25))
                    throw new AssertionError("unexpected straight exit");
        for (int burn = 6; burn <= 17; burn++)
            if (!clear(burn, new Physics.Look(180, 0), 8)) throw new AssertionError("turn " + burn);
        for (int burn = 6; burn <= 17; burn++) coast(burn);
    }

    public static void main(String[] args) {
        check();
    }
}
