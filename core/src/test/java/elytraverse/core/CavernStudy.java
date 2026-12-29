package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** Paired trials on a snapshot of the test client's loaded voxels. */
public final class CavernStudy {
    static final int SIZE = 256, HEIGHT = 128;
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");
    private static final Block DANGER = new Block(Shape.DANGER, "");
    private static final Box MAP = new Box(new Cell(-128, 0, -128), new Cell(127, 255, 127));
    private final byte[] cells = new byte[SIZE * SIZE * HEIGHT];
    private final List<Vec> sites = new ArrayList<>();

    public CavernStudy(java.util.function.Function<Cell, Block> source) {
        int i = 0;
        for (int x = -128; x < 128; x++)
            for (int z = -128; z < 128; z++)
                for (int y = 0; y < HEIGHT; y++) {
                    var block = source.apply(new Cell(x, y, z));
                    cells[i++] = switch (block.shape()) {
                        case AIR -> 0;
                        case SOLID -> 1;
                        case UNKNOWN -> throw new IllegalStateException("incomplete snapshot");
                        default -> 2;
                    };
                }
        sample();
    }

    public void save(Path file) throws IOException {
        try (var out = new GZIPOutputStream(Files.newOutputStream(file))) { out.write(cells); }
    }

    CavernStudy(Path file) throws IOException {
        try (var in = new GZIPInputStream(Files.newInputStream(file))) {
            new DataInputStream(in).readFully(cells);
            if (in.read() != -1) throw new IOException("unexpected snapshot size");
        }
        sample();
    }

    private byte at(int x, int y, int z) {
        return cells[((x + 128) * SIZE + z + 128) * HEIGHT + y];
    }

    // Both endpoints need a solid support and 3x3x5 space. No test of intervening
    // terrain, reachability, controller output or timing enters the sampling.
    private void sample() {
        for (int x = -104; x < 104; x++)
            for (int z = -104; z < 104; z++)
                next: for (int y = 2; y <= HEIGHT - 5; y++) {
                    if (at(x, y - 1, z) != 1 || at(x, y, z) != 0) continue;
                    for (int i = x - 1; i <= x + 1; i++)
                        for (int j = z - 1; j <= z + 1; j++)
                            for (int h = y; h < y + 5; h++) if (at(i, h, j) != 0) continue next;
                    sites.add(new Vec(x + .5, y, z + .5));
                }
    }

    public record Pair(Vec start, Vec goal) {}
    public Pair pair(int index) {
        var r = new SplittableRandom(0x9e3779b97f4a7c15L * index + 285781).split();
        int range = 56 + index % 3 * 44;
        for (int i = 0; i < 10000 && !sites.isEmpty(); i++) {
            var a = sites.get(r.nextInt(sites.size()));
            var b = sites.get(r.nextInt(sites.size()));
            double d = b.add(a.scale(-1)).horizontal();
            if (d >= range && d < range + 44) return new Pair(a, b);
        }
        throw new IllegalStateException("no pair in distance band");
    }

    Block read(Cell c, Vec g) {
        if (c.y() >= HEIGHT) return Block.UNKNOWN;
        return switch (at(c.x(), c.y(), c.z())) {
            case 0 -> Block.AIR;
            case 1 -> c.y() == g.y() - 1 && abs(c.x() + .5 - g.x()) <= 1
                    && abs(c.z() + .5 - g.z()) <= 1 ? PAD : WALL;
            default -> DANGER;
        };
    }

    static Scenario task(Pair pair) {
        var start = new Start(Mode.GROUND, pair.start(), Vec.ZERO, new Physics.Look(0, 0));
        return new Scenario(MAP, start, new Gear(428, 8, 0),
                new Target("pad", pair.goal(), .6, 0), new Limits(1200, 8, .35, .2), 2,
                List.of(), Map.of(), Set.of(), Map.of(), Set.of());
    }

    static SplittableRandom timing(int index) {
        return new SplittableRandom(index * 887831L + 837);
    }

    private void row(int i, int delay, int window) {
        var pair = pair(i);
        var a = pair.start;
        var b = pair.goal;
        var delta = b.add(a.scale(-1));
        double d = delta.horizontal();
        var task = task(pair);
        var timing = timing(i);
        int offset = timing.nextInt(12);
        var r = EnclosureStudy.run(task, c -> read(c, b), 1, delay, offset, window, timing,
                delta.x() / d, delta.z() / d, d);
        System.out.printf(Locale.ROOT, "%d,%.1f,%.0f,%.1f,%.1f,%.0f,%.1f,%.1f,%d,%d,%s,%d,%d,%.2f,%d,%d,%d,%d,%d,%d,%d%n",
                i, a.x(), a.y(), a.z(), b.x(), b.y(), b.z(), d, delay, offset, r.status(),
                r.ticks(), r.rockets(), r.remaining(), r.work(), r.peak(), r.reads(), r.peakReads(),
                r.turns45(), r.turns90(), r.enRoute45());
    }

    public static void main(String[] args) throws IOException {
        var study = new CavernStudy(Path.of(args[0]));
        int count = args.length > 1 ? Integer.parseInt(args[1]) : 96;
        int window = args.length > 2 ? Integer.parseInt(args[2]) : 0;
        int first = args.length > 3 ? Integer.parseInt(args[3]) : 0;
        System.out.println("id,x,y,z,gx,gy,gz,d,delay,offset,status,ticks,rockets,remaining,work,peak,reads,peakReads,turns45,turns90,enRoute45");
        for (int i = first; i < first + count; i++)
            for (int delay = 1; delay <= 2; delay++) study.row(i, delay, window);
    }
}
