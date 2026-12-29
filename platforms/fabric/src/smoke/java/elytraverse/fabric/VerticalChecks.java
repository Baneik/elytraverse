package elytraverse.fabric;

import elytraverse.client.Place;
import elytraverse.core.CruiseAudit;
import elytraverse.core.Replay;
import elytraverse.core.Scenario;
import elytraverse.core.Vec;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static elytraverse.fabric.Elytraverse.*;
import static java.lang.Math.*;

/** The server builds each obstacle. Navigation only receives the destination. */
enum VerticalChecks {
    SHORT(192, 190, 4, 202, 1),
    MINE(384, 96, 64, 64, 6),
    NETHER(0, 48, 0, 76, 6);

    private final int x, start, distance, goal, stock;

    VerticalChecks(int x, int start, int distance, int goal, int stock) {
        this.x = x;
        this.start = start;
        this.distance = distance;
        this.goal = goal;
        this.stock = stock;
    }

    private void build(Level level) {
        var pos = new BlockPos.MutableBlockPos();
        var stone = Blocks.STONE.defaultBlockState();
        if (this == SHORT) {
            for (int i = -1; i <= 1; i++)
                for (int z = -1; z <= 1; z++) {
                    level.setBlock(pos.set(x + i, start - 1, z - distance), stone, 2);
                    level.setBlock(pos.set(x + i, goal - 1, z), stone, 2);
                }
        } else if (this == MINE) {
            // Two overlapping floors with an inclined passage running diagonally through the rock.
            for (int i = -32; i <= 60; i++)
                for (int z = -90; z <= 32; z++) {
                    level.setBlock(pos.set(x + i, goal - 1, z), stone, 2);
                    int floor = goal + (int) floor(.8 * i);
                    for (int y = 79; y < start; y++) {
                        if (i >= 2 && abs(z + .5 * i) <= 10 && y >= floor && y < floor + 14) continue;
                        level.setBlock(pos.set(x + i, y, z), stone, 2);
                    }
                }
        } else {
            for (int i = -28; i <= 52; i++)
                for (int z = -32; z <= 32; z++)
                    for (int y = 30; y <= 100; y++) {
                        boolean solid = abs(i - 12) == 40 || abs(z) == 32 || y == 30 || y == 100
                                || y == start - 1 && abs(i) <= 3 && abs(z) <= 3
                                || y >= 66 && y < goal && (abs(i - 32) > 8 || abs(z - 8) > 8);
                        var block = solid ? Blocks.STONE : y == 31 ? Blocks.LAVA : Blocks.AIR;
                        level.setBlock(pos.set(i, y, z), block.defaultBlockState(), 2);
                    }
        }
    }

    static void run(ClientGameTestContext ctx, TestSingleplayerContext world) {
        for (var trial : values()) trial.fly(ctx, world);
    }

