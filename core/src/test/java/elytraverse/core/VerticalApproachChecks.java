package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** The projection of the landing site is on the wrong side of a solid layer. */
final class VerticalApproachChecks {
    private static final Block ROCK = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");
    private static final Block LAVA = new Block(Shape.DANGER, "");
    private static final Box MAP = new Box(new Cell(-250, 0, -300), new Cell(250, 255, 250));

    private enum Layout { MINE, NARROW, NETHER, THIN }

    private record Route(Layout layout, Mode mode, int distance, boolean movingView, int rockets) {
        Route(Layout layout, Mode mode, int distance) {
            this(layout, mode, distance, false, 6);
        }

        boolean descending() {
            return layout == Layout.MINE || layout == Layout.NARROW;
        }

        Block read(Cell c, boolean sealed) {
            int x = c.x(), y = c.y(), z = c.z();
            if (y == (descending() ? 63 : 75) && abs(x) <= 1 && abs(z) <= 1) return PAD;
            if (descending()) {
                if (y < 64) return ROCK;
                if (y < 79 || y > 95) return Block.AIR;
                // The opening at the top does not overlap the bottom opening.
                // Enter from the side, then descend along both horizontal axes.
                boolean narrow = layout == Layout.NARROW;
                int bottom = 64 + (int) floor(x * (narrow ? .6 : .8));
                return !sealed && x >= 2 && x <= 60 && abs(z + x * .5) <= (narrow ? 8 : 10)
                        && y >= bottom && y < bottom + (narrow ? 12 : 14) ? Block.AIR : ROCK;
            }
            if (y < 32) return LAVA;
            if (y >= 100 || y == 47 && abs(x) <= 3 && abs(z + distance) <= 3) return ROCK;
            boolean thin = layout == Layout.THIN;
            if (y < (thin ? 75 : 66) || y > 75) return Block.AIR;
            // A one-block partition has two disjoint openings in the same plane.
            boolean opening = abs(x - 32) <= 8 && abs(z - 8) <= 8
                    || thin && abs(x + 32) <= 8 && abs(z + 8) <= 8;
            return !sealed && opening ? Block.AIR : ROCK;
        }

        Scenario task() {
            var look = new Physics.Look(0, 0);
            var start = mode == Mode.GLIDE
                    ? new Start(mode, new Vec(.5, descending() ? 108 : 49, .5), new Vec(.4, -.12, -.2), look)
                    : new Start(mode, new Vec(.5, descending() ? 96 : 48, .5 - distance), Vec.ZERO, look);
            var goal = new Target("pad", new Vec(.5, descending() ? 64 : 76, .5), .6, 0);
            return new Scenario(MAP, start, new Gear(432, rockets, 0), goal,
                    new Limits(1000, rockets, .35, .2), 2, List.of(), Map.of(), Set.of(), Map.of(), Set.of());
        }

