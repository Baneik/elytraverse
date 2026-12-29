package elytraverse.core;

import static elytraverse.core.Terrain.*;

final class CoastPitchChecks {
    private static final Scenario TASK = Scenario.parseTask("""
            flight 1
            known -120 0 -120 120 150 220
            start GLIDE 0.5 80 0.5 0 1.1 0.9 0 -55
            gear 428 8 0
            target pad 0.5 64 75.5 0.6 0
            limits 1200 8 0.35 0.2
            transition 2
            """);
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");

    private static void fly(int roof) {
        class View {
            int tick;

            Block read(Cell c) {
                if (c.y() == 63 && Math.abs(c.x()) <= 1 && Math.abs(c.z() - 75) <= 1) return PAD;
                if (tick >= 2 && c.z() == 7 && c.y() < 85) return WALL;
                if (c.y() < 64 || c.y() >= (tick >= 3 ? roof : 100)) return WALL;
                return Block.AIR;
            }
        }
        var view = new View();
        var map = new Terrain(TASK.known(), view::read);
        var pilot = new Cruise(TASK, map, 1);
        var world = new Replay(TASK, map);
        var f = world.initial();
        while (f.result() == Replay.Result.RUNNING) {
            view.tick = f.tick() + 1;
            var cmd = pilot.decideLive(false, false).command();
            if (cmd == null || pilot.seekAlternate() || !cmd.actions().isEmpty())
                throw new AssertionError("lost glide " + roof + " " + view.tick);
            // The new sill requires a pull-up. The lower ceiling requires
            // an immediate dive even after two confirmed pitch reversals.
            double pitch = cmd.look().pitch();
            if (view.tick == 1 && pitch != 55 || view.tick == 2 && pitch != -55
                    || view.tick == 3 && (roof == 90 ? pitch != 55 : pitch <= -55 || pitch >= 0))
                throw new AssertionError("glide pitch " + roof + " " + view.tick + " " + pitch);
            f = world.frame(world.step(cmd.look(), cmd.actions(), false, 0));
            var observed = pilot.observeLive(f.velocity());
            if (!observed.position().equals(f.position()) || !observed.velocity().equals(f.velocity()))
                throw new AssertionError("glide drift " + f);
        }
        if (f.result() != Replay.Result.SUCCESS) throw new AssertionError(f);
    }

    static void check() {
        fly(92);
        fly(90);
    }

    public static void main(String[] args) {
        check();
    }
}
