package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;

final class CoastDiveChecks {
    private static final Scenario TASK = Scenario.parseTask("""
            flight 1
            known -128 0 -128 127 255 127
            start GLIDE 0.5 80 0.5 0 0 1.6 0 0
            gear 428 8 16
            target pad 0.5 50 48.5 0.6 0
            limits 1200 8 0.35 0.2
            transition 2
            """);
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");

    // Fixed headings either clip the lower ceiling or cross the far wall.
    private static Block tunnel(Cell c, int side) {
        int x = c.x() * side;
        if (x == 0 && c.y() == 49 && c.z() == 48) return PAD;
        if (c.z() < 0 || c.y() < (c.z() < 38 ? 60 : 50) || c.y() >= 91 || x < -1 || x >= 6) return WALL;
        if (c.z() >= 7 && (x < 0 || c.y() >= 79)) return WALL;
        return Block.AIR;
    }

    private static void verify(int side, int burn) {
        var map = new Terrain(TASK.known(), c -> tunnel(c, side));
        var pilot = new Cruise(TASK, map, 1);
        int tick = 0;
        while (pilot.awaitingCoast()) {
            var before = pilot.frame();
            var d = tick == 0 ? pilot.waitForCoast() : pilot.decideLive(false, false);
            var command = d.command();
            if (++tick > 16 || !pilot.recovering() || !d.status().equals("COAST_WAIT") || d.work() > 1800
                    || command == null || !command.actions().isEmpty())
                throw new AssertionError("dive " + side + " " + burn + " " + tick + " " + d);
            var step = Physics.glide(before.velocity(), command.look(), tick <= burn);
            var f = pilot.observeLive(step.velocity());
            if (f.mode() != Mode.GLIDE || f.result() != Replay.Result.RUNNING || f.requested() != 0
                    || !f.position().equals(before.position().add(step.move())) || !f.velocity().equals(step.velocity()))
                throw new AssertionError("dive drift " + f);
        }
        if (tick != Math.min(16, burn + 1)) throw new AssertionError("wrong burnout " + tick);

        var f = pilot.frame();
        var glide = new Start(f.mode(), f.position(), f.velocity(), f.look());
        var rescue = Diversion.find(TASK, f, pilot.ignitionHoldUntil(), glide, 428, c -> tunnel(c, side)).route();
        if (rescue == null) throw new AssertionError("no diversion " + side + " " + burn);
        var landing = new Replay(rescue.task(),
                new Terrain(TASK.known(), c -> rescue.site().label(c, tunnel(c, side))));
        var finalFrame = landing.initial();
        for (var command : rescue.path()) {
            if (!command.actions().isEmpty()) throw new AssertionError(command);
            finalFrame = landing.frame(landing.step(command.look(), command.actions(), false, 0));
        }
        if (finalFrame.result() != Replay.Result.SUCCESS || finalFrame.stable() != 20)
            throw new AssertionError("unsafe diversion " + finalFrame);
    }

    static void check() {
        for (int side : new int[] {1, -1})
            for (int burn = 5; burn <= 16; burn++) verify(side, burn);

        for (var hazard : new Block[] {Block.UNKNOWN, new Block(Shape.DANGER, "")}) {
            var closed = new boolean[1];
            var map = new Terrain(TASK.known(), c -> closed[0] && c.z() >= 5 ? hazard : tunnel(c, 1));
            var pilot = new Cruise(TASK, map, 1);
            var first = pilot.waitForCoast().command();
            pilot.observeLive(Physics.glide(TASK.start().velocity(), first.look(), true).velocity());
            closed[0] = true;
            if (pilot.waitForCoast().command() != null) throw new AssertionError("stale dive into " + hazard);
        }
    }

    public static void main(String[] args) {
        check();
    }
}
