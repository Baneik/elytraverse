package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

import java.util.List;

/** A covered gallery whose only throat falls between both ordinary search grids. */
final class MazeFlightChecks {
    private static final Scenario TASK = Scenario.parseTask("""
            flight 1
            known -128 0 -128 312 256 312
            start GROUND 0.5 64 0.5 0 0 0 0 0
            gear 432 8 0
            target pad 0.5 64 95.5 0.6 0
            limits 1200 8 0.35 0.2
            transition 2
            """);
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");

    private static Block gallery(Cell c) {
        int x = c.x(), y = c.y(), z = c.z();
        if (y == 63 && abs(x) <= 1 && abs(z - 95) <= 1) return PAD;
        if (y < 64 || y >= 74 || abs(x) > 10 || z < -10 || z > 109) return WALL;
        // Neither a four- nor a five-block stride from x=0 can enter.
        if (z >= 63 && z < 71 && (x < 1 || x > 3)) return WALL;
        return Block.AIR;
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private record Closure(int tick, int leg, int z, Block replacement) {}

    private static void fly(int delay, int duration, Closure change) {
        var closed = new boolean[1];
        var map = new Terrain(TASK.known(), c -> closed[0] && c.z() == change.z ? change.replacement : gallery(c));
        var pilot = new Cruise(TASK, map, 1);
        var real = new Replay(TASK, map);
        var frame = real.initial();
        int fire = -1000, leg = 0;
        while (frame.result() == Replay.Result.RUNNING) {
            if (change != null && frame.tick() == change.tick) {
                require(leg == change.leg, "unexpected leg before the blockage");
                closed[0] = true;
            }
            var d = pilot.decideLive(frame.tick() == 0, false);
            var command = d.command();
            if (frame.tick() == 0) {
                var estimate = pilot.estimate();
                require(d.targetKnown() && estimate.enough() && estimate.rockets() >= 2, "launch reserve");
                require(pilot.frame().equals(frame) && pilot.mazeLeg() == 1, "trial moved the live cursor");
            }
            if (closed[0]) {
                require(frame.position().z() < change.z && frame.tick() <= change.tick + 6, "stale route");
                if (command == null) {
                    require(pilot.mazeLeg() == 0, "kept a blocked leg");
                    var glide = new Start(Mode.GLIDE, frame.position(), frame.velocity(), frame.look());
                    var backup = Diversion.find(TASK, pilot.frame(), pilot.ignitionHoldUntil(), glide, 428,
                            c -> map.at(c.x(), c.y(), c.z()));
                    require(backup.route() != null, "no verified landing after the closure");
                    return;
                }
                require(command.actions().isEmpty(), "reignited toward a sealed gallery");
            } else {
                require(command != null && pilot.mazeLeg() >= leg && pilot.mazeLeg() > 0, "lost route");
                leg = pilot.mazeLeg();
            }
            if (command.actions().contains(Action.IGNITE)) fire = frame.tick() + 1;
            int age = frame.tick() + 1 - fire;
            frame = real.frame(real.step(command.look(), command.actions(), age == Plan.ACK,
                    age == delay ? duration : 0));
            var observed = pilot.observeLive(frame.velocity());
            require(observed.position().equals(frame.position()) && observed.velocity().equals(frame.velocity())
                    && observed.result() == frame.result(), "flight drift");
        }
        require(change == null && leg >= 2 && frame.result() == Replay.Result.SUCCESS
                && frame.stable() == 20 && frame.requested() == 1, "missed landing " + frame);
    }

    static void check() {
        for (int delay : new int[] {1, 2})
            for (int duration : new int[] {20, 31}) fly(delay, duration, null);
        for (var barrier : List.of(WALL, Block.UNKNOWN)) {
            var sealed = new Terrain(TASK.known(), c -> c.z() == 63 ? barrier : gallery(c));
            var pilot = new Cruise(TASK, sealed, 1);
            require(pilot.decide(true).command() == null && pilot.mazeLeg() == 0, "sealed departure");
            // Close the next leg before handoff, then the current leg after handoff.
            fly(1, 23, new Closure(32, 1, 63, barrier));
            fly(1, 23, new Closure(48, 2, 88, barrier));
        }
    }

    public static void main(String[] args) {
        check();
    }
}
