package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;

final class PushRecoveryChecks {
    private static final Vec PUSH = new Vec(.012, 0, 0);

    private static void require(boolean test, String message) {
        if (!test) throw new AssertionError(message);
    }

    // A new wall may appear between the observation and the recovery check.
    // The independent flight still uses the original world.
    private static final class Space {
        Block change;

        Block read(Cell cell) {
            if (change != null && cell.z() >= 14) return change;
            return cell.y() >= 64 ? Block.AIR : new Block(Shape.SOLID, "pad");
        }
    }

    private static void flight(int delay, int burn, int tick, Vec push, Block change, int expected) {
        var task = FlightPolicyChecks.platform(8, 130);
        var space = new Space();
        var pilot = new Cruise(task, new Terrain(task.known(), space::read), 1);
        var real = new Replay(task, new Terrain(task.known(), new Space()::read));
        var f = real.initial();
        int fire = -100;
        while (f.result() == Replay.Result.RUNNING) {
            var d = pilot.decideLive(false, false);
            var c = d.command();
            require(c != null, d.status());
            if (c.actions().contains(Action.IGNITE)) fire = f.tick() + 1;
            int age = f.tick() + 1 - fire;
            f = real.frame(real.step(c.look(), c.actions(), age == Plan.ACK, age == delay ? burn : 0));
            if (f.tick() == tick) {
                var v = f.velocity().add(push);
                var original = pilot.observeLive(v);
                space.change = change;
                int work = pilot.recoverPush(f.position(), v);
                require(Integer.signum(work) == expected && Math.abs(work) <= 256,
                        "work " + work + " at tick " + tick + " delay " + delay + " burn " + burn);
                require(pilot.recoverPush(f.position(), v) == 0, "duplicate attempt");
                if (work <= 0) {
                    require(pilot.frame() == original, "failed recovery moved the pilot");
                    return;
                }
                require(real.applyPush(f.position(), v), "independent observation");
                f = real.frame(f.result());
                require(pilot.frame().boostLeft() == original.boostLeft()
                        && pilot.frame().requested() == original.requested()
                        && pilot.frame().available() == original.available()
                        && pilot.frame().tick() == original.tick(), "reset resource or clock");
            } else pilot.observeLive(f.velocity());
            require(f.position().equals(pilot.frame().position()) && f.velocity().equals(pilot.frame().velocity()),
                    "lost observation");
        }
        require(f.result() == Replay.Result.SUCCESS && f.requested() == 1, "failed to land");
    }

    static void check() {
        for (int delay = 1; delay <= 2; delay++)
            for (int burn = 20; burn <= 32; burn++) flight(delay, burn, 10, PUSH, null, 1);
        flight(2, 24, 4, PUSH, null, 0);
        flight(3, 24, 10, PUSH, null, 0);
        flight(2, 24, 12, PUSH, null, 0);
        flight(2, 24, 10, new Vec(.026, 0, 0), null, 0);
        flight(2, 24, 10, PUSH.withY(.001), null, 0);
        flight(2, 24, 10, PUSH, Block.UNKNOWN, -1);
        flight(2, 24, 10, PUSH, new Block(Shape.SOLID, ""), -1);
    }
}
