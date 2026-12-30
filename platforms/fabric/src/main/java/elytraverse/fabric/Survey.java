package elytraverse.fabric;

import elytraverse.client.WallHint.Material;
import elytraverse.core.Endurance;
import elytraverse.core.Scenario;
import elytraverse.core.Terrain;

import static elytraverse.core.Terrain.*;

import static java.lang.Math.*;

import elytraverse.core.Scenario.*;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.ChainBlock;
import net.minecraft.world.level.block.BaseTorchBlock;
import net.minecraft.core.Direction.Axis;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.*;

/** Read only loaded chunks, in client-thread slices. No Level or BlockState reaches the worker. */
final class Survey implements elytraverse.client.Preflight.View {
    // Bound the synchronous estimate and the size of a single flight recording.
    static final int MAX_TICKS = 32000;
    static final Block SOLID = new Block(Shape.SOLID, "");
    static final Block PAD = new Block(Shape.SOLID, "pad");
    static final Block HAZARD = new Block(Shape.DANGER, "");
    final ClientLevel level;
    final Box bounds;
    final Start start;
    final Target target;
    final Gear gear;
    final int count;
    final boolean live;
    final Integer cycleFloor;
    final int wearBonus;
    final List<Edit> ranges = new ArrayList<>();
    private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
    private int x, z;
    int cells, slices;
    long nanos, peak;
    private int edits;

    static boolean allowsEndurance(ClientLevel level, double feet, Target target) {
        if (level.dimension() == Level.OVERWORLD || level.dimension() == Level.END) return true;
        return level.dimension() == Level.NETHER && feet >= Settings.NETHER_ROOF_Y
                && target.center().y() >= Settings.NETHER_ROOF_Y;
    }

    Survey(ClientLevel level, Start start, Target target, Gear gear, int count, boolean live) {
        this(level, start, target, gear, count, live, null, 0);
    }

    Survey(ClientLevel level, Start start, Target target, Gear gear, int count, boolean live,
            Integer floor, int wearBonus) {
        this.wearBonus = wearBonus;
        this.live = live;
        this.level = level;
        this.start = start;
        this.gear = gear;
        this.count = count;
        var p = start.position();
        var g = target.center();
        // Re-evaluate the measured endpoints on redirects and airborne takeovers.
        cycleFloor = live && floor != null && allowsEndurance(level, p.y(), target)
                && Endurance.useful(start, target, floor) ? floor : null;
        boolean roof = cycleFloor != null && level.dimension() == Level.NETHER;
        // An integer place normally accepts a surface up to one block lower.
        // Never resolve a roof destination into a hole through the bedrock.
        this.target = roof && g.y() == Settings.NETHER_ROOF_Y && target.drop() > 0
                ? new Target(target.surface(), g, target.radius(), target.tolerance()) : target;
        if (live) {
            if (!level.getWorldBorder().isWithinBounds((int) floor(g.x()), (int) floor(g.z())))
                throw new IllegalArgumentException("WORLD_BORDER");
            // The build limit constrains blocks, not a climb that starts just below it.
            // Every high-altitude sample still goes through the loaded-chunk check in read().
            int top = max(GameData.top(level), (int) ceil(p.y()));
            if (cycleFloor != null) top = max(top, cycleFloor);
            int bottom = roof ? Settings.NETHER_ROOF_Y - 1 : GameData.bottom(level);
            bounds =
                    new Box(
                            new Cell(-30000000, bottom, -30000000),
                            new Cell(30000000, top + 256, 30000000));
            return;
        }
        int pad = 16;
        var lo =
                new Cell(
                        (int) floor(min(p.x(), g.x())) - pad,
                        max(GameData.bottom(level), (int) floor(min(p.y(), g.y())) - 6),
                        (int) floor(min(p.z(), g.z())) - pad);
        var hi =
                new Cell(
                        (int) floor(max(p.x(), g.x())) + pad,
                        min(GameData.top(level), (int) ceil(max(p.y(), g.y())) + 88),
                        (int) floor(max(p.z(), g.z())) + pad);
        bounds = new Box(lo, hi);
        if (bounds.volume() > 6_000_000 || target.distance(p) > 320)
            throw new IllegalArgumentException("AREA_LIMIT");
        if (!level.getWorldBorder().isWithinBounds(lo.x(), lo.z())
                || !level.getWorldBorder().isWithinBounds(hi.x() + 1, hi.z() + 1))
            throw new IllegalArgumentException("WORLD_BORDER");
        x = lo.x();
        z = lo.z();
    }

