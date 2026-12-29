package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** An elevated pad only four blocks away still requires a full rocket. */
final class ShortApproachChecks {
    private static final Block ROCK = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");

    static void check() {
        for (int delay = Plan.ACK; delay <= Plan.DELAY; delay++)
            for (int burn = Plan.BURN; burn <= Plan.BURN + 11; burn++)
                fly(delay, burn, false);
        // A seven-block-wide slot cannot accommodate the preferred arc.
        fly(Plan.ACK, Plan.BURN, true);
        fly(Plan.DELAY, Plan.BURN + 11, true);
    }

    private static void fly(int delay, int burn, boolean walls) {
        var start = new Start(Mode.GROUND, new Vec(.5, 64, .5), Vec.ZERO, new Physics.Look(0, 0));
        var goal = new Target("pad", new Vec(.5, 76, 4.5), .6, 0, 1);
        var task = new Scenario(new Box(new Cell(-96, 0, -96), new Cell(96, 255, 96)),
                start, new Gear(400, 1, 0), goal, new Limits(800, 1, .35, .2),
                2, List.of(), Map.of(), Set.of(), Map.of(), Set.of());
        var terrain = new Terrain(task.known(), c -> {
            if (walls && abs(c.x()) >= 4) return ROCK;
            if (abs(c.x()) <= 1 && abs(c.z() - 4) <= 1 && c.y() == 75) return PAD;
            return abs(c.x()) <= 1 && abs(c.z()) <= 1 && c.y() == 63 ? ROCK : Block.AIR;
        });
        var pilot = new Cruise(task, terrain, 1);
        var sim = new Replay(task, terrain);
        var f = sim.initial();
        int fire = -100, crossings = 0;
        double last = start.position().z() - goal.center().z();
        Vec previous = Vec.ZERO;
        String label = "short approach delay=" + delay + " burn=" + burn + " walls=" + walls;
        while (f.result() == Replay.Result.RUNNING) {
            var decision = pilot.decide(false);
            var command = decision.command();
            if (command == null || f.tick() == 0 && !pilot.estimate().enough())
                throw new AssertionError(label + " " + decision.status());
            if (command.actions().contains(Action.IGNITE)) fire = f.tick() + 1;
            int age = f.tick() + 1 - fire;
            var next = sim.frame(sim.step(command.look(), command.actions(), age == Plan.ACK,
                    age == delay ? burn : 0));
            var predicted = pilot.observeLive(next.velocity());
            if (!predicted.position().equals(next.position()) || !predicted.velocity().equals(next.velocity()))
                throw new AssertionError(label + " prediction drift at " + next.tick());
            if (!walls && f.mode() == Mode.GLIDE && next.mode() == Mode.GLIDE) {
                var move = next.position().add(f.position().scale(-1));
                if (previous.horizontal() > .1 && move.horizontal() > .1
                        && previous.x() * move.x() + previous.z() * move.z() < 0)
                    throw new AssertionError(label + " reversal at " + next.tick());
                previous = move;
                if (f.thrust() && next.thrust()
                        && Guidance.dist(Physics.prepare(f.look()).sight(), Physics.prepare(next.look()).sight())
                                > 2 * sin(toRadians(10.1)))
                    throw new AssertionError(label + " sharp turn at " + next.tick());
                // Ignore jitter within the permitted landing radius.
                double offset = next.position().z() - goal.center().z();
                if (abs(offset) > goal.radius()) {
                    if (offset * last < 0) crossings++;
                    last = offset;
                }
            }
            f = next;
        }
        if (f.result() != Replay.Result.SUCCESS || f.requested() != 1 || crossings > 2)
            throw new AssertionError(label + " crossings=" + crossings + " " + f);
    }
}