        // A negative closeAt keeps the opening clear for the entire flight.
        void fly(int closeAt, int delay, int burn) {
            var input = task();
            class World {
                boolean sealed = closeAt == 0;
                Vec center = input.start().position();
                boolean loaded(int x, int z) {
                    return !movingView || abs((x >> 4) - ((int) floor(center.x()) >> 4)) <= 6
                            && abs((z >> 4) - ((int) floor(center.z()) >> 4)) <= 6;
                }
                Block block(Cell cell) { return read(cell, sealed); }
                Block visible(Cell cell) {
                    return loaded(cell.x(), cell.z()) ? block(cell) : Block.UNKNOWN;
                }
                int surface(int x, int z) {
                    if (!loaded(x, z)) return UNKNOWN_HEIGHT;
                    for (int y = 95; y >= 63; y--)
                        if (block(new Cell(x, y, z)) != Block.AIR) return y + 1;
                    return UNKNOWN_HEIGHT;
                }
            }
            var world = new World();
            var view = new Terrain(MAP, world::visible, descending() ? world::surface : null);
            var pilot = new Cruise(input, view, "1".repeat(rockets));
            var sim = new Replay(input, new Terrain(MAP, world::block));
            var f = sim.initial();
            if (layout == Layout.THIN && !world.sealed) {
                var route = Corridor.detour(view, f, input.target().center());
                if (route == null || !Double.isFinite(route.remaining(f.position())))
                    throw new AssertionError("invalid single-layer detour");
            }
            int fire = -1000, hovering = 0, seenAt = -1;
            boolean crossed = false;
            while (f.result() == Replay.Result.RUNNING) {
                if (f.tick() == closeAt) world.sealed = true;
                world.center = f.position();
                var decision = pilot.decide(false);
                var cmd = decision.command();
                if (decision.targetKnown() && seenAt < 0) seenAt = f.tick();
                if (movingView && f.tick() == 0 && decision.targetKnown())
                    throw new AssertionError("saw the distant target at launch");
                if ((world.sealed && seenAt >= 0) || (!descending() && rockets == 0)) {
                    // A burn in progress may need to coast out before handover.
                    int deadline = movingView ? seenAt + 50 : closeAt > 0 ? closeAt + 40 : 0;
                    if (f.tick() > deadline || cmd != null && (deadline == 0 || cmd.actions().contains(Action.IGNITE)))
                        throw new AssertionError(this + " continued toward an inaccessible pad");
                    if (cmd == null && decision.status().startsWith("CORRIDOR_VERTICAL_")) return;
                }
                if (cmd == null || f.tick() == 0 && !pilot.estimate().enough())
                    throw new AssertionError(this + " " + delay + "/" + burn + " at " + f.tick()
                            + " " + decision.status() + " " + f.position());
                if (cmd.actions().contains(Action.IGNITE)) fire = f.tick() + 1;
                int age = f.tick() + 1 - fire;
                // After the target loads, later rockets may have different timing.
                boolean alternate = movingView && f.requested() % 2 == 0;
                int onset = alternate ? Plan.ACK + Plan.DELAY - delay : delay;
                int duration = alternate ? 20 + 31 - burn : burn;
                f = sim.frame(sim.step(cmd.look(), cmd.actions(), age == Plan.ACK, age == onset ? duration : 0));
                var prediction = pilot.observeLive(f.velocity());
                if (!prediction.position().equals(f.position()) || prediction.result() != f.result())
                    throw new AssertionError(this + " replay divergence at " + f.tick());
                var p = f.position();
                // Count only time over the inaccessible column. Braking on the
                // correct floor near the end of the flight is expected.
                boolean wrongFloor = descending() ? p.y() >= 96 : p.y() < 66;
                if (wrongFloor && input.target().distance(p) < 8 && ++hovering > 36)
                    throw new AssertionError(this + " circling on the wrong floor");
                crossed |= descending() ? p.y() < 96 && p.y() > 93 && p.x() > 18
                        : p.y() >= 74 && p.y() <= 76 && abs(p.x() - .5) > 23;
            }
            if (world.sealed || seenAt < 0 || !crossed || f.result() != Replay.Result.SUCCESS)
                throw new AssertionError(this + " failed to traverse the entrance " + f);
        }
    }

    static void check() {
        for (var route : List.of(
                new Route(Layout.MINE, Mode.GLIDE, 0),
                new Route(Layout.MINE, Mode.GROUND, 0),
                new Route(Layout.MINE, Mode.GROUND, 64),
                new Route(Layout.NARROW, Mode.GROUND, 0),
                new Route(Layout.NARROW, Mode.GROUND, 120),
                new Route(Layout.NETHER, Mode.GLIDE, 0),
                new Route(Layout.NETHER, Mode.GROUND, 0),
                new Route(Layout.NETHER, Mode.GROUND, 120),
                new Route(Layout.THIN, Mode.GLIDE, 0),
                new Route(Layout.MINE, Mode.GROUND, 120, true, 6),
                new Route(Layout.NETHER, Mode.GROUND, 120, true, 6))) {
            route.fly(0, 1, 20);
            route.fly(-1, 1, 20);
            route.fly(-1, 2, 31);
        }
        // A long first impulse can overshoot the narrow shaft and leave
        // too little headroom for a second attempt along the same heading.
        new Route(Layout.NARROW, Mode.GROUND, 0).fly(-1, 1, 30);
        new Route(Layout.MINE, Mode.GROUND, 64).fly(10, 2, 31);
        new Route(Layout.NETHER, Mode.GLIDE, 0).fly(10, 1, 20);
        // The descent has sufficient energy. The climb cannot cross the deck without thrust.
        new Route(Layout.MINE, Mode.GLIDE, 0, false, 0).fly(-1, 1, 20);
        new Route(Layout.NETHER, Mode.GLIDE, 0, false, 0).fly(-1, 1, 20);
    }
}
