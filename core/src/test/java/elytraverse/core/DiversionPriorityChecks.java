package elytraverse.core;

import static elytraverse.core.Terrain.*;

import java.util.List;
import java.util.Set;
import java.util.function.Function;

final class DiversionPriorityChecks {
    private static final Block WALL = new Block(Shape.SOLID, "");

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    static void check() {
        // Reduced from a glide just above a shelf. Proving the highest
        // columns first exhausted the shared budget before the lower pad.
        var task = Scenario.parseTask("""
                flight 1
                known -128 0 -128 128 256 512
                start GLIDE 0.6 93.07 0.27 0.626 -0.154 -0.065 -140 -32
                gear 429 15 0
                target pad 53.5 94 142.5 0.6 0
                limits 8500 15 0.35 0.2
                transition 2
                """);
        var frame = new Replay(task).initial();
        var low = new Cell(-5, 83, -8);
        var pads = List.of(new Cell(3, 91, -8), new Cell(7, 91, 0), new Cell(7, 91, -4),
                new Cell(7, 91, -8), new Cell(-1, 91, -8), new Cell(-5, 91, 8),
                new Cell(-5, 91, 4), new Cell(-5, 91, -4), low);
        var blocks = Set.copyOf(pads);
        Function<Cell, Block> read = c -> blocks.contains(c) ? WALL : Block.AIR;
        var highFirst = pads.stream().map(c -> new Diversion.Site(c, 8)).toList();
        var forced = Diversion.find(task, frame, 0, task.start(), 429, read, highFirst);
        require(forced.status().equals("BUDGET") && forced.tried() < pads.size(),
                "explicit priorities should still consume one shared budget");

        var result = Diversion.find(task, frame, 0, task.start(), 429, read);
        var route = result.route();
        require(route != null && route.site().support().equals(low)
                        && result.candidates() == pads.size() && result.tried() == 1,
                "give the lower pad room to brake");
        var map = new Terrain(task.known(), c -> route.site().label(c, read.apply(c)));
        var pilot = new Cruise(route.task(), map, 1);
        var real = new Replay(route.task(), map);
        var state = real.initial();
        for (var command : route.path()) {
            require(command.actions().isEmpty() && command.equals(pilot.decideLive(false, true).command()),
                    "changed diversion command");
            state = real.frame(real.step(command.look(), command.actions()));
            require(pilot.observeLive(state.velocity()).position().equals(state.position()), "diversion drift");
        }
        require(state.result() == Replay.Result.SUCCESS && state.stable() == 20 && state.requested() == 0,
                "unpowered landing failed");

        // A shallow approach is a lower priority, never a geometric veto.
        var shallow = new Cell(7, 87, -8);
        var only = Diversion.find(task, frame, 0, task.start(), 429,
                c -> c.equals(shallow) ? WALL : Block.AIR);
        require(only.route() != null && only.route().site().support().equals(shallow),
                "reachable shallow pad discarded");
    }

    public static void main(String[] args) {
        check();
    }
}
