package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** An offset passage reached under thrust and a low passage entered after burnout. */
final class SteeringContinuityChecks {
    private static final int REVEAL = 22;
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");
    private static final Scenario HIGH = Scenario.parseTask("""
            flight 1
            known -128 0 -128 127 180 220
            start GROUND 0.5 64 0.5 0 0 0 0 0
            gear 428 8 0
            target pad 0.5 63 112.5 0.6 0
            limits 1000 8 0.35 0.2
            """);
    private static final Scenario LOW = HIGH.withTarget(new Target("pad", new Vec(.5, 60, 113.5), .6, 0));

    private static Block high(Cell c) {
        int x = c.x(), y = c.y(), z = c.z();
        if (y == 62 && abs(x) <= 1 && abs(z - 112) <= 1) return PAD;
        if (abs(x) > 30 || z < -30 || z > 137 || y < (z < 30 ? 64 : 63) || y >= 97) return WALL;
        if (z >= 30 && z < 37 && (abs(x - 22) > 6 || y < 85 || y >= 91)) return WALL;
        return Block.AIR;
    }

    private static Block low(Cell c) {
        int x = c.x(), y = c.y(), z = c.z();
        if (y == 59 && abs(x) <= 1 && abs(z - 113) <= 1) return PAD;
        if (abs(x) > 27 || z < -30 || z > 138 || y < (z < 64 ? 64 : 60) || y >= 85) return WALL;
        if (z >= 64 && z < 72 && (abs(x - 17) > 3 || y < 65 || y >= 70)) return WALL;
        return Block.AIR;
    }

    private record Flight(List<Replay.Frame> frames, int longest) {}

    private static Flight fly(Scenario task, Function<Cell, Block> blocks, Cell obstacle, Block change) {
        class View {
            int tick;

            Block read(Cell c) {
                return tick >= REVEAL && c.equals(obstacle) ? change : blocks.apply(c);
            }
        }
        var view = new View();
        var terrain = new Terrain(task.known(), view::read);
        var pilot = new Cruise(task, terrain, 1);
        var real = new Replay(task, terrain);
        var f = real.initial();
        var frames = new ArrayList<Replay.Frame>();
        frames.add(f);
        int fire = -100, streak = 0, longest = 0;
        while (f.result() == Replay.Result.RUNNING) {
            view.tick = f.tick() + 1;
            var d = pilot.decideLive(view.tick == REVEAL, false);
            var command = d.command();
            if (command == null || pilot.seekAlternate()) throw new AssertionError(d.status() + " " + f);
            if (view.tick == REVEAL && (d.preview().size() < 2
                    || !d.preview().get(1).look().equals(command.look())))
                throw new AssertionError("stale turn preview");
            var before = f;
            if (command.actions().contains(Action.IGNITE)) fire = view.tick;
            int age = view.tick - fire;
            f = real.frame(real.step(command.look(), command.actions(), age == Plan.ACK, age == 2 ? 27 : 0));
            var predicted = pilot.observeLive(f.velocity());
            if (!predicted.position().equals(f.position()) || !predicted.velocity().equals(f.velocity())
                    || predicted.result() != f.result()) throw new AssertionError("execution " + f);
            frames.add(f);
            // Measure the actual 3D turn, excluding the final landing flare.
            if (before.mode() == Mode.GLIDE && task.target().distance(before.position()) > 16
                    && Guidance.dot(Physics.prepare(before.look()).sight(), Physics.prepare(f.look()).sight()) < -.5)
                longest = max(longest, ++streak);
            else streak = 0;
        }
        if (f.result() != Replay.Result.SUCCESS || f.requested() > 2) throw new AssertionError(f);
        return new Flight(frames, longest);
    }

    private static void changed(Flight clear, Cell obstacle) {
        // Prove this really obstructs the original run during the first burn.
        var wall = new Terrain(HIGH.known());
        wall.fill(0, new Box(obstacle, obstacle), WALL);
        boolean blocked = false;
        for (int i = REVEAL; i < clear.frames.size() && clear.frames.get(i).thrust(); i++) {
            var start = clear.frames.get(i - 1).position();
            var move = clear.frames.get(i).position().add(start.scale(-1));
            if (wall.motion(start, move, GLIDING, null).kind() == Kind.BLOCKED) {
                blocked = true;
                break;
            }
        }
        if (!blocked) throw new AssertionError("irrelevant obstacle " + obstacle);
        for (var change : List.of(WALL, Block.UNKNOWN)) {
            var result = fly(HIGH, SteeringContinuityChecks::high, obstacle, change);
            if (!clear.frames.get(REVEAL - 1).equals(result.frames.get(REVEAL - 1)))
                throw new AssertionError("different approach before reveal");
        }
    }

    private static void longBurn() {
        // With more thrust left than the steering horizon covers, another
        // tick of the previous correction can spoil the next approach.
        var task = HIGH.withTarget(new Target("pad", new Vec(.5, 63, 102.9), .6, 0));
        var result = EnclosureStudy.run(task, c -> {
            int x = c.x(), y = c.y(), z = c.z();
            if (y == 62 && abs(x) <= 1 && abs(z - 102) <= 1) return PAD;
            if (abs(x) > 33 || z < -30 || z > 127 || y < (z < 50 ? 64 : 63) || y >= 101) return WALL;
            if (z >= 50 && z < 56 && (abs(x - 15) > 7 || y < 72 || y >= 76)) return WALL;
            return Block.AIR;
        }, 1, 2, 9, 0, null, 0, 1, 102.4);
        if (!result.status().equals("SUCCESS")) throw new AssertionError("long burn " + result);
    }

    private static void rolling() {
        // The pad is initially outside the loaded window. Carrying the
        // correction from a provisional guide costs another rocket here.
        var task = HIGH.withTarget(new Target("pad", new Vec(.5, 61, 131.5), .6, 0));
        var result = EnclosureStudy.run(task, c -> {
            int x = c.x(), y = c.y(), z = c.z();
            if (y == 60 && abs(x) <= 1 && abs(z - 131) <= 1) return PAD;
            if (abs(x) > 30 || z < -30 || z > 156 || y < (z < 28 ? 64 : 61) || y >= 93) return WALL;
            if (z >= 28 && z < 35 && (abs(x - 24) > 6 || y < 79 || y >= 85)) return WALL;
            return Block.AIR;
        }, 1, 2, 7, 80, null, 0, 1, 131);
        if (!result.status().equals("SUCCESS") || result.rockets() != 1)
            throw new AssertionError("rolling departure " + result);
    }

    static void check() {
        // Four consecutive reversals used to cancel the first rocket's
        // horizontal speed while the opening was still ahead.
        var clear = fly(HIGH, SteeringContinuityChecks::high, null, null);
        // Keep the abrupt pitch change needed to clear the low passage.
        fly(LOW, SteeringContinuityChecks::low, null, null);
        longBurn();
        rolling();
        changed(clear, new Cell(14, 81, 17));
        changed(clear, new Cell(15, 81, 17));
        if (clear.longest > 1 || clear.frames.getLast().requested() != 1)
            throw new AssertionError("powered reversal streak " + clear.longest);
    }

    public static void main(String[] args) {
        check();
    }
}
