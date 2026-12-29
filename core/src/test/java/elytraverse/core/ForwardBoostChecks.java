package elytraverse.core;

import static elytraverse.core.Scenario.Action.IGNITE;
import static elytraverse.core.Terrain.*;
import static java.lang.Math.abs;

/** A direct powered descent hits a beam. Level thrust can clear it before dropping. */
final class ForwardBoostChecks {
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");
    private static final Scenario TASK = Scenario.parseTask("""
            flight 1
            known -96 0 -100 96 200 600
            start GLIDE 0.5 76 0.5 0 0 0.4 0 0
            gear 424 12 0
            target pad 0.5 64 320.5 0.6 0
            limits 1000 12 0.35 0.2
            """);

    private static Block block(Cell c) {
        if (c.y() == 63 && abs(c.z() - 320) <= 1 && abs(c.x()) <= 1) return PAD;
        if (c.y() < 64 || c.y() >= 78 || abs(c.x()) > 14 || c.z() < -32 || c.z() > 352
                || c.z() == 28 && c.y() == 72) return WALL;
        return Block.AIR;
    }

    // A horizontal beam clips the rising guide late. If the passage behind
    // it is unknown, the level maneuver must not displace a verified climb.
    private static void poweredBeam() {
        var task = Scenario.parseTask("""
                flight 1
                known -96 0 -100 96 200 600
                start GLIDE 0.5 78 0.5 0 0 1.5 0 0
                gear 424 12 28
                target pad 0.5 64 320.5 0.6 0
                limits 1000 12 0.35 0.2
                """);
        for (boolean hidden : new boolean[] {false, true}) {
            var map = new Terrain(task.known(), c -> {
                if (c.z() > 100 || hidden && c.z() == 32 && c.y() < 82) return Block.UNKNOWN;
                if (c.y() < 64 || c.y() >= 104 || abs(c.x()) > 14 || c.z() < -32
                        || c.z() == 27 && c.y() == 79) return WALL;
                return Block.AIR;
            });
            var decision = new Cruise(task, map, 1).decideLive(true, false);
            if (decision.command() == null || !decision.command().actions().isEmpty()
                    || (hidden ? decision.command().look().pitch() >= 0 : decision.command().look().pitch() != 0)
                    || !hidden && decision.preview().getLast().tick() < 36)
                throw new AssertionError("powered beam hidden=" + hidden + " command=" + decision.command());
        }
    }

    public static void main(String[] args) {
        check();
    }

    static void check() {
        poweredBeam();
        for (int i = 0; i < 24; i++) {
            var result = EnclosureStudy.run(TASK, ForwardBoostChecks::block, 1, 1 + i % 2, i / 2,
                    100, null, 0, 1, 320);
            if (!result.status().equals("SUCCESS") || result.ticks() > 320 || result.rockets() > 3)
                throw new AssertionError("slow passage " + i + " " + result);
        }
        class View {
            int tick;

            Block read(Cell c) {
                if (c.z() > 100 || tick >= 13 && tick <= 16 && c.z() == 28) return Block.UNKNOWN;
                return block(c);
            }
        }
        var view = new View();
        var pilot = new Cruise(TASK, new Terrain(TASK.known(), view::read), 1);
        var real = new Replay(TASK, new Terrain(TASK.known(), ForwardBoostChecks::block));
        for (view.tick = 1; view.tick <= 19; view.tick++) {
            var decision = pilot.decideLive(true, false);
            var cmd = decision.command();
            if (cmd == null || cmd.actions().contains(IGNITE) != (view.tick == 19)
                    || view.tick == 13 && !"COAST".equals(pilot.boostProbe())
                    || view.tick == 19 && !"FORWARD".equals(pilot.boostProbe()))
                throw new AssertionError("blind ignition or stalled retry at " + view.tick);
            var frame = real.frame(real.step(cmd.look(), cmd.actions(), false, 0));
            if (!pilot.observeLive(frame.velocity()).equals(frame))
                throw new AssertionError("glide no longer matches the checked fallback");
        }
    }
}
