package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

import java.util.*;

/** A fork with a misleading straight branch and a parallel route to the pad. */
final class ExplorationChecks {
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");
    private static final Box MAP = new Box(new Cell(-512, 0, -512), new Cell(512, 255, 512));

    private record Fork(int distance, int deadEnd, int offset, boolean east) {
        Block block(Cell c) {
            int x = east ? c.z() : c.x();
            int z = east ? c.x() : c.z();
            if (c.y() == 63 && abs(z - distance) <= 1 && abs(x) <= 1) return PAD;
            if (c.y() < 64 || c.y() >= 88 || z < -28 || z > distance + 28) return WALL;
            double side = offset * clamp(min(z, distance - z) / 68.0, 0, 1);
            return abs(x - side) <= 15 || z <= deadEnd && abs(x) <= 12 ? Block.AIR : WALL;
        }

        void check(int stock) {
            var start = new Start(Mode.GROUND, new Vec(.5, 64, .5), Vec.ZERO, new Physics.Look(0, 0));
            var goal = new Vec(east ? distance + .5 : .5, 64, east ? .5 : distance + .5);
            var task = new Scenario(MAP, start, new Gear(428, stock, 0),
                    new Target("pad", goal, .6, 0), new Limits(1500, stock, .35, .2), 2,
                    List.of(), Map.of(), Set.of(), Map.of(), Set.of());
            for (int i = 0; i < 24; i++) {
                var r = EnclosureStudy.run(task, this::block, 1, i % 2 + 1, i / 2, 96, null,
                        east ? 1 : 0, east ? 0 : 1, distance);
                if (!r.status().equals("SUCCESS") || r.rockets() > stock)
                    throw new AssertionError(this + " timing=" + i + " " + r);
            }
        }
    }

    static void check() {
        new Fork(180, 45, 48, false).check(8);
        new Fork(260, 110, -56, true).check(8);
    }

    public static void main(String[] args) {
        check();
    }
}
