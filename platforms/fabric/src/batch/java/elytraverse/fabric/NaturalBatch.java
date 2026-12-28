package elytraverse.fabric;

import elytraverse.client.Place;

import com.google.gson.Gson;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.Fireworks;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.*;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/** Real client and server clocks. Server-only sampling never supplies terrain to the pilot. */
public final class NaturalBatch implements ClientModInitializer {
    private static final Gson JSON = new Gson();
    private final long seed = Long.getLong("elytraverse.batch");
    private final int first = Integer.getInteger("elytraverse.first");
    private final int count = Integer.getInteger("elytraverse.count");
    private final Integer stall = Integer.getInteger("elytraverse.stall");
    private final boolean sitesOnly = Boolean.getBoolean("elytraverse.sitesOnly");
    private boolean stalled;
    private final int unbreaking = Integer.getInteger("elytraverse.unbreaking", 0);
    private final int[] wings = Arrays.stream(System.getProperty("elytraverse.wings", "432").split(","))
            .mapToInt(Integer::parseInt).toArray();
    private final Path root = FabricLoader.getInstance().getGameDir();
    private int index, age, ended;
    private boolean creating, submitted;
    private CompletableFuture<Pair> setup;
    private Pair pair;

    // Independently addressable samples: skipping a wet column or replaying an index
    // cannot shift the next heading, tier, or origin.
    private record Trial(
            int id,
            int dx,
            int dz,
            int angle,
            int distance,
            int tier,
            boolean ground,
            boolean goalGround) {
        static Trial draw(long seed, int id) {
            var r = new SplittableRandom(seed + 0x9E3779B97F4A7C15L * id).split();
            return new Trial(
                    id,
                    r.nextInt(-320, 321),
                    r.nextInt(-320, 321),
                    r.nextInt(360),
                    Integer.getInteger("elytraverse.distance", switch (id % 3) {
                        case 0 -> 64;
                        case 1 -> 192;
                        default -> 480;
                    }),
                    Integer.getInteger("elytraverse.level", 1 + (id / 3) % 3),
                    id % 2 == 0,
                    r.nextBoolean());
        }
    }

    private record Site(int x, int y, int z, String floor, String feet, String head, String above) {
        static Site sample(ServerLevel w, int x, int z, boolean ground) {
            var type =
                    ground
                            ? Heightmap.Types.MOTION_BLOCKING_NO_LEAVES
                            : Heightmap.Types.MOTION_BLOCKING;
            for (int r = 0; r <= 16; r++)
                for (int i = -r; i <= r; i++)
                    for (int j = -r; j <= r; j++) {
                        if (Math.max(Math.abs(i), Math.abs(j)) != r) continue;
                        int a = x + i, b = z + j;
                        w.getChunk(a >> 4, b >> 4);
                        int y = w.getHeight(type, a, b);
                        var p = new BlockPos(a, y, b);
                        var block = w.getBlockState(p.below());
                        if (!block.getFluidState().isEmpty()
                                || !block.isCollisionShapeFullBlock(w, p.below())) continue;
                        if (!space(w, p) || !space(w, p.above())) continue;
                        return new Site(
                                a,
                                y,
                                b,
                                block.toString(),
                                w.getBlockState(p).toString(),
                                w.getBlockState(p.above()).toString(),
                                w.getBlockState(p.above(2)).toString());
                    }
            return null;
        }

        private static boolean space(ServerLevel w, BlockPos p) {
            var s = w.getBlockState(p);
            return s.getFluidState().isEmpty() && s.getCollisionShape(w, p).isEmpty();
        }
    }

    private record Pair(Site start, Site goal) {}

    private Trial trial;

