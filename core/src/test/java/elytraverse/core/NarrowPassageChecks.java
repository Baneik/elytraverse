package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

import java.util.*;

/** Departure gates that fall between the usual frontier lattice rows. */
final class NarrowPassageChecks {
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");
    private static final Box MAP = new Box(new Cell(-128, 0, -128), new Cell(512, 200, 512));
    private static final Vec START = new Vec(.5, 64, .5);
    private static final Vec GOAL = new Vec(.5, 64, 320.5);

    private record Gate(int z, int x, int radius, int floor, int roof) {
        Block block(Cell c) {
            if (c.y() == 63 && abs(c.z() - 320) <= 1 && abs(c.x()) <= 1) return PAD;
            if (c.y() < 64 || c.y() >= 80 || abs(c.x()) > 9 || c.z() < -24 || c.z() > 344) return WALL;
            if (c.z() >= z && c.z() < z + 8 && (abs(c.x() - x) > radius || c.y() < floor || c.y() >= roof))
                return WALL;
            return Block.AIR;
        }

        void check(boolean fly) {
            var task = new Scenario(MAP, new Start(Mode.GROUND, START, Vec.ZERO, new Physics.Look(0, 0)),
                    new Gear(430, 12, 0), new Target("pad", GOAL, .6, 0), new Limits(1300, 12, .35, .2), 2,
                    List.of(), Map.of(), Set.of(), Map.of(), Set.of());
            var view = new Terrain(MAP, c -> c.z() > 160 ? Block.UNKNOWN : block(c));
            var route = Corridor.extend(view, START, GOAL, true, false, Corridor.Frontier.REFINED);
            if (route == null || route.endpoint().z() < 120) throw new AssertionError("truncated exit " + this);
            var inside = route.aim(new Vec(x + .5, roof - .5, z - 4.5), Vec.ZERO);
            if (inside.z() < z || inside.z() >= z + 8
                    || view.sweep(inside, Vec.ZERO, GLIDING, null).kind() != Kind.CLEAR)
                throw new AssertionError("clipped gate " + inside);
            if (!fly) {
                // The centerline fits, but the sampled launch timings cannot
                // hold this height through the full eight-block opening.
                if (new Cruise(task, view, 1).decide(false).command() != null)
                    throw new AssertionError("unverified launch " + this);
                return;
            }
            for (int i = 0; i < 24; i++) {
                var r = EnclosureStudy.run(task, this::block, 1, 1 + i % 2, i / 2, 160, null, 0, 1, 320);
                if (!r.status().equals("SUCCESS")) throw new AssertionError(this + " timing=" + i + " " + r);
            }
        }
    }

    static void check() {
        // Feet at Y=66.5 clear the first lintel, but the head clips it by .1.
        new Gate(24, 0, 6, 64, 67).check(true);
        new Gate(24, 4, 0, 68, 71).check(true);
        new Gate(24, 0, 6, 66, 67).check(false);
        // Four ordinary trials pass on this route, but a late 25-tick
        // burn misses the opening unless the closer guide is chosen.
        new Gate(84, 4, 0, 68, 72).check(true);

        var shortView = new Terrain(MAP, c -> c.z() < 112 ? Block.AIR : Block.UNKNOWN);
        if (Corridor.extend(shortView, START, GOAL, true, false, Corridor.Frontier.REFINED) != null)
            throw new AssertionError("insufficient follow-up terrain");
        // A diagonal chain of cells has a clear sampled centerline, but
        // the body would cut through a corner at every step.
        for (var edge : List.of(WALL, Block.UNKNOWN)) {
            var diagonal = new Terrain(MAP, c -> c.x() == c.z() ? Block.AIR : edge);
            if (Corridor.extend(diagonal, START, GOAL.add(new Vec(320, 0, 0)), true, false,
                    Corridor.Frontier.REFINED) != null)
                throw new AssertionError("clipped diagonal " + edge);
        }
    }

    public static void main(String[] args) {
        check();
    }
}
