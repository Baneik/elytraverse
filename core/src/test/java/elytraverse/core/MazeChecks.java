package elytraverse.core;

import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

import java.util.List;

final class MazeChecks {
    private static final Box BOUNDS = new Box(new Cell(-150, -64, -128), new Cell(150, 128, 128));
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block LAVA = new Block(Shape.DANGER, "");

    private static List<Vec> passage(Terrain map, Vec start, Vec goal) {
        var route = Maze.find(map, start, goal);
        if (route.size() < 2 || !route.getFirst().equals(start) || !route.getLast().equals(goal))
            throw new AssertionError("missing passage " + route);
        for (int i = 1; i < route.size(); i++) {
            var p = route.get(i - 1);
            var d = route.get(i).add(p.scale(-1));
            if (map.sweep(p, d, GLIDING, null).kind() != Kind.CLEAR)
                throw new AssertionError("clipped corner " + route);
        }
        return route;
    }

    private static void layers() {
        var start = new Vec(.8, -28.5, .7);
        var goal = new Vec(83.5, -4.5, .5);
        // The direct lower gallery ends below the target. Both directions
        // must pass through a shaft on the far side of the departure.
        for (var barrier : List.of(Block.AIR, WALL, LAVA, Block.UNKNOWN)) {
            var map = new Terrain(BOUNDS, c -> {
                if (abs(c.z()) > 3 || c.x() < -31 || c.x() > 92) return WALL;
                if (c.y() >= -32 && c.y() <= -24 || c.y() >= -8 && c.y() <= 0) return Block.AIR;
                if (c.x() < -23 && c.y() > -24 && c.y() < -8)
                    return c.y() == -16 ? barrier : Block.AIR;
                return WALL;
            });
            if (barrier == Block.AIR) {
                var path = passage(map, start, goal);
                if (path.stream().noneMatch(q -> q.x() < -22))
                    throw new AssertionError("skipped the shaft");
                var shift = new Vec(0, 64, 0);
                var snapshot = new Terrain(new Box(new Cell(-150, 0, -128), new Cell(150, 192, 128)),
                        c -> map.at(c.x(), c.y() - 64, c.z()));
                var other = passage(snapshot, start.add(shift), goal.add(shift));
                if (path.size() != other.size()) throw new AssertionError("changed cave bends");
                for (int i = 0; i < path.size(); i++)
                    if (Guidance.dist(path.get(i).add(shift), other.get(i)) > 1e-8)
                        throw new AssertionError("shifted cave lattice");
                passage(map, goal, start);
            } else if (!Maze.find(map, start, goal).isEmpty()) {
                throw new AssertionError("crossed " + barrier);
            }
        }
    }

    private static void width() {
        var map = new Terrain(BOUNDS, c -> {
            if (c.y() < 0 || c.y() > 7 || abs(c.z()) > 20 || c.x() < -8 || c.x() > 96) return WALL;
            if (c.x() >= 18 && c.x() <= 60 && !(c.z() == 0 && c.y() == 3) && abs(c.z() - 9) > 3)
                return WALL;
            return Block.AIR;
        });
        var path = passage(map, new Vec(.5, 3.2, .5), new Vec(84.5, 3.2, .5));
        if (path.stream().noneMatch(q -> q.z() > 6)) throw new AssertionError("preferred a slit " + path);
    }

    static void check() {
        layers();
        width();

        // A straight shortcut exactly grazes the pillar at (-6.3, 3.3).
        // Cutting it into legs can round the contact into a collision.
        var pillar = new Terrain(BOUNDS, c -> c.x() == -6 && c.z() == 2 ? WALL : Block.AIR);
        var bent = passage(pillar, new Vec(-8.5, 3.2, -5.5), new Vec(-5.5, 3.2, 6.5));
        if (bent.size() < 3) throw new AssertionError("tangent shortcut");

        int[] reads = {0};
        var map = new Terrain(BOUNDS, c -> {
            if (++reads[0] > 100_000) throw new AssertionError("maze search budget");
            return c.x() == 0 ? WALL : Block.AIR;
        });
        if (!Maze.find(map, new Vec(-50.5, 42.5, .5), new Vec(50.5, 42.5, .5)).isEmpty())
            throw new AssertionError("sealed partition");
    }

    public static void main(String[] args) {
        check();
    }
}
