package elytraverse.core;

import static elytraverse.core.Terrain.*;
import static java.lang.Math.abs;

import java.util.List;

final class MazeContinuationChecks {
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Vec START = new Vec(-38.5, 30.5, .5);
    private static final Vec GOAL = new Vec(39.5, 30.5, .5);

    static void check() {
        // Both queues discover the narrow opening before the normal cutoff,
        // but its clearance penalty delays it behind wider dead ends.
        var bounds = new Box(new Cell(-64, 0, -128), new Cell(64, 64, 128));
        for (var opening : List.of(Block.AIR, WALL, Block.UNKNOWN, new Block(Shape.DANGER, ""))) {
            int[] reads = {0};
            var map = new Terrain(bounds, c -> {
                if (++reads[0] > 100_000) throw new AssertionError("renewed maze read budget");
                if (abs(c.x()) > 51 || abs(c.y() - 30) > 6 || abs(c.z()) > 108) return WALL;
                if (abs(c.x()) > 1) return Block.AIR;
                return c.y() == 30 && c.z() == 48 ? opening : WALL;
            });
            if (!Maze.find(map, START, GOAL, false).isEmpty())
                throw new AssertionError("expected normal cutoff");
            int before = reads[0];
            reads[0] = 0;
            var path = Maze.find(map, START, GOAL);
            if (opening != Block.AIR) {
                if (!path.isEmpty() || reads[0] != before)
                    throw new AssertionError("continued without overlap " + opening);
                continue;
            }
            if (path.isEmpty() || !path.getFirst().equals(START) || !path.getLast().equals(GOAL))
                throw new AssertionError("missing late crossing");
            reads[0] = 0;
            for (int i = 1; i < path.size(); i++) {
                var p = path.get(i - 1);
                if (map.sweep(p, path.get(i).add(p.scale(-1)), GLIDING, null).kind() != Kind.CLEAR)
                    throw new AssertionError("blocked late crossing");
            }
        }
    }
}