    @Override
    public void onInitializeClient() {
        if (!root.toAbsolutePath().normalize().getParent().endsWith("trials")
                || Files.exists(root.resolve("saves/Batch")))
            throw new IllegalStateException("Unexpected batch directory");
        Settings.INSTANCE.diagnostics = true;
        Settings.INSTANCE.batch = true;
        if (unbreaking < 0 || unbreaking > 3) throw new IllegalArgumentException("Unbreaking level");
        if (wings.length > 28 || Arrays.stream(wings).anyMatch(n -> n < 2 || n > 432))
            throw new IllegalArgumentException("Invalid wing stock");
        for (int n = first; n < first + count; n++)
            write(Map.of("seed", seed, "trial", Trial.draw(seed, n), "wings", wings, "unbreaking", unbreaking));
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void write(Object event) {
        try {
            Files.writeString(
                    root.resolve("batch.jsonl"),
                    JSON.toJson(event) + "\n",
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Pair prepare(ServerLevel w, Trial t) {
        if (w.getSeed() != seed) throw new IllegalStateException("Wrong world");
        var p = w.getServer().getPlayerList().getPlayers().getFirst();
        var center = BatchWorld.center(w);
        var start = Site.sample(w, center.getX() + t.dx, center.getZ() + t.dz, t.ground);
        if (start == null) return new Pair(null, null);
        double a = Math.toRadians(t.angle);
        var goal =
                Site.sample(
                        w,
                        start.x + (int) Math.round(Math.sin(a) * t.distance),
                        start.z + (int) Math.round(Math.cos(a) * t.distance),
                        t.goalGround);
        if (!sitesOnly && goal != null) {
            // An interrupted sample may still have a rocket attached at the reset.
            for (var entity : w.getAllEntities())
                if (entity instanceof FireworkRocketEntity rocket && rocket.getOwner() == p)
                    rocket.discard();
            p.stopFallFlying();
            p.setDeltaMovement(0, 0, 0);
            p.resetFallDistance();
            p.teleportTo(start.x + .5, start.y, start.z + .5);
            p.setHealth(p.getMaxHealth());
            for (int i = 0; i < wings.length; i++) {
                var pair = new ItemStack(Items.ELYTRA);
                pair.setDamageValue(pair.getMaxDamage() - wings[i]);
                if (unbreaking > 0)
                    pair.enchant(w.registryAccess().lookup(Registries.ENCHANTMENT).orElseThrow()
                            .get(Enchantments.UNBREAKING).orElseThrow(), unbreaking);
                if (i == 0) p.setItemSlot(EquipmentSlot.CHEST, pair);
                else p.getInventory().setItem(8 + i, pair);
            }
            var stack = new ItemStack(Items.FIREWORK_ROCKET, 32);
            stack.set(DataComponents.FIREWORKS, new Fireworks(t.tier, List.of()));
            p.setItemSlot(EquipmentSlot.MAINHAND, stack);
        }
        return new Pair(start, goal);
    }

    private void finish(Minecraft mc, String result) {
        String name = submitted ? Elytraverse.lastDirectory.getFileName().toString() : "";
        write(
                Map.of(
                        "id",
                        trial.id,
                        "result",
                        result,
                        "run",
                        name,
                        "paused",
                        mc.isPaused() && mc.getSingleplayerServer().isPaused()));
        System.out.println("BATCH RESULT " + trial.id + " " + result + " " + name);
        if (mc.isPaused()) Game.open(mc, null);
        if (++index == count) {
            write(Map.of("done", count));
            mc.stop();
        }
        setup = null;
        pair = null;
        submitted = false;
        ended = 0;
        age = 0;
    }

    private void tick(Minecraft mc) {
        if (index == count) return;
        if (++age > (submitted ? Survey.MAX_TICKS + 300 : 1800))
            throw new IllegalStateException(
                    "Batch stalled at " + (first + index) + " screen=" + Game.screen(mc));
        if (!creating) {
            if (!(Game.screen(mc) instanceof TitleScreen title) || Game.overlay(mc)) return;
            creating = true;
            var settings = BatchWorld.settings();
            mc.createWorldOpenFlows()
                    .createFreshLevel(
                            "Batch",
                            settings,
                            new WorldOptions(seed, true, false),
                            WorldPresets::createNormalWorldDimensions,
                            title);
            return;
        }
        if (mc.player == null || mc.level == null || mc.getSingleplayerServer() == null) return;
        if (submitted) {
            // Reproduce a slow preflight on the client clock only. The integrated
            // server still handles deployment and rocket use at its normal pace.
            if (stall != null && !stalled && Elytraverse.ready() && !Elytraverse.active.flying()) {
                stalled = true;
                java.util.concurrent.locks.LockSupport.parkNanos(stall * 1_000_000L);
            }
            if (Elytraverse.lastResult == null) return;
            if (++ended < 6) return;
            if (!mc.player.onGround()
                    && !(mc.isPaused() && mc.getSingleplayerServer().isPaused())) {
                if (ended > 40) throw new IllegalStateException("Airborne handover did not pause");
                return;
            }
            finish(mc, Elytraverse.lastResult);
            return;
        }
        if (Game.screen(mc) != null || Game.overlay(mc) || mc.isPaused()) return;
        if (setup == null) {
            // Reset both peers before the teleport so client momentum cannot carry over.
            mc.player.stopFallFlying();
            mc.player.setDeltaMovement(0, 0, 0);
            mc.player.resetFallDistance();
            var server = mc.getSingleplayerServer();
            trial = Trial.draw(seed, first + index);
            var sample = trial;
            setup = server.submit(() -> prepare(server.overworld(), sample));
            return;
        }
        if (pair == null) {
            if (!setup.isDone()) return;
            pair = setup.join();
            write(Map.of("id", trial.id, "sites", pair));
            if (pair.goal == null) {
                finish(mc, pair.start == null ? "NO_START" : "NO_GOAL");
                return;
            }
            if (sitesOnly) {
                finish(mc, "SAMPLED");
                return;
            }
            age = 0;
        }
        if (age < 45) return;
        var s = pair.start;
        var p = mc.player;
        if (!p.onGround()
                || p.isFallFlying()
                || p.distanceToSqr(s.x + .5, s.y, s.z + .5) > 1e-6
                || Controls.level(p) != trial.tier
                || p.getMainHandItem().getCount() != 32
                || Controls.wings(p) != wings[0]) {
            if (age > 180) finish(mc, "SETUP_FAILED");
            return;
        }
        var g = pair.goal;
        if (!Elytraverse.local(mc) || Elytraverse.active != null)
            throw new IllegalStateException("Session not ready");
        Integer floor = Integer.getInteger("elytraverse.floor");
        if (floor != null) {
            if (floor < Settings.MIN_FLOOR || floor > Settings.MAX_FLOOR)
                throw new IllegalArgumentException("Invalid cruise floor");
            Settings.INSTANCE.endurance = true;
            Settings.INSTANCE.cycleFloor = floor;
        }
        if (stall != null) Settings.INSTANCE.delay = 0;
        stalled = false;
        Elytraverse.depart(mc, new Place("Batch " + trial.id, g.x, g.y, g.z, 0, null));
        submitted = true;
        age = 0;
    }
}
