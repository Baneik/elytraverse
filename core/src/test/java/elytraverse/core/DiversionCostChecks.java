package elytraverse.core;

import static elytraverse.core.Terrain.*;

import java.util.List;
import java.util.function.Function;

/** Compare a static diversion proof with the live, uncached controller. */
final class DiversionCostChecks {
    private static void require(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    static void check() {
        // Both pads have room to stand. The upper one is just behind the
        // projected stop, with too little height left to turn back.
        var task = Scenario.parseTask("""
                flight 1
                known -128 0 -128 128 256 256
                start GLIDE 0.37 70.01 0.77 0.477 0.036 -0.534 -7 25
                gear 400 2 0
                target pad 0.5 64 100.5 0.6 0
                limits 1800 2 0.35 0.2
                transition 2
                """);
        var upper = new Cell(2, 66, 2);
        var lower = new Cell(-2, 64, -10);
        var rock = new Block(Shape.SOLID, "");
        Function<Cell, Block> read = c -> c.equals(upper) || c.equals(lower) ? rock : Block.AIR;
        var frame = new Replay(task).initial();
        var explicit = Diversion.find(task, frame, 0, task.start(), 400, read,
                List.of(new Diversion.Site(upper, 8), new Diversion.Site(lower, 8)));
        var search = Diversion.find(task, frame, 0, task.start(), 400, read);
        var route = search.route();
        require(explicit.tried() == 2 && search.tried() == 1 && search.candidates() == 2
                        && route != null && route.equals(explicit.route()) && route.site().support().equals(lower)
                        && search.work() < explicit.work(),
                "lost the lower pad or spent the budget turning back");

        var map = new Terrain(task.known(), c -> route.site().label(c, read.apply(c)));
        var pilot = new Cruise(route.task(), map, 1);
        var world = new Replay(route.task(), map);
        var state = world.initial();
        int work = 0;
        for (var c : route.path()) {
            var decision = pilot.decideLive(false, true);
            work += decision.work();
            require(c.actions().isEmpty() && c.equals(decision.command()), "glide proof changed a command");
            state = world.frame(world.step(c.look(), c.actions()));
            require(state.equals(pilot.observeLive(state.velocity())), "glide proof diverged");
        }
        require(state.result() == Replay.Result.SUCCESS && state.stable() == 20 && state.requested() == 0,
                "incomplete glide");
        require(search.work() >= route.path().size() && search.work() < work, "repeated landing sweeps");
    }
}
