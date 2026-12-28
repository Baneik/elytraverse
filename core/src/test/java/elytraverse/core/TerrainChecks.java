package elytraverse.core;

import java.util.Random;

import static elytraverse.core.Terrain.*;
import static elytraverse.core.Terrain.Kind.*;

public final class TerrainChecks {
    private static final Block PAD = new Block(Shape.SOLID, "pad");

    private static Box cell(int x, int y, int z) {
        var c = new Cell(x, y, z);
        return new Box(c, c);
    }

    private static void expect(Hit hit, Kind kind, double time, int version) {
        if (hit.kind() != kind || hit.version() != version) {
            throw new AssertionError("expected=" + kind + " version=" + version + " actual=" + hit);
        }
        PhysicsChecks.near(kind + " time", time, hit.fraction());
    }

    private static void compare(Terrain direct, Terrain indexed, Vec p, Vec d, double height, String support) {
        Hit a = direct.sweep(p, d, height, support);
        Hit b = indexed.sweep(p, d, height, support);
        if (!a.equals(b)) throw new AssertionError(p + " move=" + d + " expected=" + a + " actual=" + b);
    }

    private static void partialChecks() {
        var step = new Block(Shape.PARTIAL, "pad", java.util.List.of(
                new Part(0, 0, 0, 1, .5, 1), new Part(.5, .5, 0, 1, 1, 1)));
        var wire = step.encode().split(":");
        if (!step.equals(Block.parse(wire[0], wire[1]))) throw new AssertionError("partial log");
        for (boolean indexed : new boolean[] {false, true}) {
            var map = new Terrain(new Box(new Cell(-3, -8, -3), new Cell(3, 4, 3)), indexed);
            map.fill(0, cell(0, -2, 0), step);
            var low = new Vec(.1, -1.5, .5);
            var high = new Vec(.5, -1, .5);
            expect(map.sweep(low, Vec.ZERO, STANDING, "pad"), CLEAR, 1, 0);
            expect(map.sweep(low, new Vec(.4, 0, 0), STANDING, "pad"), BLOCKED, .25, 0);
            expect(map.sweep(high, Vec.ZERO, STANDING, "pad"), CLEAR, 1, 0);
            for (var p : new Vec[] {low, high}) {
                var hit = map.motion(p.withY(0), new Vec(0, -2, 0), GLIDING, null);
                expect(hit, TOUCH, -p.y() / 2, 0);
                PhysicsChecks.near("tread", p.y(), hit.top());
                var requested = new Scenario.Target("pad", p.withY(-1), .6, 0, 1);
                if (!map.resolve(requested).center().equals(p)) throw new AssertionError("tread height");
            }
            var pane = new Block(Shape.PARTIAL, "pad",
                    java.util.List.of(new Part(.4375, 0, .4375, .5625, 1, .5625)));
            map.fill(0, cell(0, -2, 0), pane);
            expect(map.sweep(high, new Vec(1, 0, 0), STANDING, "pad"), UNSUPPORTED, .3625, 0);
            expect(map.sweep(high.withY(-1.5), Vec.ZERO, GLIDING, null), BLOCKED, 0, 0);
            expect(map.sweep(low, Vec.ZERO, GLIDING, null), CLEAR, 1, 0);
            var target = new Scenario.Target("pad", high.withY(0), .6, 0, 1);
            var locked = map.resolve(target);
            if (!locked.center().equals(high) || locked.drop() != 0) throw new AssertionError("one block");
            map.fill(0, cell(0, -2, 0), Block.AIR);
            map.fill(0, cell(0, -3, 0), PAD);
            if (map.resolve(locked) != locked || map.resolve(target) != target)
                throw new AssertionError("wrong floor");
            for (var b : new Block[] {Block.UNKNOWN, new Block(Shape.DANGER, "")}) {
                map.fill(0, cell(0, -1, 0), b);
                map.fill(0, cell(0, -2, 0), PAD);
                if (map.resolve(target) != target) throw new AssertionError("blind projection");
            }
        }
    }

