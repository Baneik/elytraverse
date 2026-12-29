package elytraverse.core;

import static elytraverse.core.Terrain.*;

import java.util.List;

final class MazeSmoothingChecks {
    private static final Box BOUNDS = new Box(new Cell(-8, -16, -16), new Cell(500, 24, 16));
    private static final Block WALL = new Block(Shape.SOLID, "");

    static void check() {
        var start = new Vec(.5, 4.2, .5);
        var goal = new Vec(40.5, 4.2, .5);
        var path = List.of(start, goal);
        for (var barrier : List.of(WALL, new Block(Shape.DANGER, ""), Block.UNKNOWN)) {
            // The original line fits next to the wall. Centering must not
            // drag it across a thin obstruction between two samples.
            var map = new Terrain(BOUNDS, c -> c.z() < 0 ? WALL
                    : c.x() == 10 && c.z() > 0 ? barrier : Block.AIR);
            var geometry = Maze.smoother(map);
            var sealed = Maze.smoother(new Terrain(BOUNDS, c -> c.x() == 10 ? barrier : Block.AIR));
            int count = Integer.MAX_VALUE;
            for (var scale : Maze.Scale.values()) {
                var centered = geometry.smooth(path, scale);
                if (centered.stream().noneMatch(p -> p.z() > 1)
                        || !centered.getFirst().equals(start) || !centered.getLast().equals(goal)
                        || !Corridor.clearTrail(map, centered) || centered.size() >= count)
                    throw new AssertionError("no safe wall clearance " + centered);
                count = centered.size();
                if (!sealed.smooth(path, scale).isEmpty()) throw new AssertionError("crossed " + barrier);
            }
        }

        var open = Maze.smoother(new Terrain(BOUNDS, c -> Block.AIR));
        for (var scale : Maze.Scale.values())
            if (!open.smooth(path, scale).isEmpty()) throw new AssertionError("repeated identical line");

        int[] reads = {0};
        var longRoute = new Terrain(BOUNDS, c -> {
            if (++reads[0] > 16_000) throw new AssertionError("smoothing read budget");
            return c.z() < 0 ? WALL : Block.AIR;
        });
        var geometry = Maze.smoother(longRoute);
        var longPath = List.of(start, new Vec(250.5, 4.2, .5));
        if (geometry.smooth(longPath, Maze.Scale.LOCAL).isEmpty()
                || !geometry.smooth(longPath, Maze.Scale.BROAD).isEmpty())
            throw new AssertionError("renewed smoothing budget");
    }

    public static void main(String[] args) {
        check();
    }
}
