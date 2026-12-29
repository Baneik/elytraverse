package elytraverse.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.function.IntBinaryOperator;

/** Voxel queries against one replay's current snapshot. */
public final class Terrain {
    public static final double HALF_WIDTH = 0.3, STANDING = 1.8, GLIDING = 0.6;

    public record Cell(int x, int y, int z) {
        public Cell {
            if (Math.abs((long) x) > 32_000_001 || Math.abs((long) y) > 32_000_001
                    || Math.abs((long) z) > 32_000_001) {
                throw new IllegalArgumentException("cell out of bounds");
            }
        }
    }

    public record Box(Cell min, Cell max) {
        public Box {
            if (min.x > max.x || min.y > max.y || min.z > max.z) {
                throw new IllegalArgumentException("inverted box");
            }
        }

        public boolean contains(Cell p) {
            return contains(p.x, p.y, p.z);
        }

        private boolean contains(int x, int y, int z) {
            return min.x <= x && x <= max.x && min.y <= y && y <= max.y && min.z <= z && z <= max.z;
        }

        public double volume() {
            return (max.x - min.x + 1.0) * (max.y - min.y + 1.0) * (max.z - min.z + 1.0);
        }
    }

    public enum Shape {
        AIR, SOLID, SLAB, PARTIAL, DANGER, UNKNOWN;

        boolean hasGeometry() {
            return this == SOLID || this == SLAB || this == PARTIAL;
        }
    }

    /** One nonempty collision box clipped to its owning voxel. */
    public record Part(double x0, double y0, double z0, double x1, double y1, double z1) {
        public Part {
            if (!(0 <= x0 && x0 < x1 && x1 <= 1 && 0 <= y0 && y0 < y1 && y1 <= 1
                    && 0 <= z0 && z0 < z1 && z1 <= 1))
                throw new IllegalArgumentException("invalid collision box");
        }

        public String encode() {
            return x0 + "," + y0 + "," + z0 + "," + x1 + "," + y1 + "," + z1;
        }

        static Part parse(String token) {
            var v = token.split(",", -1);
            if (v.length != 6) throw new IllegalArgumentException("expected six box coordinates");
            return new Part(Double.parseDouble(v[0]), Double.parseDouble(v[1]), Double.parseDouble(v[2]),
                    Double.parseDouble(v[3]), Double.parseDouble(v[4]), Double.parseDouble(v[5]));
        }
    }

    public record Block(Shape shape, String surface, List<Part> parts) {
        public Block(Shape shape, String surface) {
            this(shape, surface, List.of());
        }

        public static final Block AIR = new Block(Shape.AIR, "");
        public static final Block UNKNOWN = new Block(Shape.UNKNOWN, "");

        public Block {
            parts = List.copyOf(parts);
            if (parts.isEmpty() == (shape == Shape.PARTIAL) || parts.size() > 64)
                throw new IllegalArgumentException("invalid partial shape");
            if (shape != Shape.SOLID && shape != Shape.SLAB && shape != Shape.PARTIAL && !surface.isEmpty()) {
                throw new IllegalArgumentException("expected a supporting shape");
            }
        }

        public String encode() {
            StringBuilder b = new StringBuilder(shape.name());
            for (var part : parts) b.append('/').append(part.encode());
            if (!surface.isEmpty()) b.append(':').append(surface);
            return b.toString();
        }

        static Block parse(String spec, String surface) {
            if (!spec.startsWith("PARTIAL/")) return new Block(Shape.valueOf(spec), surface);
            var parts = new ArrayList<Part>();
            for (var token : spec.substring(8).split("/", -1)) parts.add(Part.parse(token));
            return new Block(Shape.PARTIAL, surface, parts);
        }

        double height() {
            return shape == Shape.SLAB ? 0.5 : 1;
        }
    }

    // Equal-time unsafe contacts take priority over an otherwise valid landing.
    public enum Kind { DANGER, UNKNOWN, BLOCKED, UNSUPPORTED, TOUCH, CLEAR }

    public record Hit(Kind kind, double fraction, Cell cell, int version, double top) {
        Hit(Kind kind, double fraction, Cell cell, int version) {
            this(kind, fraction, cell, version, Double.NaN);
        }
    }

