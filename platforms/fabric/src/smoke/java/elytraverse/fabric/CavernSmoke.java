package elytraverse.fabric;

import elytraverse.client.Place;
import elytraverse.client.RouteCache;
import elytraverse.core.CavernStudy;
import elytraverse.core.CruiseAudit;
import elytraverse.core.Physics;
import elytraverse.core.Replay;
import elytraverse.core.Scenario;
import elytraverse.core.Terrain;
import elytraverse.core.Vec;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.Fireworks;
import net.minecraft.world.level.*;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Unmodified cave terrain. The test snapshot is not supplied to the live pilot. */
final class CavernSmoke {
    private static final boolean OVERWORLD = Boolean.getBoolean("elytraverse.overworldCaves");
    private static final ResourceKey<Level> DIMENSION = OVERWORLD ? Level.OVERWORLD : Level.NETHER;
    // CavernStudy samples a fixed 128-block window starting at zero.
    private static final int BASE_Y = OVERWORLD ? -64 : 0;

    static void run(ClientGameTestContext ctx, String seed) {
        try (var world = ctx.worldBuilder().setUseConsistentSettings(false)
                .adjustSettings(s -> s.setSeed(seed)).create()) {
            world.getConnection().waitForChunksDownload();
            ctx.runOnClient(mc -> {
                mc.options.renderDistance().set(12);
                mc.options.broadcastOptions();
            });
            world.getServer().runOnServer(s -> {
                s.setDifficulty(net.minecraft.world.Difficulty.PEACEFUL, true);
                var p = s.getPlayerList().getPlayers().getFirst();
                p.setGameMode(GameType.SPECTATOR);
                p.teleportTo(s.getLevel(DIMENSION), .5, BASE_Y + 64, .5, Set.of(), 0, 0, false);
            });
            int sight = Integer.getInteger("elytraverse.sight");
            if (System.getProperty("elytraverse.feet") != null) {
                var f = System.getProperty("elytraverse.feet").split(",");
                var a = new Vec(Double.parseDouble(f[0]), Double.parseDouble(f[1]), Double.parseDouble(f[2]));
                var b = point("goal");
                ctx.runOnClient(mc -> {
                    mc.options.renderDistance().set(sight);
                    mc.options.broadcastOptions();
                });
                world.getServer().runOnServer(s -> s.getPlayerList().getPlayers().getFirst()
                        .teleportTo(a.x(), a.y(), a.z()));
                ctx.waitTicks(Integer.getInteger("elytraverse.settle", 120));
                int count = Math.max(1, Integer.getInteger("elytraverse.count"));
                for (int i = 0; i < count; i++)
                    fly(ctx, world, new CavernStudy.Pair(a, b), i, seed);
                return;
            }
            var study = capture(ctx, 0);
            var file = Path.of((OVERWORLD ? "caves-overworld-" : "caverns-") + seed + ".gz");
            study.save(file);
            System.out.println("CAVERN SNAPSHOT " + file + " " + Files.size(file));
            int offset = Integer.getInteger("elytraverse.distance", 0);
            CavernStudy far = null;
            if (offset != 0) {
                if (offset < 256 || offset > 2048 || offset % 16 != 0)
                    throw new IllegalArgumentException("distance must be a chunk multiple in [256,2048]");
                world.getServer().runOnServer(s -> s.getPlayerList().getPlayers().getFirst()
                        .teleportTo(offset + .5, BASE_Y + 64, .5));
                far = capture(ctx, offset);
            }
            if (sight != 12) {
                ctx.runOnClient(mc -> {
                    mc.options.renderDistance().set(sight);
                    mc.options.broadcastOptions();
                });
                ctx.waitTicks(50);
            }
            int first = Integer.getInteger("elytraverse.first");
            int count = Integer.getInteger("elytraverse.count");
            for (int i = first; i < first + count; i++) {
                CavernStudy.Pair pair;
                if (System.getProperty("elytraverse.origin") == null) {
                    var near = study.pair(i);
                    var goal = far == null ? near.goal() : far.pair(i).goal();
                    pair = new CavernStudy.Pair(near.start().add(new Vec(0, BASE_Y, 0)),
                            goal.add(new Vec(offset, BASE_Y, 0)));
                } else pair = new CavernStudy.Pair(point("origin"), point("goal"));
                fly(ctx, world, pair, i, seed);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Vec point(String name) {
        var parts = System.getProperty("elytraverse." + name).split(",");
        return new Vec(Integer.parseInt(parts[0]) + .5, Integer.parseInt(parts[1]),
                Integer.parseInt(parts[2]) + .5);
    }

    private static CavernStudy capture(ClientGameTestContext ctx, int offset) {
        ctx.waitFor(mc -> {
            if (mc.level == null || mc.level.dimension() != DIMENSION) return false;
            for (int i = -8; i < 8; i++)
                for (int j = -8; j < 8; j++)
                    if (mc.level.getChunkSource().getChunk(i + offset / 16, j, ChunkStatus.FULL, false) == null)
                        return false;
            return true;
        }, 1800);
        ctx.waitTicks(20);
        return ctx.computeOnClient(mc -> {
            var view = new Survey(mc.level,
                    new Scenario.Start(Scenario.Mode.GROUND, Vec.ZERO, Vec.ZERO, new Physics.Look(0, 0)),
                    new Scenario.Target("pad", new Vec(0, 200, 0), .6, 0),
                    new Scenario.Gear(428, 8, 0), 8, true);
            return new CavernStudy(c -> view.read(new Terrain.Cell(c.x() + offset, c.y() + BASE_Y, c.z())));
        });
    }

    private static void fly(ClientGameTestContext ctx, TestSingleplayerContext world,
            CavernStudy.Pair pair, int index, String seed) throws IOException {
        var a = pair.start();
        var b = pair.goal();
        world.getServer().runOnServer(s -> {
            var p = s.getPlayerList().getPlayers().getFirst();
            for (var e : s.getLevel(DIMENSION).getAllEntities())
                if (e instanceof FireworkRocketEntity rocket && rocket.getOwner() == p) rocket.discard();
            p.stopFallFlying();
            p.setDeltaMovement(0, 0, 0);
            p.resetFallDistance();
            p.clearFire();
            p.teleportTo(a.x(), a.y(), a.z());
            p.setGameMode(GameType.SURVIVAL);
            p.setHealth(p.getMaxHealth());
            p.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
            var stack = new ItemStack(Items.FIREWORK_ROCKET, 16);
            stack.set(DataComponents.FIREWORKS, new Fireworks(1, List.of()));
            p.setItemSlot(EquipmentSlot.MAINHAND, stack);
        });
        world.getConnection().waitForClientboundPackets();
        boolean glide = Boolean.getBoolean("elytraverse.glide");
        if (glide) {
            // Let vanilla generate the moving initial state. Start through
            // the same unpowered handoff check as a destination selection.
            ctx.waitFor(mc -> !mc.player.onGround() && mc.player.getDeltaMovement().y < 0, 20);
            ctx.runOnClient(mc -> {
                var p = mc.player;
                p.setYRot(0);
                p.setXRot(0);
                if (!p.tryToStartFallFlying()) throw new AssertionError("glide deployment");
                p.connection.send(new ServerboundPlayerCommandPacket(
                        p, ServerboundPlayerCommandPacket.Action.START_FALL_FLYING));
            });
            ctx.waitFor(mc -> GlideWatch.ready(mc.player), 30);
        } else ctx.waitTicks(25);
        if (System.getProperty("elytraverse.feet") != null) {
            var target = new ChunkPos((int) Math.floor(b.x()) >> 4, (int) Math.floor(b.z()) >> 4);
            boolean expected = ctx.computeOnClient(mc -> net.minecraft.server.level.ChunkTrackingView
                    .of(mc.player.chunkPosition(), mc.options.getEffectiveRenderDistance()).contains(target));
            if (expected) ctx.waitFor(mc -> mc.level.getChunkSource().getChunk(
                    target.x(), target.z(), ChunkStatus.FULL, false) != null, 600);
        }
        if (glide) {
            ctx.runOnClient(mc -> Elytraverse.depart(mc, new Place("Flight " + index,
                    (int) Math.floor(b.x()), (int) b.y(), (int) Math.floor(b.z()), 0, null)));
        } else if (!ctx.computeOnClient(mc -> mc.player.onGround() && !mc.player.isOnFire()
                && mc.player.distanceToSqr(a.x(), a.y(), a.z()) < .001)) {
            System.out.println("CAVERN INVALID START " + index + " " + pair);
            return;
        } else if (Boolean.getBoolean("elytraverse.autoSeed")) {
            var key = RouteCache.Trip.of(a, b);
            ctx.runOnClient(mc -> {
                var places = Places.get(mc);
                if (!Long.valueOf(seed).equals(places.seed())) throw new AssertionError("integrated seed");
                Settings.INSTANCE.cap = 8;
                Elytraverse.depart(mc, new Place("Flight " + index,
                        (int) Math.floor(b.x()), (int) b.y(), (int) Math.floor(b.z()), 0, null));
                if (!places.prediction.running()) throw new AssertionError("automatic prediction did not start");
            });
            ctx.waitFor(mc -> !Places.get(mc).prediction.running(), 600);
            var hints = ctx.computeOnClient(mc -> Places.get(mc).prediction.lookup(key));
            System.out.println("CAVERN AUTO " + index + " " + hints);
            if (hints.isEmpty()) throw new AssertionError("no automatic exit");
        } else {
            int budget = b.add(a.scale(-1)).horizontal() <= 224 ? 8 : 16;
            String target = (int) Math.floor(b.x()) + " " + (int) b.y() + " " + (int) Math.floor(b.z());
            if (Boolean.getBoolean("elytraverse.predict") && b.add(a.scale(-1)).horizontal() >= 96) {
                var key = RouteCache.Trip.of(a, b);
                long before = System.nanoTime();
                ctx.runOnClient(mc -> {
                    String command = "et predict " + target + " " + seed;
                    mc.getConnection().sendCommand(command);
                    mc.getConnection().sendCommand("et predict clear");
                    var prediction = Places.get(mc).prediction;
                    if (prediction.running() || !prediction.lookup(key).isEmpty()) throw new AssertionError("clear");
                    mc.getConnection().sendCommand(command);
                    if (!prediction.running()) throw new AssertionError("prediction did not start");
                });
                ctx.waitFor(mc -> !Places.get(mc).prediction.running(), 600);
                var result = ctx.computeOnClient(mc -> Places.get(mc).prediction.lookup(key));
                System.out.println("CAVERN PREDICT " + index + " " + result + " ms="
                        + (System.nanoTime() - before) / 1_000_000);
            }
            ctx.runOnClient(mc -> mc.getConnection().sendCommand("et plan " + target + " " + budget));
            ctx.waitFor(mc -> Elytraverse.ready() || Elytraverse.lastResult != null, 500);
            if (ctx.computeOnClient(mc -> Elytraverse.ready()))
                ctx.runOnClient(mc -> mc.getConnection().sendCommand("et start"));
        }
        ctx.waitFor(mc -> Elytraverse.lastResult != null, 1600);
        var dir = ctx.computeOnClient(mc -> Elytraverse.lastDirectory);
        var result = ctx.computeOnClient(mc -> Elytraverse.lastResult);
        System.out.println("CAVERN RESULT " + index + " " + result + " " + dir.getFileName() + " " + pair);
        if (result.equals("DAMAGE")) world.getServer().runOnServer(s ->
                System.out.println("CAVERN DAMAGE " + s.getPlayerList().getPlayers().getFirst().getLastDamageSource()));
        if (result.equals("SUCCESS")) {
            if (Boolean.getBoolean("elytraverse.autoSeed")
                    && !Files.readString(dir.resolve("departure.view")).contains("# passage "))
                throw new AssertionError("prediction missing from preflight");
            var file = dir.resolve("selected.flight");
            ctx.waitFor(mc -> Files.exists(file), 100);
            if (CruiseAudit.check(Files.readString(file), 1).result() != Replay.Result.SUCCESS)
                throw new AssertionError("audit " + index);
        }
        ctx.runOnClient(mc -> {
            if (mc.isPaused()) mc.gui.setScreen(null);
        });
        ctx.waitTicks(5);
    }
}
