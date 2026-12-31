package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

/** A newly obstructed departure with a low slit and a wide exit off to the left. */
final class StalledExplorationChecks {
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");
    private static final Scenario TASK = Scenario.parseTask("""
            flight 1
            known -128 0 -100 128 200 600
            start GROUND 0.5 89 0.5 0 0 0 0 0
            gear 424 8 0
            target pad 0.5 75 116.5 0.6 0
            limits 1200 8 0.35 0.2
            """);

    private static final class Room {
        int elapsed;
        double center;

        Block read(Cell c) {
            int x = c.x(), y = c.y(), z = c.z();
            if (z > center + 96) return Block.UNKNOWN;
            if (y == 74 && abs(z - 116) <= 1 && abs(x) <= 1) return PAD;
            if (y >= 101 || y < 64 || abs(x) > 40 || z < -20 || z > 125
                    || z < 4 && abs(x) <= 3 && y < 89) return WALL;
            if (elapsed >= 6 && z >= 22 && z <= 24 && x > -12
                    && (abs(x + 6) > 3 || y < 76 || y >= 80)) return WALL;
            return Block.AIR;
        }
    }

    private static Replay.Frame glide(int tick, int rockets, Vec p) {
        return new Replay.Frame(tick, 0, Mode.GLIDE, p, Vec.ZERO, new Physics.Look(0, 0), rockets,
                8 - rockets, false, false, 0, false, -1, null, null, 0, null, Replay.Result.RUNNING, 0);
    }

    private static void guards() {
        var memory = new Exploration();
        var p = new Vec(.5, 90, .5);
        var goal = TASK.target().center();
        memory.observe(p);
        var f = glide(100, 2, p);
        if (memory.stalled(glide(0, 0, p), goal) || memory.stalled(glide(80, 1, p), goal)
                || !memory.stalled(f, goal)) throw new AssertionError("stall detection");
        var room = new Room();
        room.elapsed = f.tick();
        var map = new Terrain(TASK.known(), room::read);
        if (memory.breakLoop(map, f, goal, 2, 500) || memory.breakLoop(map, f, goal, 6, 110))
            throw new AssertionError("spent the reserve");
        var unseen = new Terrain(TASK.known(), c -> Block.UNKNOWN);
        if (memory.breakLoop(unseen, f, goal, 6, 500) || memory.stalled(f, goal))
            throw new AssertionError("unloaded obstruction or duplicate probe");
        var coast = glide(124, 2, new Vec(.5, 90, 12.5));
        if (!memory.stalled(coast, goal) || memory.breakLoop(map, coast, goal, 6, 500)
                || memory.stalled(glide(140, 2, coast.position()), goal)
                || !memory.stalled(glide(148, 2, coast.position()), goal))
            throw new AssertionError("defer one probe while the glide recovers");
        if (memory.stalled(glide(150, 2, new Vec(.5, 90, 18)), goal))
            throw new AssertionError("progress reset");
    }

    private static void fly(int burn, boolean expectBranch) {
        var room = new Room();
        var map = new Terrain(TASK.known(), room::read);
        var pilot = new Cruise(TASK, map, 1);
        var real = new Replay(TASK, map);
        var f = real.initial();
        int ignition = -100, reversals = 0;
        boolean branch = false;
        while (f.result() == Replay.Result.RUNNING && f.tick() < 250) {
            room.center = f.position().z();
            room.elapsed = f.tick();
            var d = pilot.decideLive(false, false);
            var c = d.command();
            if (c == null || pilot.seekAlternate()) throw new AssertionError(d.status() + " " + f);
            if (!branch && "BRANCH".equals(pilot.explorationPhase())) {
                if (pilot.awaitingCoast() || f.requested() != 2)
                    throw new AssertionError("interrupted the first escape " + f);
                branch = true;
            }
            if (c.actions().contains(Action.IGNITE)) {
                ignition = f.tick();
                if (Physics.prepare(c.look()).sight().z() < -.5) reversals++;
            }
            int age = f.tick() - ignition;
            f = real.frame(real.step(c.look(), c.actions(), age == Plan.ACK, age == 1 ? burn : 0));
            var predicted = pilot.observeLive(f.velocity());
            if (!predicted.position().equals(f.position()) || predicted.result() != f.result())
                throw new AssertionError("observation " + f);
        }
        if (f.result() != Replay.Result.SUCCESS || f.requested() > 3 || branch != expectBranch
                || !pilot.learned().isEmpty()
                || reversals != (expectBranch ? 1 : 0))
            throw new AssertionError("burn=" + burn + " branch=" + branch + " reversals=" + reversals + " " + f);
    }

    static void check() {
        guards();
        fly(24, false);
        fly(28, true);
        fly(29, true);
    }

    public static void main(String[] args) {
        check();
    }
}