    private final Box known;
    private final java.util.function.Function<Cell, Block> source;
    // Optional first free Y above the surface. Never used by the collision model.
    public static final int UNKNOWN_HEIGHT = Integer.MIN_VALUE;
    public record Column(int x, int z) {}
    final IntBinaryOperator heights;
    private final Map<Cell, Block> blocks = new HashMap<>();
    private final long[] occupancy;
    private final int depth, layers;
    private int version;
    private long queries, emptySweeps;

    public Terrain(Box known) {
        this(known, false);
    }

    Terrain(Box known, boolean indexed) {
        this(known, indexed, null, null);
    }

    // A live reader is valid only for the duration of one synchronous decision.
    // It must return UNKNOWN outside currently available chunks.
    public Terrain(Box known, java.util.function.Function<Cell, Block> source) {
        this(known, source, null);
    }

    public Terrain(Box known, java.util.function.Function<Cell, Block> source, IntBinaryOperator heights) {
        this(known, false, java.util.Objects.requireNonNull(source), heights);
    }

    private Terrain(Box known, boolean indexed, java.util.function.Function<Cell, Block> source,
            IntBinaryOperator heights) {
        this.known = known;
        this.source = source;
        this.heights = heights;
        depth = known.max.z - known.min.z + 1;
        layers = ((known.max.y - known.min.y) >> 6) + 1;
        // One bit per voxel in vertical runs of 64. Keep very large sparse worlds sparse.
        double words = (known.max.x - known.min.x + 1.0) * depth * layers;
        occupancy = indexed && words <= 1_048_576 ? new long[(int) words] : null;
    }

    public int version() {
        return version;
    }

    public long queries() {
        return queries;
    }

    long emptySweeps() {
        return emptySweeps;
    }

    int bottom() {
        return known.min.y;
    }

    private int index(int x, int y, int z) {
        return ((x - known.min.x) * depth + z - known.min.z) * layers + ((y - known.min.y) >> 6);
    }