    boolean intersects(ChunkPos pos) {
        return pos.getMaxBlockX() >= bounds.min().x()
                && pos.getMinBlockX() <= bounds.max().x()
                && pos.getMaxBlockZ() >= bounds.min().z()
                && pos.getMinBlockZ() <= bounds.max().z();
    }

    // The block below the first captured cell may protrude into the snapshot.
    boolean intersects(BlockPos pos) {
        int y = pos.getY();
        if (y == bounds.min().y() - 1 && y >= GameData.bottom(level)) y++;
        return bounds.contains(new Cell(pos.getX(), y, pos.getZ()));
    }

    private boolean pad(int x, int y, int z) {
        var g = target.center();
        return y <= floor(g.y()) && y >= ceil(g.y()) - target.drop() - 1
                && abs(x + .5 - g.x()) <= target.radius() + 1
                && abs(z + .5 - g.z()) <= target.radius() + 1;
    }

    // Only model static shapes whose movement effects match the flight model.
    // Use the actual state (connections, stair corners, halves, snow layers).
    private static boolean ordinaryShape(net.minecraft.world.level.block.Block block) {
        return block instanceof SlabBlock || block instanceof StairBlock
                || block instanceof CrossCollisionBlock || block instanceof WallBlock
                || block instanceof FenceGateBlock || block instanceof CarpetBlock
                || block instanceof SnowLayerBlock || block == Blocks.DIRT_PATH
                || block == Blocks.FARMLAND || block instanceof ChainBlock;
    }

    private Block part(BlockState state, boolean upper) {
        var shape = state.getCollisionShape(level, cursor);
        if (shape.isEmpty()) return Block.AIR;
        int offset = upper ? 1 : 0;
        if (shape.min(Axis.X) < 0 || shape.max(Axis.X) > 1
                || shape.min(Axis.Z) < 0 || shape.max(Axis.Z) > 1
                || shape.min(Axis.Y) < 0 || shape.max(Axis.Y) > 2) return HAZARD;
        var parts = new ArrayList<Part>();
        for (var box : shape.toAabbs()) {
            double lo = max(0, box.minY - offset), hi = min(1, box.maxY - offset);
            if (lo < hi) parts.add(new Part(box.minX, lo, box.minZ, box.maxX, hi, box.maxZ));
        }
        if (parts.isEmpty()) return Block.AIR;
        boolean goal = pad(cursor.getX(), cursor.getY() + offset, cursor.getZ());
        return new Block(Shape.PARTIAL, goal ? "pad" : "", parts);
    }

    Block classify(BlockState state) {
        if (state.isAir()) return Block.AIR;
        if (!state.getFluidState().isEmpty()
                || state.is(Blocks.WITHER_ROSE)
                || state.is(Blocks.SWEET_BERRY_BUSH)
                || state.is(Blocks.MAGMA_BLOCK)
                || state.is(Blocks.SLIME_BLOCK)
                || state.is(Blocks.HONEY_BLOCK)
                || !live && state.is(Blocks.SOUL_SAND)) return HAZARD;
        if ((GameData.plant(state) || state.getBlock() instanceof BaseTorchBlock)
                && state.getCollisionShape(level, cursor).isEmpty()) return Block.AIR;
        float friction = state.getBlock().getFriction();
        if (friction != .6f && (!live || friction < .6f)) return HAZARD;
        if (state.isCollisionShapeFullBlock(level, cursor))
            return pad(cursor.getX(), cursor.getY(), cursor.getZ()) ? PAD : SOLID;
        return ordinaryShape(state.getBlock()) || state.is(Blocks.SOUL_SAND) ? part(state, false) : HAZARD;
    }

    Block above(BlockState state) {
        if (state.isAir() || state.isCollisionShapeFullBlock(level, cursor)) return Block.AIR;
        var shape = state.getCollisionShape(level, cursor);
        if (shape.isEmpty() || shape.max(Axis.Y) <= 1) return Block.AIR;
        return ordinaryShape(state.getBlock()) && state.getFluidState().isEmpty() ? part(state, true) : HAZARD;
    }

    private static Block combine(Block lower, Block here) {
        if (lower == Block.AIR) return here;
        if (here == Block.AIR) return lower;
        // Never hide a liquid, effect or another shape behind a protrusion.
        return HAZARD;
    }

    // Use only the snapshot already supplied by the server. ChunkAccess.getHeight
    // would build a missing heightmap synchronously and returns the occupied Y.
    @Override
    public java.util.function.IntBinaryOperator heights(Map<Column, Integer> observed) {
        if (cycleFloor != null || level.dimensionType().hasCeiling()) return null;
        return (x, z) -> observed.computeIfAbsent(new Column(x, z), this::surface);
    }

