package elytraverse.core;

import static elytraverse.core.Terrain.*;

import java.util.List;

/** A steep shaft between galleries with a low approach over the pad. */
final class MazeGateChecks {
    private static final Box BOUNDS = new Box(new Cell(-16, 0, -16), new Cell(160, 80, 16));
    private static final Block WALL = new Block(Shape.SOLID, "");

    private static Block gallery(Cell c) {
        if (c.y() < 3 || c.y() >= 61 || Math.abs(c.z()) > 4) return WALL;
        if (c.y() >= 10 && c.y() < 50 && (c.x() < 11 || c.x() > 16)) return WALL;
        return Block.AIR;
    }

    static void check() {
        var start = new Vec(.5, 4.2, .5);
        var approach = new Vec(48.5, 53.2, .5);
        var path = List.of(start, new Vec(11.5, 4.2, .5), new Vec(11.5, 53.2, .5), approach);
        var open = new Terrain(BOUNDS, MazeGateChecks::gallery);
        var gates = Maze.gates(open, path);
        if (gates.size() <= path.size() || open.queries() > 16_000 || !gates.getFirst().equals(start)
                || !gates.getLast().equals(approach.withY(approach.y() + 3))
                || gates.stream().noneMatch(p -> p.y() > 20 && p.y() < 40 && p.x() > 12)
                || !Corridor.clearTrail(open, gates))
            throw new AssertionError("missing shaft clearance or braking height " + gates);

        // A clear upper gallery does not prove there is room to brake above
        // the pad. Check the entire vertical connection to the raised aim.
        for (var block : List.of(WALL, Block.UNKNOWN, new Block(Shape.DANGER, ""))) {
            var low = new Terrain(BOUNDS, c -> c.x() == 48 && c.y() == 55 ? block : gallery(c));
            var sealed = new Terrain(BOUNDS, c -> c.y() == 28 ? block : gallery(c));
            if (!Maze.gates(low, path).isEmpty() || !Maze.gates(sealed, path).isEmpty())
                throw new AssertionError("crossed " + block);
        }

        var ramp = List.of(start, new Vec(50.5, 29.2, .5), new Vec(100.5, 53.2, .5));
        var untouched = new Terrain(BOUNDS, c -> { throw new AssertionError("unnecessary gate search"); });
        if (!Maze.gates(untouched, ramp).isEmpty() || !Maze.gates(untouched, path.reversed()).isEmpty())
            throw new AssertionError("not a steep ascent");
    }

    public static void main(String[] args) {
        check();
    }
}
