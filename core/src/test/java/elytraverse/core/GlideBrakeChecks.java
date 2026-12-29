package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

final class GlideBrakeChecks {
    private static final Scenario TASK = Scenario.parseTask("""
            flight 1
            known -128 0 -128 127 180 220
            start GROUND 0.5 64 0.5 0 0 0 0 0
            gear 428 8 0
            target pad 0.5 48 100.5 0.6 0
            limits 1000 8 0.35 0.2
            transition 2
            """);
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");

    // A raised offset gate precedes a steep ramp. The roof follows the slope
    // three blocks later, leaving room to brake at the lip.
    private static Block ramp(Cell c) {
        int x = c.x(), y = c.y(), z = c.z();
        if (y == 47 && abs(x) <= 1 && abs(z - 100) <= 1) return PAD;
        int floor = 64 - 16 * clamp(z - 44, 0, 12) / 12;
        int roof = 76 - 16 * clamp(z - 47, 0, 12) / 12;
        if (abs(x) > 11 || z < -15 || z > 115 || y < floor || y >= roof) return WALL;
        if (z >= 28 && z < 33 && (x < -3 || x > -1 || y < floor + 2)) return WALL;
        return Block.AIR;
    }

    static void check() {
        fly(27);
        fly(31);
    }

    private static void fly(int burn) {
        var map = new Terrain(TASK.known(), GlideBrakeChecks::ramp);
        var pilot = new Cruise(TASK, map, 1);
        var real = new Replay(TASK, map);
        var f = real.initial();
        int fire = -1000;
        boolean checked = false;
        while (f.result() == Replay.Result.RUNNING) {
            var d = pilot.decideLive(true, false);
            var c = d.command();
            if (c == null) throw new AssertionError("lost ramp " + d.status());
            if (c.actions().contains(Action.IGNITE)) fire = f.tick();
            if (burn == 27 && f.tick() == 34) {
                var aim = pilot.corridorAim();
                // Rounded physics still needs to pull up. It must regain forward
                // control immediately, even with a similarly small residual.
                boolean lifting = f.look().pitch() < 0;
                if (aim == null || pilot.awaitingCoast() || !c.actions().isEmpty()
                        || !Cruise.mayLeaveOwner(f.velocity().scale(Plan.DELAY)) || !d.ignitionDeferred()
                        || aim.add(f.position().scale(-1)).add(f.velocity().scale(-3)).horizontal() > .25
                        || Guidance.dot(Physics.prepare(f.look()).sight(), f.velocity().withY(0)) >= 0
                        || c.look().pitch() <= f.look().pitch() || d.work() > 1800
                        || (lifting ? Guidance.dot(Physics.prepare(c.look()).sight(), f.velocity().withY(0)) <= 0
                                    : c.look().yaw() != f.look().yaw() || d.preview().size() != 19))
                    throw new AssertionError("wrong control at the lip " + f + " " + c);
                checked = true;
            }
            if (burn == 31 && f.tick() == 71) {
                // The longest burn crosses the pad at speed. Leave enough
                // braking for a short approach without turning all the way back.
                double turn = abs(IEEEremainder(c.look().yaw() - f.look().yaw(), 360));
                if (pilot.frame().boostLeft() != 1 || f.velocity().horizontal() <= 1.5
                        || turn > 135 + 1e-6 || !c.actions().isEmpty() || d.preview().size() != 19)
                    throw new AssertionError("wrong turn over the pad " + f + " " + c);
                checked = true;
            }
            int age = f.tick() - fire;
            f = real.frame(real.step(c.look(), c.actions(), age == Plan.ACK, age == 2 ? burn : 0));
            var observed = pilot.observeLive(f.velocity());
            if (!observed.position().equals(f.position()) || observed.result() != f.result())
                throw new AssertionError("ramp drift " + f);
        }
        if (!checked || f.result() != Replay.Result.SUCCESS || f.stable() != 20 || f.requested() != 2
                || burn == 31 && f.tick() > 140)
            throw new AssertionError("ramp landing " + f);
    }

    public static void main(String[] args) {
        check();
    }
}