    private boolean empty(int x0, int x1, int y0, int y1, int z0, int z1) {
        if (x0 < known.min.x || x1 > known.max.x || y0 < known.min.y || y1 > known.max.y
                || z0 < known.min.z || z1 > known.max.z) return false;
        int low = y0 - known.min.y, high = y1 - known.min.y;
        if ((low >> 6) != (high >> 6)) return false;
        long mask = (-1L << (low & 63)) & (-1L >>> (63 - (high & 63)));
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                if ((occupancy[index(x, y0, z)] & mask) != 0) return false;
            }
        }
        return true;
    }

    public void fill(int tick, Box box, Block block) {
        if (tick < version || !known.contains(box.min) || !known.contains(box.max)) {
            throw new IllegalArgumentException("out-of-order or out-of-bounds terrain update");
        }
        version = tick;
        for (int x = box.min.x; x <= box.max.x; x++) {
            for (int y = box.min.y; y <= box.max.y; y++) {
                for (int z = box.min.z; z <= box.max.z; z++) {
                    var cell = new Cell(x, y, z);
                    if (block.shape == Shape.AIR) blocks.remove(cell);
                    else blocks.put(cell, block);
                    if (occupancy != null) {
                        int word = index(x, y, z);
                        long bit = 1L << ((y - known.min.y) & 63);
                        if (block.shape == Shape.AIR) occupancy[word] &= ~bit;
                        else occupancy[word] |= bit;
                    }
                }
            }
        }
    }

    // A radial scan can extend beyond the coordinate range of a valid Cell.
    Block at(int x, int y, int z) {
        return known.contains(x, y, z) ? at(new Cell(x, y, z)) : Block.UNKNOWN;
    }

    private Block at(Cell cell) {
        if (!known.contains(cell)) return Block.UNKNOWN;
        return source == null ? blocks.getOrDefault(cell, Block.AIR) : source.apply(cell);
    }

    // A few ground trials revisit the same small neighborhood thousands of
    // times. The cache belongs to one synchronous decision, never a later tick.
    Terrain snapshot() {
        Cell[] keys = new Cell[32 * 32 * 32];
        Block[] values = new Block[keys.length];
        return new Terrain(known, c -> {
            int i = (c.x & 31) << 10 | (c.z & 31) << 5 | (c.y & 31);
            if (!c.equals(keys[i])) {
                keys[i] = c;
                values[i] = at(c);
            }
            return values[i];
        }, heights);
    }

    // Only the first surface under the requested column qualifies. A
    // fractional extension (e.g. a fence) can also enter the feet cell.
    public Scenario.Target resolve(Scenario.Target target) {
        if (target.drop() == 0) return target;
        var g = target.center();
        int x = floor(g.x()), z = floor(g.z());
        for (int y = floor(g.y()); y >= g.y() - target.drop() - 1; y--) {
            var block = at(x, y, z);
            if (block.shape == Shape.AIR) continue;
            if (!block.surface.equals(target.surface())) break;
            double top = y + block.height();
            if (block.shape == Shape.PARTIAL) {
                top = Double.NEGATIVE_INFINITY;
                for (var b : block.parts) {
                    if (x + b.x0 < g.x() + HALF_WIDTH && x + b.x1 > g.x() - HALF_WIDTH
                            && z + b.z0 < g.z() + HALF_WIDTH && z + b.z1 > g.z() - HALF_WIDTH)
                        top = Math.max(top, y + b.y1);
                }
                if (!Double.isFinite(top)) continue;
            }
            if (top < g.y() - target.drop() || top >= g.y() + 1) break;
            return new Scenario.Target(target.surface(), g.withY(top), target.radius(), target.tolerance());
        }
        return target;
    }

    // Open intervals exclude grazing a wall and standing on a zero-area edge.
    record Span(double start, double end) {
        static Span inside(double p, double d, double lo, double hi) {
            if (d > 0) return new Span((lo - p) / d, (hi - p) / d);
            if (d < 0) return new Span((hi - p) / d, (lo - p) / d);
            if (lo < p && p < hi) return new Span(Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY);
            return new Span(1, 0);
        }

        Span intersect(Span other) {
            return new Span(Math.max(start, other.start), Math.min(end, other.end));
        }

        boolean crossesTick() {
            return Math.max(0, start) < Math.min(1, end);
        }
    }

    /**
     * Sweep the feet point against blocks expanded by the player's dimensions.
     * A null surface allows free flight. An empty name accepts any solid support.
     */
    public Hit sweep(Vec p, Vec d, double height, String surface) {
        if (surface != null && d.y() != 0) throw new IllegalArgumentException("nonlevel support query");
        queries++;
        Vec q = p.add(d);
        int x0 = floor(Math.min(p.x(), q.x()) - HALF_WIDTH), x1 = floor(Math.max(p.x(), q.x()) + HALF_WIDTH);
        double bottom = Math.min(p.y(), q.y());
        int y0 = floor(bottom), y1 = floor(Math.max(p.y(), q.y()) + height);
        // Keep the reference scan conservative. Near a face, subtraction in the
        // time-of-contact test can round to equality even when p + d lands above it.
        if (occupancy == null || bottom == y0 || p.y() - y0 <= -d.y()) y0--;
        int z0 = floor(Math.min(p.z(), q.z()) - HALF_WIDTH), z1 = floor(Math.max(p.z(), q.z()) + HALF_WIDTH);
        Hit first = new Hit(Kind.CLEAR, 1, null, version);
        if (surface == null && occupancy != null && empty(x0, x1, y0, y1, z0, z1)) {
            emptySweeps++;
            return first;
        }
        var supports = surface == null ? null : new ArrayList<Span>();
        for (int x = x0; x <= x1; x++) {
            Span xs = Span.inside(p.x(), d.x(), x - HALF_WIDTH, x + 1 + HALF_WIDTH);
            if (!xs.crossesTick()) continue;
            for (int z = z0; z <= z1; z++) {
                Span footprint = xs.intersect(Span.inside(p.z(), d.z(), z - HALF_WIDTH, z + 1 + HALF_WIDTH));
                if (!footprint.crossesTick()) continue;
                for (int y = y0; y <= y1; y++) {
                    Cell cell = new Cell(x, y, z);
                    Block block = at(cell);
                    if (block.shape == Shape.AIR) continue;
                    // Keep the common full-cell path allocation free. An upper
                    // step and a lower tread may have different contact heights.
                    for (int i = 0; i < Math.max(1, block.parts.size()); i++) {
                        double base = y, top = y + block.height();
                        Span area = footprint;
                        if (block.shape == Shape.PARTIAL) {
                            var part = block.parts.get(i);
                            area = Span.inside(p.x(), d.x(), x + part.x0 - HALF_WIDTH, x + part.x1 + HALF_WIDTH)
                                    .intersect(Span.inside(p.z(), d.z(), z + part.z0 - HALF_WIDTH, z + part.z1 + HALF_WIDTH));
                            if (!area.crossesTick()) continue;
                            base = y + part.y0;
                            top = y + part.y1;
                        }
                        Kind kind = switch (block.shape) {
                            case DANGER -> Kind.DANGER;
                            case UNKNOWN -> Kind.UNKNOWN;
                            default -> Kind.BLOCKED;
                        };
                        double time;
                        if (d.y() == 0 && p.y() == top) {
                            if (kind == Kind.BLOCKED) {
                                if (supports != null && (surface.isEmpty() || surface.equals(block.surface))) {
                                    supports.add(area);
                                }
                                continue;
                            }
                            time = Math.max(0, area.start);
                        } else {
                            Span ys = Span.inside(p.y(), d.y(), base - height, top);
                            if (d.y() < 0 && 0 <= ys.start && ys.start <= 1
                                    && area.start < ys.start && ys.start < area.end) {
                                // Include an exact end-of-tick touchdown even without penetration.
                                time = Math.max(0, ys.start);
                                if (kind == Kind.BLOCKED) kind = Kind.TOUCH;
                            } else {
                                Span hit = ys.intersect(area);
                                if (!hit.crossesTick()) continue;
                                time = Math.max(0, hit.start);
                            }
                        }
                        if (time < first.fraction || (time == first.fraction && kind.compareTo(first.kind) < 0)) {
                            first = new Hit(kind, time, cell, version, top);
                        }
                    }
                }
            }
        }
        if (supports != null) {
            // Both endpoints can be supported while the middle crosses a gap.
            supports.sort(Comparator.comparingDouble(Span::start));
            double covered = 0;
            for (Span span : supports) {
                if (span.start >= covered) break;
                covered = Math.max(covered, span.end);
                if (covered > 1) return first;
            }
            if (covered < first.fraction || first.kind == Kind.CLEAR) {
                return new Hit(Kind.UNSUPPORTED, covered, null, version);
            }
        }
        return first;
    }

    // Keep the continuous sweep, but also reject clips along the client's axis
    // order. A descending player can leave a ledge diagonally yet touch it in
    // the vertical substep before any of the horizontal displacement occurs.
    Hit motion(Vec p, Vec d, double height, String surface) {
        long emptyBefore = emptySweeps;
        Hit line = sweep(p, d, height, surface);
        if (emptySweeps != emptyBefore || (line.kind != Kind.CLEAR && line.kind != Kind.TOUCH)
                || (d.x() == 0 && d.z() == 0)
                || (d.y() == 0 && (d.x() == 0 || d.z() == 0))) return line;
        if (d.y() != 0) {
            Hit vertical = sweep(p, new Vec(0, d.y(), 0), height, null);
            if (line.kind == Kind.TOUCH && vertical.kind == Kind.TOUCH
                    && line.top == vertical.top
                    && at(line.cell).surface().equals(at(vertical.cell).surface())) {
                p = p.withY(vertical.top);
                surface = at(line.cell).surface();
            } else if (line.kind == Kind.CLEAR && vertical.kind == Kind.CLEAR) {
                p = p.withY(p.y() + d.y());
            } else {
                return rejected(vertical.kind == Kind.CLEAR ? line : vertical);
            }
        }
        boolean xFirst = Math.abs(d.x()) >= Math.abs(d.z());
        Vec x = new Vec(d.x(), 0, 0), z = new Vec(0, 0, d.z());
        Vec a = xFirst ? x : z, b = xFirst ? z : x;
        Hit one = sweep(p, a, height, surface);
        if (one.kind != Kind.CLEAR) return rejected(one);
        if (b.x() != 0 || b.z() != 0) {
            Hit two = sweep(p.add(a), b, height, surface);
            if (two.kind != Kind.CLEAR) return rejected(two);
        }
        return line;
    }

    private Hit rejected(Hit hit) {
        // A substep fraction is not a fraction along the original displacement.
        return new Hit(hit.kind == Kind.TOUCH ? Kind.BLOCKED : hit.kind, 0, hit.cell, version);
    }

    private static int floor(double value) {
        if (Math.abs(value) > 32_000_000) throw new IllegalArgumentException("coordinate out of bounds");
        return (int) Math.floor(value);
    }
}
