package elytraverse.core;

import static elytraverse.core.Terrain.*;

import java.util.ArrayList;
import java.util.List;

final class MazeRouteChecks {
    private static final Box MAP = new Box(new Cell(-160, 0, -160), new Cell(160, 128, 240));
    private static final Terrain OPEN = new Terrain(MAP);
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Vec START = new Vec(.5, 64.25, .5);

    private static Vec at(int x, int y, int z) {
        return START.add(new Vec(x, y, z));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void bends() {
        var a = at(-40, 0, 0);
        var b = at(-40, 6, 0);
        var c = at(-37, 6, 0);
        var d = at(-37, 6, 32);
        var source = new ArrayList<>(List.of(START, a, b, c, d, at(100, 6, 32)));
        var route = new MazeRoute(source);
        source.clear();
        var first = List.of(START, a, b, c, at(-37, 6, 15));
        require(route.next(OPEN, START).equals(first) && !route.last(), "lost a close vertical bend");
        require(route.remaining() == 218, "issuing a leg advanced the aircraft");
        var forecast = route.copy();
        var away = at(-32, 0, 0);
        require(forecast.next(OPEN, away).equals(List.of(away, a, b, c, d, at(-22, 6, 32))),
                "moving away from the destination is progress on this route");
        require(forecast.remaining() == 186 && route.remaining() == 218, "shared forecast cursor");
        require(!forecast.next(OPEN, at(-26, 0, 0)).isEmpty() && forecast.remaining() == 186,
                "backtracking resurrected retired bends");
        require(route.next(OPEN, first.getLast()).equals(List.of(first.getLast(), d, at(10, 6, 32))),
                "could not advance across several observed bends");
    }

    private static void switchback() {
        var route = new MazeRoute(List.of(START, at(0, 0, 24), at(3, 0, 24), at(3, 0, -100)));
        route.next(OPEN, START);
        var close = at(2, 0, 2);
        var wall = new Terrain(MAP, c -> c.x() == 1 && c.z() < 20 ? WALL : Block.AIR);
        require(route.copy().next(wall, close).isEmpty(), "joined through a wall");
        require(route.next(OPEN, close).get(1).equals(at(0, 0, 24)) && route.remaining() == 149,
                "a nearby return segment skipped the outward leg");
        require(route.next(OPEN, at(0, 18, 2)).isEmpty(), "accepted another floor");
    }

    private static void recheck() {
        var route = new MazeRoute(List.of(START, at(0, 0, 152)));
        var p = at(0, 0, 32);
        var thin = new Block(Shape.PARTIAL, "", List.of(new Part(.71, .3, .1, .8, .6, .2)));
        for (var obstacle : List.of(WALL, Block.UNKNOWN, new Block(Shape.DANGER, ""), thin)) {
            var changed = new Terrain(MAP, c -> c.y() == 64 && c.z() == 83 ? obstacle : Block.AIR);
            var copy = route.copy();
            require(copy.next(changed, START).equals(List.of(START, at(0, 0, 64))), "read beyond leg");
            require(copy.next(changed, p).isEmpty() && !copy.last(), "unclear short leg " + obstacle);
        }
        route.next(OPEN, START);
        var behind = new Terrain(MAP, c -> c.z() == 15 ? WALL : Block.AIR);
        require(route.next(behind, p).equals(List.of(p, at(0, 0, 96))), "blocked behind the aircraft");
    }

    private static void tail() {
        var end = at(0, 0, 88);
        var route = new MazeRoute(List.of(START, START, end));
        require(route.next(OPEN, START).equals(List.of(START, at(0, 0, 64))) && !route.last(),
                "incorrect short tail threshold");
        var p = at(0, 0, 1);
        require(route.next(OPEN, p).equals(List.of(p, end)) && route.last(), "left a tiny tail");
        require(route.next(OPEN, end).isEmpty() && route.remaining() == 0, "repeated the end");
        require(new MazeRoute(List.of(START)).next(OPEN, START).isEmpty(), "one-point leg");
    }

    static void check() {
        bends();
        switchback();
        recheck();
        tail();
    }

    public static void main(String[] args) {
        check();
    }
}
