package elytraverse.core;

import static elytraverse.core.Terrain.*;

/** A glider entering a bend with the full range of burnout times still possible. */
final class CoastTurnChecks {
    private static final Scenario TASK = Scenario.parseTask("""
            flight 1
            known -64 0 -64 64 128 64
            start GLIDE 0.5 71.53 0.5 0 0.275 0.54 0 0
            gear 428 6 11
            target pad 0.5 42 56.5 0.6 0
            limits 500 6 0.35 0.2
            """);
    private static final Scenario RETREAT = Scenario.parseTask("""
            flight 1
            known -64 0 -64 64 128 64
            start GLIDE 0.5 71.53 0.5 0 0.064 1.4 0 0
            gear 428 6 23
            target pad 0.5 42 56.5 0.6 0
            limits 500 6 0.35 0.2
            """);
    private static final Block WALL = new Block(Shape.SOLID, "");

    // The first chamber ends at z=16. Turning immediately toward the
    // side exit hits the near corner, while a diagonal hits the far wall.
    private static Block bend(Cell c, int side) {
        int x = c.x() * side;
        return x >= 0 && (x < 6 || c.z() >= 5) && c.z() >= 0 && c.z() < 16
                && c.y() >= 64 && c.y() < 75 ? Block.AIR : WALL;
    }

    // The only outlet lies behind the turn. Straight braking hits the
    // back wall, while an immediate lateral turn misses the doorway.
    private static Block behind(Cell c, int side) {
        int x = c.x() * side;
        return x >= 0 && (x < 7 || c.z() <= -3) && c.z() >= -14 && c.z() <= 4
                && c.y() >= 64 && c.y() < 75 ? Block.AIR : WALL;
    }

    // The diagonal passage is offset from the entrance. An immediate
    // turn clips the inside corner and a right angle hits the far wall.
    private static Block diagonal(Cell c, int side) {
        int x = c.x() * side;
        int offset = c.z() - x;
        return x >= 0 && c.z() >= 0 && offset <= 9 && (x < 2 || offset >= 4)
                && c.y() >= 64 && c.y() < 75 ? Block.AIR : WALL;
    }

    // Only the adjacent lane extends backward. A direct reversal
    // would hit the wall behind the glider.
    private static Block hairpin(Cell c, int side) {
        int x = c.x() * side;
        return x >= 0 && x <= 3 && c.z() <= 4 && (x > 0 || c.z() >= 0)
                && c.y() >= 64 && c.y() < 75 ? Block.AIR : WALL;
    }

    private static void coast(Scenario task, Terrain map, int side, int burn) {
        var pilot = new Cruise(task, map, 1);
        int remaining = task.gear().boostTicks();
        int tick = 0;
        while (pilot.awaitingCoast()) {
            var before = pilot.frame();
            var d = tick == 0 ? pilot.waitForCoast() : pilot.decideLive(false, false);
            var command = d.command();
            if (++tick > remaining || !d.status().equals("COAST_WAIT") || d.work() > 1800
                    || command == null || !command.actions().isEmpty())
                throw new AssertionError("coast " + side + " " + burn + " " + tick + " " + d);
            var step = Physics.glide(before.velocity(), command.look(), tick <= burn);
            var next = pilot.observeLive(step.velocity());
            if (!next.position().equals(before.position().add(step.move()))
                    || !next.velocity().equals(step.velocity()) || next.requested() != 0
                    || next.mode() != Scenario.Mode.GLIDE || next.result() != Replay.Result.RUNNING)
                throw new AssertionError("turn drift " + next);
        }
        if (tick != Math.min(remaining, burn + 1)) throw new AssertionError("wrong burnout " + tick);
    }

    static void check() {
        for (int side : new int[] {1, -1}) {
            var front = new Terrain(TASK.known(), c -> bend(c, side));
            var rear = new Terrain(RETREAT.known(), c -> behind(c, side));
            var reverse = new Terrain(RETREAT.known(), c -> hairpin(c, side));
            var offset = new Terrain(RETREAT.known(), c -> diagonal(c, side));
            for (int burn = 0; burn <= 11; burn++) coast(TASK, front, side, burn);
            for (int burn = 12; burn <= 23; burn++) {
                coast(RETREAT, rear, side, burn);
                coast(RETREAT, offset, side, burn);
                coast(RETREAT, reverse, side, burn);
            }
        }

        // Even when an early burnout would miss the obstacle, the next
        // command must recheck the long burn through the entire turn.
        for (var hazard : new Block[] {Block.UNKNOWN, new Block(Shape.DANGER, "")}) {
            var changed = new boolean[1];
            var map = new Terrain(TASK.known(), c -> changed[0] && c.x() >= 18 ? hazard : bend(c, 1));
            var pilot = new Cruise(TASK, map, 1);
            var first = pilot.waitForCoast().command();
            pilot.observeLive(Physics.glide(TASK.start().velocity(), first.look(), true).velocity());
            changed[0] = true;
            if (pilot.waitForCoast().command() != null)
                throw new AssertionError("stale turn into " + hazard);
        }
    }

    public static void main(String[] args) {
        check();
    }
}