    private void fly(ClientGameTestContext ctx, TestSingleplayerContext world) {
        var dimension = this == NETHER ? Level.NETHER : Level.OVERWORLD;
        world.getServer().runOnServer(server -> {
            var level = server.getLevel(dimension);
            build(level);
            var player = server.getPlayerList().getPlayers().getFirst();
            player.setGameMode(GameType.SURVIVAL);
            player.teleportTo(level, x + .5, start, .5 - distance, Set.of(), 0, 0, false);
            player.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
            player.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.FIREWORK_ROCKET, stock));
        });
        world.getConnection().waitForClientboundPackets();
        ctx.waitFor(mc -> mc.level != null && mc.level.dimension() == dimension && mc.player != null
                && Game.screen(mc) == null && mc.player.onGround()
                && mc.player.distanceToSqr(x + .5, start, .5 - distance) < .001
                && mc.level.getBlockState(new BlockPos(x, goal - 1, 0)).is(Blocks.STONE)
                && (this != NETHER || mc.level.getBlockState(new BlockPos(0, 31, 0)).is(Blocks.LAVA)), 600);
        ctx.waitTicks(20);
        ctx.runOnClient(mc -> {
            int cap = Settings.INSTANCE.cap;
            try {
                Settings.INSTANCE.cap = stock;
                depart(mc, new Place(name(), x, goal, 0, 0, null));
                if (active == null) throw new AssertionError(this + " departure " + lastResult);
            } finally {
                Settings.INSTANCE.cap = cap;
            }
        });
        ctx.waitFor(mc -> lastResult != null, 600);
        var file = ctx.computeOnClient(mc -> {
            if (!"SUCCESS".equals(lastResult) || !mc.player.onGround() || mc.player.isFallFlying()
                    || mc.player.distanceToSqr(x + .5, goal, .5) > .36)
                throw new AssertionError(this + " landing " + lastResult + " " + Controls.position(mc.player));
            return lastDirectory.resolve("selected.flight");
        });
        ctx.waitFor(mc -> Files.exists(file), 80);
        try {
            var recording = Files.readString(file);
            var end = CruiseAudit.check(recording, 1);
            var frames = new ArrayList<Replay.Frame>();
            if (end.result() != Replay.Result.SUCCESS || end.stable() < 20 || end.requested() < 1
                    || end.requested() > min(stock, 2)
                    || ctx.computeOnClient(mc -> mc.player.getMainHandItem().getCount()) != stock - end.requested()
                    || Replay.run(Scenario.parse(recording), frames::add).result() != Replay.Result.SUCCESS)
                throw new AssertionError(this + " replay " + end);
            checkPath(frames);
            System.out.println("VERTICAL VERIFIED " + this + " ticks=" + end.tick() + " rockets=" + end.requested());
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private boolean nearColumn(Vec p) {
        return hypot(p.x() - x - .5, p.z() - .5) < 8;
    }

    private void checkPath(List<Replay.Frame> frames) {
        if (frames.stream().noneMatch(Replay.Frame::thrust)) throw new AssertionError("no thrust");
        // Inside a passage a hard turn may be necessary. In the final room allow
        // braking and a correction, but not repeated reversals on successive impulses.
        int previous = -1, streak = 0;
        for (int i = 1; i + 1 < frames.size(); i++) {
            var f = frames.get(i);
            if (!f.thrust()) continue;
            var p = f.position();
            if (this != SHORT && (!nearColumn(p) || (this == MINE ? p.y() >= 77 : p.y() < goal))) continue;
            Vec a = p.add(frames.get(i - 1).position().scale(-1));
            Vec b = frames.get(i + 1).position().add(p.scale(-1));
            if (a.horizontal() <= .1 || b.horizontal() <= .1 || a.x() * b.x() + a.z() * b.z() >= 0) continue;
            streak = previous + 1 == i ? streak + 1 : 1;
            previous = i;
            if (this == SHORT || streak >= 3) throw new AssertionError(this + " powered reversal " + f);
        }
        if (this == SHORT) return;
        if (this == NETHER && frames.stream().anyMatch(f -> f.position().y() < 32))
            throw new AssertionError("entered lava");
        // Only count circling on the wrong floor. Braking above the pad is expected.
        long circling = frames.stream().map(Replay.Frame::position)
                .filter(p -> this == MINE ? p.y() >= start : p.y() < 66)
                .filter(this::nearColumn).count();
        if (circling > 36) throw new AssertionError(this + " circling " + circling);
        var crossing = frames.stream().filter(f -> this == MINE ? f.position().y() < 88 : f.position().y() > 70)
                .findFirst().orElseThrow();
        var p = crossing.position();
        if (this == MINE
                ? p.x() < x + 12 || abs(p.z() + .5 * (p.x() - x)) > 11
                : p.x() < 24 || p.x() > 41 || p.z() < 0 || p.z() > 17)
            throw new AssertionError(this + " missed opening " + crossing);
    }
}
