package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;
import static java.lang.Math.abs;

/** A low, offset entrance followed by a descending turn and a recessed pad. */
final class MazeDescentChecks {
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");
    private static final Gallery DEEP = new Gallery(68, 28, 32, 50, 12, 52, true);

    private record Gallery(int ceiling, int entrance, int lip, int turn, int x, int floor, boolean pit) {
        int padY() {
            return pit ? floor - 12 : floor;
        }

        Scenario task() {
            return Scenario.parseTask("""
                    flight 1
                    known -128 0 -128 192 180 244
                    start GROUND 0.5 64 0.5 0 0 0 0 0
                    gear 428 8 0
                    target pad %d.5 %d 66.5 0.6 0
                    limits 1200 8 0.35 0.2
                    transition 2
                    """.formatted(x, padY()));
        }

        Block read(Cell c) {
            int y = c.y(), z = c.z();
            if (y == padY() - 1 && abs(c.x() - x) <= 1 && abs(z - 66) <= 1) return PAD;
            if (z < -6 || z > 82 || abs(c.x()) > 28) return WALL;
            if (z < lip) {
                if (y < 64 || y >= (z < 12 ? 74 : ceiling) || c.x() < -6 || c.x() > 7) return WALL;
                if (z >= entrance && (c.x() < 1 || c.x() > 3)) return WALL;
            } else {
                int end = turn + (pit ? 10 : 4);
                if (y < (z < end ? floor : padY()) || y >= (z < turn ? ceiling : floor + 10)) return WALL;
                if (z >= turn && z < end && (abs(c.x() - x) > 4 || y >= floor + 8)) return WALL;
            }
            return Block.AIR;
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void refuse(Gallery room, boolean loaded) {
        var task = room.task();
        var map = new Terrain(task.known(), c -> !loaded && c.z() > 48 ? Block.UNKNOWN : room.read(c));
        var pilot = new Cruise(task, map, 1);
        var decision = pilot.decideLive(true, false);
        require(decision.command() == null && decision.targetKnown() == loaded
                && pilot.mazeLeg() == 0 && pilot.frame().requested() == 0,
                "unverified descent " + room + " " + decision.status());
    }

    private record Closure(int tick, int z, Block block) {}

    private static void fly(Gallery room, int firstDelay, int first, int second, Closure closure) {
        // Zero second duration means the whole descent must use one rocket.
        boolean single = second == 0;
        int leg = single ? 0 : 1;
        int rockets = single ? 1 : 2;
        var task = room.task();
        boolean[] changed = {false};
        var map = new Terrain(task.known(), c -> changed[0] && c.z() == closure.z ? closure.block : room.read(c));
        var pilot = new Cruise(task, map, 1);
        var real = new Replay(task, map);
        var frame = real.initial();
        int fire = -1000;
        while (frame.result() == Replay.Result.RUNNING) {
            changed[0] = closure != null && frame.tick() >= closure.tick;
            var d = pilot.decideLive(frame.tick() == 0, false);
            var command = d.command();
            if (frame.tick() == 0) {
                require(d.targetKnown() && command != null && pilot.mazeLeg() == leg, "lost descent " + d.status());
                var estimate = pilot.estimate();
                require(estimate.enough() && estimate.rockets() == (single ? 1 : 3) && estimate.equals(pilot.estimate())
                        && pilot.frame().equals(frame) && pilot.mazeLeg() == leg, "invalid reserve " + estimate);
                require(d.work() < 180_000, "exceeded launch budget");
            }
            if (single && frame.tick() > 0) require(d.work() <= 1800, "entry check exceeded budget");
            if (changed[0]) {
                require(frame.position().z() < closure.z && frame.tick() <= closure.tick + 6, "stale passage");
                if (command == null) {
                    require(frame.requested() == (closure.tick == 1 ? 0 : 1), "stale launch");
                    return;
                }
                require(!command.actions().contains(Action.IGNITE), "ignition into " + closure.block);
            }
            require(command != null && !pilot.seekAlternate(), "lost approach " + d.status());
            if (command.actions().contains(Action.IGNITE)) {
                require(frame.requested() < rockets, "repeated ignition over the pad");
                fire = frame.tick();
            }
            int age = frame.tick() - fire;
            int delay = frame.requested() == 1 ? firstDelay : 3 - firstDelay;
            int burn = frame.requested() == 1 ? first : second;
            frame = real.frame(real.step(command.look(), command.actions(), age == Plan.ACK, age == delay ? burn : 0));
            if (single && frame.impact() != null)
                require(frame.impact().horizontal() < Physics.MIN_SPEED, "sliding entry");
            var observed = pilot.observeLive(frame.velocity());
            require(observed.position().equals(frame.position()) && observed.velocity().equals(frame.velocity())
                    && observed.result() == frame.result(), "replay drift");
        }
        require(closure == null && frame.result() == Replay.Result.SUCCESS && frame.stable() == 20
                && frame.requested() == rockets, "missed pad " + frame);
    }

    static void check() {
        // The shallow pad already had a verified route. The lower pad needs
        // the launch correction before the first burn reaches the narrow lip.
        fly(new Gallery(68, 28, 32, 50, 12, 52, false), 2, 26, 26, null);
        fly(DEEP, 1, 20, 31, null);
        fly(DEEP, 2, 26, 23, null);
        fly(DEEP, 1, 31, 20, null);

        // This turn now has a verified single-rocket entry. Exercise every
        // attachment and burnout, including one extra removal impulse.
        var room = new Gallery(69, 22, 24, 34, 8, 52, false);
        for (int delay = 1; delay <= Plan.DELAY; delay++)
            for (int burn = Plan.BURN; burn <= EntrySearch.LONGEST; burn++)
                fly(room, delay, burn, 0, null);
        fly(room, 2, 32, 0, new Closure(1, room.entrance, WALL));
        fly(room, 2, 32, 0, new Closure(9, room.entrance, Block.UNKNOWN));

        // This room passes the original seven timings. A middle burn
        // leaves it over the pad requesting rockets until the inventory runs out.
        refuse(new Gallery(70, 26, 28, 42, 8, 48, false), true);
        // A full late burn still leaves a possible impulse on the next
        // observation. The narrow drop has no command that clears both paths.
        refuse(new Gallery(70, 22, 28, 38, 10, 50, true), true);
        refuse(DEEP, false);
        fly(DEEP, 2, 26, 23, new Closure(1, DEEP.entrance, WALL));
        fly(DEEP, 2, 26, 23, new Closure(35, DEEP.turn, Block.UNKNOWN));
    }

    public static void main(String[] args) {
        check();
    }
}
