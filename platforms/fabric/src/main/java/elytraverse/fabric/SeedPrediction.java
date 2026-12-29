package elytraverse.fabric;

import elytraverse.client.RouteCache;
import elytraverse.core.Cruise;
import elytraverse.core.SeedRoute;
import elytraverse.core.Vec;

import static elytraverse.fabric.Elytraverse.notifyPlayer;
import static elytraverse.fabric.Messages.tr;

import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;

import java.util.List;
import java.util.concurrent.*;

/** Explicit, local vanilla approximation scoped to a single departure. */
final class SeedPrediction {
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("elytraverse-terrain").factory());
    private Future<?> pending;
    private RouteCache.Trip trip;
    private List<Cruise.Passage> hint = List.of();

    boolean running() {
        return pending != null;
    }

    List<Cruise.Passage> lookup(RouteCache.Trip key) {
        return key.equals(trip) ? hint : List.of();
    }

    void clear() {
        if (pending != null) pending.cancel(true);
        pending = null;
        trip = null;
        hint = List.of();
    }

    static void shutdown() {
        WORKER.shutdownNow();
    }

    static int reset(Minecraft mc) {
        var places = Places.get(mc);
        if (places == null) return 0;
        places.prediction.clear();
        notifyPlayer(mc, tr("chat.predict_clear"));
        return 1;
    }

    static int request(Minecraft mc, Vec goal, long seed) {
        var places = Places.get(mc);
        if (places == null) {
            notifyPlayer(mc, Elytraverse.unavailableMessage(mc, "chat.local"));
            return 0;
        }
        if (Elytraverse.active != null) {
            notifyPlayer(mc, tr("chat.busy"));
            return 0;
        }
        var start = Controls.position(mc.player);
        boolean nether = mc.level.dimension() == Level.NETHER;
        if (!mc.player.onGround() || !nether && mc.level.dimension() != Level.OVERWORLD
                || goal.add(start.scale(-1)).horizontal() < 96) {
            notifyPlayer(mc, tr("chat.predict_range"));
            return 0;
        }
        places.prediction.start(mc, places, start, goal, seed, nether);
        notifyPlayer(mc, tr("chat.predict_start"));
        return 1;
    }

    private void start(Minecraft mc, Places places, Vec start, Vec goal, long seed, boolean nether) {
        clear();
        var key = RouteCache.Trip.of(start, goal);
        trip = key;
        pending = WORKER.submit(() -> {
            try {
                var result = predict(start, goal, seed, nether);
                mc.execute(() -> {
                    // Object identity also discards a superseded request for the same trip.
                    if (trip != key || !places.valid(mc)) return;
                    pending = null;
                    hint = result;
                    if (result.isEmpty()) notifyPlayer(mc, tr("chat.predict_none"));
                    else {
                        var p = result.getFirst().to();
                        notifyPlayer(mc, tr("chat.predict_ready", (int) Math.floor(p.x()),
                                (int) Math.floor(p.y()), (int) Math.floor(p.z())));
                    }
                });
            } catch (CancellationException ignored) {
                // A replacement or world change invalidated the request.
            } catch (RuntimeException | LinkageError error) {
                mc.execute(() -> {
                    if (trip != key || !places.valid(mc)) return;
                    clear();
                    notifyPlayer(mc, tr("chat.predict_error", error.getClass().getSimpleName()));
                });
            }
        });
    }

    // Lazily bootstrap vanilla definitions on the dedicated worker. Never
    // read live chunks or a server registry here. RandomState is seed-specific.
    static List<Cruise.Passage> predict(Vec start, Vec goal, long seed, boolean nether) {
        var data = GameNoise.DATA;
        var key = nether ? NoiseGeneratorSettings.NETHER : NoiseGeneratorSettings.OVERWORLD;
        var settings = data.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(key);
        var biome = data.lookupOrThrow(Registries.BIOME).getOrThrow(nether ? Biomes.NETHER_WASTES : Biomes.PLAINS);
        var generator = new NoiseBasedChunkGenerator(new FixedBiomeSource(biome), settings);
        var dims = settings.value().noiseSettings();
        var height = LevelHeightAccessor.create(dims.minY(), dims.height());
        var state = GameNoise.state(generator, height, seed);
        // Exclude the bedrock bands that base noise alone cannot represent.
        return SeedRoute.predict(start, goal, dims.minY() + 5,
                dims.minY() + dims.height() - 1 - (nether ? 5 : 0), (x, z) -> {
                    var column = generator.getBaseColumn(x, z, height, state);
                    return y -> column.getBlock(y).isAir();
                });
    }
}
