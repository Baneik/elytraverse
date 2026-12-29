package elytraverse.core;

import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

/** The last impulse is uncertain while climbing towards a low ceiling. */
final class LastImpulseChecks {
    private static final Scenario TASK = Scenario.parseTask("""
            flight 1
            known -128 0 -128 312 256 312
            start GLIDE 0.5 64 0.5 0 0.4 1 0 0
            gear 428 8 1
            target pad 0.5 52 32.5 0.6 0
            limits 1200 8 0.35 0.2
            transition 2
            """);
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");

    private static void fly(boolean powered) {
        var map = new Terrain(TASK.known(), c -> {
            if (c.y() == 51 && abs(c.x()) <= 1 && abs(c.z() - 32) <= 1) return PAD;
            return c.y() >= 67 || c.y() < 46 ? WALL : Block.AIR;
        });
        var pilot = new Cruise(TASK, map, 1);
        var real = new Replay(TASK, map);
        if (!powered) real = real.coast();
        var frame = real.initial();
        while (frame.result() == Replay.Result.RUNNING) {
            var decision = pilot.decideLive(frame.tick() == 0, false);
            var cmd = decision.command();
            if (cmd == null || !cmd.actions().isEmpty())
                throw new AssertionError("lost glide " + powered + " " + decision);
            if (frame.tick() == 0 && (cmd.look().pitch() <= 0 || decision.preview().isEmpty()))
                throw new AssertionError("expected a checked dive");
            frame = real.frame(real.step(cmd.look(), cmd.actions(), false, 0));
            var observed = pilot.observeLive(frame.velocity());
            if (!observed.position().equals(frame.position()) || !observed.velocity().equals(frame.velocity())
                    || observed.result() != frame.result()) throw new AssertionError("impulse drift");
        }
        if (frame.result() != Replay.Result.SUCCESS || frame.stable() != 20)
            throw new AssertionError("missed lower pad " + frame);
    }

    static void check() {
        fly(false);
        fly(true);
    }
}
