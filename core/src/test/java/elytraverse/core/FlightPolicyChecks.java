package elytraverse.core;

import static elytraverse.core.Replay.Result.*;
import static elytraverse.core.Scenario.Action.IGNITE;

/** Only the simulated environment receives the actual pair of rocket lifetimes. */
final class FlightPolicyChecks {
    static Scenario platform(int n, int distance) {
        return platform(n, distance, Physics.DEFAULT_JUMP_POWER);
    }

    private static Scenario platform(int n, int distance, float jumpPower) {
        return Scenario.parseTask(
                """
                flight 1
                known -22 53 -20 22 180 %d
                fill 0 SOLID -3 63 -3 3 63 3
                fill 0 SOLID:pad -2 63 %d 2 63 %d
                start GROUND 0.5 64 0.5 0 0 0 0 0 %s
                gear 420 %d 0
                target pad 0.5 64 %s 0.6 0
                limits 550 %d 0.35 0.2
                """
                        .formatted(
                                Math.max(260, distance + 40),
                                distance - 2,
                                distance + 2,
                                jumpPower,
                                n,
                                distance + .5,
                                n));
    }

    static void verify(Scenario input, int level) {
        var report = FlightPolicy.solve(input, level, Planner.DEFAULT_STEPS);
        if (report.policy() == null || report.work() > Planner.DEFAULT_STEPS)
            throw new AssertionError(report);
        var preview = report.policy().preview();
        var initial = new Replay(input);
        initial.initial();
        int n = input.limits().rockets(), lo = 10 * (level + 1);
        for (int code = 0; code < (n == 2 ? 144 : 12); code++) {
            var cursor = report.policy().cursor();
            var world = initial.fork();
            int fire = -100, seq = code;
            var frame = world.frame(RUNNING);
            while (frame.result() == RUNNING) {
                var c = cursor.next();
                if (c.actions().contains(IGNITE)) fire = frame.tick() + 1;
                int age = frame.tick() + 1 - fire;
                int burn = age == Plan.DELAY ? lo + seq % 12 : 0;
                if (burn > 0) seq /= 12;
                frame = world.frame(world.step(c.look(), c.actions(), age == Plan.ACK, burn));
                var prediction = cursor.observe(frame.position(), frame.velocity());
                if (!frame.position().equals(prediction.position())
                        || !frame.velocity().equals(prediction.velocity())
                        || frame.result() != prediction.result()
                        || frame.thrust() != prediction.thrust()) throw new AssertionError(frame);
                if (code == 0 && !preview.actions().get(frame.tick() - 1).equals(c))
                    throw new AssertionError("preview");
            }
            if (frame.result() != SUCCESS || frame.requested() != n)
                throw new AssertionError(frame);
        }
    }

    static void main() {
        for (int level = 1; level <= 3; level++) {
            verify(platform(1, 100), level);
            verify(platform(2, 220), level);
        }
        verify(platform(1, 100, .42f + .2f), 1);
        var tiny = FlightPolicy.solve(platform(2, 220), 1, 10);
        if (tiny.policy() != null || tiny.work() > 10) throw new AssertionError("budget");
        System.out.println("Flight policy checks passed");
    }
}