    @Override
    public int surface(Column c) {
        if (!level.getWorldBorder().isWithinBounds(c.x(), c.z())) return UNKNOWN_HEIGHT;
        var chunk = level.getChunkSource().getChunk(c.x() >> 4, c.z() >> 4, ChunkStatus.FULL, false);
        var type = Heightmap.Types.MOTION_BLOCKING;
        if (chunk == null || !chunk.hasPrimedHeightmap(type)) return UNKNOWN_HEIGHT;
        return chunk.getHeight(type, c.x(), c.z()) + 1;
    }

    Material material(Cell c) {
        if (!level.getWorldBorder().isWithinBounds(c.x(), c.z())
                || c.y() < GameData.bottom(level) || c.y() > GameData.top(level)) return Material.OTHER;
        var chunk = level.getChunkSource().getChunk(c.x() >> 4, c.z() >> 4, ChunkStatus.FULL, false);
        if (chunk == null) return Material.OTHER;
        cursor.set(c.x(), c.y(), c.z());
        var state = chunk.getBlockState(cursor);
        if (!state.getFluidState().isEmpty()) return Material.OTHER;
        if (state.isAir()) return Material.AIR;
        if (state.is(Blocks.NETHERRACK) || state.is(Blocks.BASALT) || state.is(Blocks.BLACKSTONE)
                || state.is(Blocks.STONE) || state.is(Blocks.DEEPSLATE) || state.is(Blocks.TUFF)
                || state.is(Blocks.ANDESITE) || state.is(Blocks.GRANITE) || state.is(Blocks.DIORITE))
            return Material.ROCK;
        return Material.OTHER;
    }

    @Override
    public Block read(Cell c) {
        if (!level.getWorldBorder().isWithinBounds(c.x(), c.z())) return HAZARD;
        var chunk =
                level.getChunkSource().getChunk(c.x() >> 4, c.z() >> 4, ChunkStatus.FULL, false);
        if (chunk == null) return Block.UNKNOWN;
        // The first cell above build height can still contain the top of
        // a fence. Never skip the border and FULL chunk checks, even higher up.
        if (c.y() > GameData.top(level) + 1) return Block.AIR;
        cursor.set(c.x(), c.y() - 1, c.z());
        var lower = above(chunk.getBlockState(cursor));
        cursor.set(c.x(), c.y(), c.z());
        return combine(lower, classify(chunk.getBlockState(cursor)));
    }

    private void add(int from, int to, Block b) {
        if (from > to || b == Block.AIR) return;
        edits += to - from + 1;
        if (edits > 1_000_000) throw new IllegalArgumentException("OCCUPANCY_LIMIT");
        ranges.add(new Edit(new Box(new Cell(x, from, z), new Cell(x, to, z)), b));
    }

    private void column() {
        var chunk = level.getChunkSource().getChunk(x >> 4, z >> 4, ChunkStatus.FULL, false);
        if (chunk == null)
            throw new IllegalArgumentException("UNLOADED_CHUNK " + (x >> 4) + " " + (z >> 4));
        int bottom = bounds.min().y(), top = bounds.max().y(), from = bottom;
        var prev = Block.AIR;
        cursor.set(x, bottom - 1, z);
        Block lower = bottom == GameData.bottom(level) ? Block.AIR : above(chunk.getBlockState(cursor));
        for (int y = bottom; y <= top; y++) {
            cursor.set(x, y, z);
            BlockState state = chunk.getBlockState(cursor);
            var b = combine(lower, classify(state));
            lower = above(state);
            if (!b.equals(prev)) {
                add(from, y - 1, prev);
                from = y;
                prev = b;
            }
        }
        add(from, top, prev);
        cells += top - bottom + 1;
    }

    boolean scan() {
        long began = System.nanoTime();
        int columns = 0;
        try {
            while (x <= bounds.max().x()) {
                column();
                if (++z > bounds.max().z()) {
                    x++;
                    z = bounds.min().z();
                }
                if (++columns % 16 == 0 && System.nanoTime() - began >= 2_000_000) break;
            }
            return x > bounds.max().x();
        } finally {
            long cost = System.nanoTime() - began;
            nanos += cost;
            peak = max(peak, cost);
            slices++;
        }
    }

    Scenario freeze() {
        return freeze(MAX_TICKS);
    }

    Scenario freeze(int remainingTicks) {
        return new Scenario(
                bounds,
                start,
                gear,
                live ? target : new Terrain(bounds, this::read).resolve(target),
                new Limits(
                        live ? min(remainingTicks, (gear.durability() - 3 + wearBonus) * 20) : 550,
                        count,
                        .35,
                        .2),
                2,
                List.of(),
                Map.of(0, List.copyOf(ranges)),
                Set.of(),
                Map.of(),
                Set.of());
    }
}