    private static void indexChecks() {
        partialChecks();
        // The player leaves the ledge before the diagonal reaches its top.
        // Both terrain backends must still catch vertical clipping.
        for (boolean indexed : new boolean[]{true, false}) {
            var ledge = new Terrain(new Box(new Cell(-3,-2,-3), new Cell(3,5,3)), indexed);
            ledge.fill(0, cell(0, 0, 0), PAD);
            var start = new Vec(.31, 1.43, .31);
            var move = new Vec(-.03, -.46, -1.06);
            expect(ledge.sweep(start, move, GLIDING, null), CLEAR, 1, 0);
            expect(ledge.motion(start, move, GLIDING, null), BLOCKED, 0, 0);
        }
        var bounds = new Box(new Cell(-12, -66, -12), new Cell(12, 70, 12));
        var direct = new Terrain(bounds);
        var indexed = new Terrain(bounds, true);
        direct.fill(0, cell(0, -2, 0), PAD);
        indexed.fill(0, cell(0, -2, 0), PAD);
        // 0.9 - 1.9 rounds above -1, while (-1 - 0.9) / -1.9 rounds to 1.
        compare(direct, indexed, new Vec(0.5, 0.9, 0.5), new Vec(0, -1.9, 0), GLIDING, null);
        var blocks = new Block[]{PAD, Block.UNKNOWN, new Block(Shape.SLAB, "pad"),
                new Block(Shape.DANGER, ""), Block.AIR};
        int tick = 0;
        // Include the sign bit and the first bit of each vertical word.
        for (int y : new int[]{-66, -3, -2, 61, 62, 70}) {
            for (Block b : blocks) {
                var box = cell(-1, y, 0);
                direct.fill(++tick, box, b);
                indexed.fill(tick, box, b);
                compare(direct, indexed, new Vec(-3, y + 0.25, 0.5), new Vec(6, 0, 0), GLIDING, null);
                compare(direct, indexed, new Vec(-0.5, y + 1.25, 0.5), new Vec(0, -1, 0), GLIDING, null);
                compare(direct, indexed, new Vec(-0.5, y + 1, 0.5), Vec.ZERO, STANDING, "pad");
            }
        }
        // Insert, replace and erase a known obstruction inside a single word.
        var p = new Vec(-3, 4, 0.5);
        var d = new Vec(6, 0, 0);
        for (Block b : blocks) {
            long hits = indexed.emptySweeps();
            direct.fill(++tick, cell(0, 4, 0), b);
            indexed.fill(tick, cell(0, 4, 0), b);
            compare(direct, indexed, p, d, GLIDING, null);
            if (indexed.emptySweeps() != hits + (b.equals(Block.AIR) ? 1 : 0)) {
                throw new AssertionError("stale occupancy after " + b);
            }
        }
        Random random = new Random(24);
        for (int i = 0; i < 20_000; i++) {
            if (i % 10 == 0) {
                int x = random.nextInt(-12, 11), y = random.nextInt(-66, 69), z = random.nextInt(-12, 11);
                var region = new Box(new Cell(x, y, z), new Cell(x + 2, y + 2, z + 2));
                Block b = blocks[random.nextInt(blocks.length)];
                direct.fill(++tick, region, b);
                indexed.fill(tick, region, b);
            }
            Vec start = new Vec(random.nextDouble(-13, 14), random.nextDouble(-67, 72), random.nextDouble(-13, 14));
            Vec move = new Vec(random.nextDouble(-5, 5), random.nextDouble(-4, 4), random.nextDouble(-5, 5));
            compare(direct, indexed, start, move, i % 2 == 0 ? STANDING : GLIDING, null);
        }
        var huge = new Terrain(new Box(new Cell(-30_000_000, -64, -30_000_000),
                new Cell(30_000_000, 320, 30_000_000)), true);
        huge.fill(1, cell(0, 4, 0), Block.UNKNOWN);
        expect(huge.sweep(p, d, GLIDING, null), UNKNOWN, 2.7 / 6, 1);
    }

