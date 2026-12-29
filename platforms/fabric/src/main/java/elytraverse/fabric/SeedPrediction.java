package elytraverse.fabric;

import elytraverse.client.RouteCache;
import elytraverse.core.Cruise;
import elytraverse.core.SeedRoute;
import elytraverse.core.SeedRoute.Result;
import elytraverse.core.Terrain;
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

/** Local vanilla approximation scoped to one world and one active flight. */
final class SeedPrediction {
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("elytraverse-terrain").factory());
    private Future<?> pending;
    private boolean automatic;
    private RouteCache.Trip trip;
    private Result result = Result.empty("IDLE");
    private RouteCache.Trip lastProbe;
    private String skipped;
    private Rolling rolling;

    boolean running() {
        return pending != null;
    }

    List<Cruise.Passage> lookup(RouteCache.Trip key) {
        return key.equals(trip) ? result.hints() : List.of();
    }

    String status(RouteCache.Trip key) {
        // A manual task can still be running for a different destination.
        if (key.equals(lastProbe) && skipped != null) return skipped;
        return key.equals(trip) || key.equals(lastProbe) ? result.status() : "IDLE";
    }

    int columns(RouteCache.Trip key) {
        return key.equals(trip) ? result.columns() : 0;
    }

    private boolean skip(String reason) {
        skipped = reason;
        return false;
    }

    // Run concurrently with the normal countdown. Never wait on a Future
    // from the client thread or alter an already prepared launch.
    boolean prepare(Minecraft mc, Places places, Survey view) {
        var start = view.start.position();
        var goal = view.target.center();
        var key = RouteCache.Trip.of(start, goal);
        lastProbe = key;
        skipped = null;
        var source = places.routes.match(key).source();
        if (source.equals("FLOWN") || source.equals("DETOUR")) return skip("CACHE");
        boolean same = key.equals(trip);
        if (same && !running()) return false;
        // A preview for another destination must not cancel a player's
        // explicit request or wait for its unrelated result.
        if (!same && running() && !automatic) return skip("MANUAL_BUSY");
        var seed = places.seed();
        boolean nether = mc.level.dimension() == Level.NETHER;
        if (!same && seed == null) return skip("NO_SEED");
        if (!nether && mc.level.dimension() != Level.OVERWORLD) return skip("DIMENSION");
        try {
            if (!SeedRoute.useful(new Terrain(view.bounds, view::read), start, goal)) return skip("NOT_USEFUL");
            if (!same) start(mc, places, start, goal, seed, nether, true);
            return true;
        } catch (RuntimeException | LinkageError unavailable) {
            // A failed optional terrain probe or worker submission must
            // leave the ordinary live preflight available.
            if (automatic) clear();
            return skip("ERROR");
        }
    }

    void cancelAutomatic() {
        if (automatic && running()) {
            clear();
            result = Result.empty("CANCELLED");
        }
    }

    void clear() {
        if (rolling != null) rolling.cancel();
        if (pending != null) pending.cancel(true);
        pending = null;
        trip = null;
        result = Result.empty("IDLE");
        skipped = null;
    }

    Rolling rolling(Minecraft mc, Places places, Vec goal) {
        if (rolling != null) rolling.cancel();
        if (!places.valid(mc) || places.seed() == null) return null;
        boolean nether = mc.level.dimension() == Level.NETHER;
        if (!nether && mc.level.dimension() != Level.OVERWORLD) return null;
        rolling = new Rolling(mc, places, goal, nether);
        return rolling;
    }

    final class Rolling {
        private final Minecraft mc;
        private final Places places;
        private final Vec goal;
        private final boolean nether;
        private final SeedRoute.Window window;
        private Future<Result> work;

        private Rolling(Minecraft mc, Places places, Vec goal, boolean nether) {
            this.mc = mc;
            this.places = places;
            this.goal = goal;
            this.nether = nether;
            window = new SeedRoute.Window(goal);
        }

        // The flight owns this handle. Consume each completion at most once
        // on the client thread, without installing a callback into a later trip.
        Result poll(Vec position, int tick) {
            if (rolling != this) return null;
            if (!places.valid(mc)) {
                cancel();
                return Result.empty("CANCELLED");
            }
            try {
                if (work != null) {
                    if (window.stale(position, tick)) {
                        work.cancel(true);
                        work = null;
                        return Result.empty("STALE");
                    }
                    if (!work.isDone()) return null;
                    var done = work;
                    work = null;
                    return done.resultNow();
                }
                if (running() || !window.reserve(position, tick)) return null;
                long seed = places.seed();
                work = WORKER.submit(() -> predict(position, goal, seed, nether, true));
                return Result.empty("RUNNING");
            } catch (RuntimeException | LinkageError unavailable) {
                // A broken generator must not be retried on every course change.
                cancel();
                return Result.empty("ERROR");
            }
        }

        void cancel() {
            if (work != null) work.cancel(true);
            work = null;
            if (rolling == this) rolling = null;
        }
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
                || goal.add(start.scale(-1)).horizontal() < SeedRoute.MIN_DISTANCE) {
            notifyPlayer(mc, tr("chat.predict_range"));
            return 0;
        }
        places.prediction.start(mc, places, start, goal, seed, nether, false);
        notifyPlayer(mc, tr("chat.predict_start"));
        return 1;
    }

    private void start(Minecraft mc, Places places, Vec start, Vec goal, long seed, boolean nether, boolean quiet) {
        clear();
        automatic = quiet;
        var key = RouteCache.Trip.of(start, goal);
        lastProbe = trip = key;
        result = Result.empty("RUNNING");
        pending = WORKER.submit(() -> {
            try {
                var prediction = predict(start, goal, seed, nether, false);
                mc.execute(() -> {
                    // Object identity also discards a superseded request for the same trip.
                    if (trip != key || !places.valid(mc)) return;
                    pending = null;
                    result = prediction;
                    if (quiet) return;
                    if (result.hints().isEmpty()) notifyPlayer(mc, tr("chat.predict_none"));
                    else {
                        var p = result.hints().getFirst().to();
                        notifyPlayer(mc, tr("chat.predict_ready", (int) Math.floor(p.x()),
                                (int) Math.floor(p.y()), (int) Math.floor(p.z())));
                    }
                });
            } catch (CancellationException ignored) {
                // A replacement or world change invalidated the request.
            } catch (RuntimeException | LinkageError error) {
                mc.execute(() -> {
                    if (trip != key || !places.valid(mc)) return;
                    pending = null;
                    trip = null;
                    result = Result.empty("ERROR");
                    if (!quiet) notifyPlayer(mc, tr("chat.predict_error", error.getClass().getSimpleName()));
                });
            }
        });
    }

    // Lazily bootstrap vanilla definitions on the dedicated worker. Never
    // read live chunks or a server registry here. RandomState is seed-specific.
    private static Result predict(Vec start, Vec goal, long seed, boolean nether, boolean airborne) {
        var data = GameNoise.DATA;
        var key = nether ? NoiseGeneratorSettings.NETHER : NoiseGeneratorSettings.OVERWORLD;
        var settings = data.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(key);
        var biome = data.lookupOrThrow(Registries.BIOME).getOrThrow(nether ? Biomes.NETHER_WASTES : Biomes.PLAINS);
        var generator = new NoiseBasedChunkGenerator(new FixedBiomeSource(biome), settings);
        var dims = settings.value().noiseSettings();
        var height = LevelHeightAccessor.create(dims.minY(), dims.height());
        var state = GameNoise.state(generator, height, seed);
        // Exclude the bedrock bands that base noise alone cannot represent.
        return SeedRoute.search(start, goal, dims.minY() + 5,
                dims.minY() + dims.height() - 1 - (nether ? 5 : 0), (x, z) -> {
                    var column = generator.getBaseColumn(x, z, height, state);
                    return y -> column.getBlock(y).isAir();
                }, airborne);
    }
}