    public static void main(String... args) {
        var world = new Terrain(new Box(new Cell(-8, -3, -8), new Cell(8, 4, 8)));
        world.fill(0, cell(-1, 0, 0), PAD);
        Vec p = new Vec(-3, 0.25, 0.5);
        Vec east = new Vec(6, 0, 0);
        expect(world.sweep(p, east, GLIDING, null), BLOCKED, 1.7 / 6, 0);
        expect(world.sweep(p.add(east), east.scale(-1), GLIDING, null), BLOCKED, 2.7 / 6, 0);
        expect(world.sweep(new Vec(-3, 0, -0.3), east, GLIDING, null), CLEAR, 1, 0);
        expect(world.sweep(new Vec(-3, 0, -0.299), east, GLIDING, null), BLOCKED, 1.7 / 6, 0);
        expect(world.sweep(new Vec(-2, 0, 0), new Vec(4, 0, 5), GLIDING, null), BLOCKED, 0.175, 0);
        expect(world.sweep(new Vec(-2, 0, 1), new Vec(4, 0, 5), GLIDING, null), CLEAR, 1, 0);
        expect(world.sweep(new Vec(-0.5, -1, 0.5), new Vec(0, 2, 0), GLIDING, null), BLOCKED, 0.2, 0);
        expect(world.sweep(new Vec(-0.5, 0.8, 0.5), Vec.ZERO, STANDING, null), BLOCKED, 0, 0);
        expect(world.sweep(new Vec(-0.5, 2, 0.5), new Vec(0, -1, 0), GLIDING, null), TOUCH, 1, 0);

        var slab = new Block(Shape.SLAB, "low");
        world.fill(1, cell(-1, 0, 0), slab);
        expect(world.sweep(p.withY(0.5), east, GLIDING, null), CLEAR, 1, 1);
        expect(world.sweep(p.withY(0.499), east, GLIDING, null), BLOCKED, 1.7 / 6, 1);
        expect(world.sweep(new Vec(-0.5, 1, 0.5), new Vec(0, -2, 0), GLIDING, null), TOUCH, 0.25, 1);
        expect(world.sweep(new Vec(-0.5, 0.5, 0.5), Vec.ZERO, STANDING, "low"), CLEAR, 1, 1);
        expect(world.sweep(new Vec(-0.5, 0.5, 0.5), Vec.ZERO, STANDING, "pad"), UNSUPPORTED, 0, 1);

        world.fill(2, cell(1, 0, 0), Block.UNKNOWN);
        expect(world.sweep(p.withY(0.7), east, GLIDING, null), UNKNOWN, 3.7 / 6, 2);
        expect(world.sweep(new Vec(8, 0, 2), east, GLIDING, null), UNKNOWN, 0.7 / 6, 2);
        world.fill(3, cell(1, 0, 0), new Block(Shape.DANGER, ""));
        expect(world.sweep(new Vec(1.5, 1, 0.5), Vec.ZERO, STANDING, ""), DANGER, 0, 3);
        expect(world.sweep(p.withY(0.7), east, GLIDING, null), DANGER, 3.7 / 6, 3);

        Vec start = new Vec(-0.5, 1, 0.5), slide = new Vec(2, 0, 0);
        world.fill(4, new Box(new Cell(-1, 0, 0), new Cell(1, 0, 0)), PAD);
        expect(world.sweep(start, slide, STANDING, "pad"), CLEAR, 1, 4);
        world.fill(5, cell(0, 0, 0), Block.AIR);
        expect(world.sweep(start, slide, STANDING, "pad"), UNSUPPORTED, 0.4, 5);
        expect(world.sweep(start, new Vec(0.8, 0, 0), STANDING, "pad"), UNSUPPORTED, 1, 5);
        world.fill(6, cell(0, 0, 0), Block.UNKNOWN);
        expect(world.sweep(start, slide, STANDING, "pad"), UNKNOWN, 0.1, 6);
        indexChecks();
        System.out.println("Terrain checks passed");
    }
}
