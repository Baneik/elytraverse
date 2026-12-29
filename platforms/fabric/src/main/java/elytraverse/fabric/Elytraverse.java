package elytraverse.fabric;

import elytraverse.client.Place;
import elytraverse.core.Scenario;
import elytraverse.core.Vec;

import static elytraverse.fabric.Messages.tr;
import static com.mojang.brigadier.arguments.DoubleArgumentType.*;
import static com.mojang.brigadier.arguments.IntegerArgumentType.*;
import static com.mojang.brigadier.arguments.LongArgumentType.*;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;

import com.mojang.brigadier.context.CommandContext;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.*;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.*;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.*;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;

import java.nio.file.Path;
import java.util.concurrent.*;

public final class Elytraverse implements ClientModInitializer {
    static final ExecutorService WORKER =
            Executors.newSingleThreadExecutor(
                    Thread.ofPlatform().daemon().name("elytraverse-solver").factory());
    private static ClientPacketListener trial;

    static Session active;
    static String lastResult;
    static Path lastDirectory;

    static void notifyPlayer(Minecraft mc, String text) {
        notifyPlayer(mc, text, null);
    }

    static void notifyPlayer(Minecraft mc, String text, Path directory) {
        if (mc.player == null) return;
        var message = Component.literal("§b[Elytraverse] §r" + text);
        if (directory != null) message.append(logLink(directory));
        Game.chat(mc, message);
    }

    static Component logLink(Path directory) {
        String path = directory.toAbsolutePath().normalize().toString();
        return Component.literal(" §7[" + tr("chat.log") + "]")
                .withStyle(style -> GameData.link(style, path, Component.literal(path + "\n" + tr("chat.copy"))));
    }

    private static LiteralArgumentBuilder<FabricClientCommandSource> literal(String name) {
        return LiteralArgumentBuilder.literal(name);
    }

    private static <T> RequiredArgumentBuilder<FabricClientCommandSource, T> argument(String name, ArgumentType<T> type) {
        return RequiredArgumentBuilder.argument(name, type);
    }

    static boolean local(Minecraft mc) {
        var server = mc.getSingleplayerServer();
        return mc.player != null && mc.level != null && server != null && !server.isPublished();
    }

    static boolean remote(Minecraft mc) {
        if (mc.player == null || mc.level == null || mc.getSingleplayerServer() != null)
            return false;
        var server = mc.getCurrentServer();
        return server != null && !server.isRealm() && !server.ip.isBlank()
                && mc.getConnection() != null && mc.getConnection().getConnection().isConnected();
    }

    // Permission is scoped to this connection, never to the next server the player joins.
    static void toggleTrial(Minecraft mc) {
        if (active != null || !remote(mc)) return;
        trial = trial == mc.getConnection() ? null : mc.getConnection();
        if (trial == null) Places.reset();
    }

    static boolean available(Minecraft mc) {
        return local(mc) || trial != null && trial == mc.getConnection() && remote(mc);
    }

    static String unavailableMessage(Minecraft mc, String key) {
        return tr(remote(mc) ? "chat.server_disabled" : key);
    }

    static void stop(String reason) {
        if (active == null) return;
        var previous = active;
        active = null;
        lastResult = reason;
        try {
            previous.close(reason);
        } finally {
            previous.releaseCamera(!reason.equals("ROTATION_CHANGED"));
        }
    }

    static void begin(Minecraft mc, Scenario.Target target, int rockets, boolean exact) {
        begin(mc, target, rockets, exact, null);
    }

    // A choice from an old menu must never launch a fresh flight after a stop.
    static void choose(Minecraft mc, Place point, Session owner) {
        if (active != owner || !available(mc)) return;
        if (owner == null) depart(mc, point);
        else owner.redirect(point);
    }

    static void depart(Minecraft mc, Place point) {
        if (active != null || !available(mc) || Game.screen(mc) != null) return;
        begin(mc, point.target(), Settings.INSTANCE.cap, false, point);
    }

    private static void begin(
            Minecraft mc, Scenario.Target target, int rockets, boolean exact, Place point) {
        if (active != null && (active.flying() || active.automatic())) {
            notifyPlayer(mc, tr("chat.busy"));
            return;
        }
        FlightKeys.reset();
        stop("REPLACED");
        if (!available(mc)) {
            notifyPlayer(mc, unavailableMessage(mc, "chat.local"));
            return;
        }
        active = new Session(mc, point);
        lastResult = null;
        try {
            active.begin(target, rockets, exact);
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    static boolean ready() {
        return active != null && active.preview != null;
    }

    static void start(Minecraft mc, boolean divert) {
        if (active != null && active.automatic()) {
            notifyPlayer(mc, tr("chat.wait"));
            return;
        }
        if (active == null || active.preview == null || active.flying()) {
            notifyPlayer(mc, tr("chat.preview"));
            return;
        }
        if (divert && !active.survey.live) {
            notifyPlayer(mc, tr("chat.live_only"));
            return;
        }
        active.requested = true;
    }

    // Invalidations are latched, never execute stale callbacks or issue a replacement action.
    public static void changed(ClientLevel world, BlockPos pos) {
        if (active == null || active.world != world || active.survey == null || active.survey.live)
            return;
        if (active.survey.intersects(pos))
            active.invalidate("BLOCK_CHANGED", pos.toShortString());
    }

    private static void chunk(ClientLevel world, ChunkPos pos) {
        if (active != null
                && active.world == world
                && active.survey != null
                && !active.survey.live
                && active.survey.intersects(pos))
            active.invalidate("CHUNK_CHANGED", pos.toString());
    }

    private static void failed(RuntimeException e) {
        if (active != null && active.log != null)
            active.log.event("exception", "class", e.getClass().getSimpleName());
        if (e instanceof IllegalArgumentException) stop("INVALID " + e.getMessage());
        else {
            System.getLogger("elytraverse").log(System.Logger.Level.ERROR, "Validation stopped", e);
            stop("EXCEPTION");
        }
    }

    private static int plan(
            CommandContext<FabricClientCommandSource> c, int n, double radius, boolean exact) {
        begin(c.getSource().getClient(), new Scenario.Target("pad", destination(c), radius, 0, 1), n, exact);
        return 1;
    }

    private static Vec destination(CommandContext<FabricClientCommandSource> c) {
        return new Vec(getInteger(c, "x") + .5, getInteger(c, "y"), getInteger(c, "z") + .5);
    }

    static int aim(Minecraft mc, int n) {
        if (!available(mc)) {
            notifyPlayer(mc, unavailableMessage(mc, "chat.local"));
            return 0;
        }
        var p = mc.player;
        var eye = p.getEyePosition();
        var hit =
                mc.level.clip(
                        new ClipContext(
                                eye,
                                eye.add(p.getLookAngle().scale(320)),
                                ClipContext.Block.COLLIDER,
                                ClipContext.Fluid.NONE,
                                p));
        if (hit.getType() != HitResult.Type.BLOCK) {
            // Never leave the previous destination armed after a missed ray.
            if (active != null && !active.flying() && !active.automatic() && !active.recording)
                stop("REPLACED");
            notifyPlayer(mc, tr("chat.miss"));
            return 0;
        }
        var b = hit.getBlockPos();
        var goal = new Vec(b.getX() + .5, b.getY() + 1, b.getZ() + .5);
        begin(mc, new Scenario.Target("pad", goal, .6, 0, 1), n, false);
        return 1;
    }

    @Override
    public void onInitializeClient() {
        FlightKeys.register();
        GameScreen.registerHud();
        ClientCommandRegistrationCallback.EVENT.register(
                (dispatcher, access) -> {
                    var root =
                            literal("elytraverse")
                                    .executes(
                                            c -> {
                                                notifyPlayer(
                                                        c.getSource().getClient(),
                                                        tr("chat.commands"));
                                                return 1;
                                            });
                    for (boolean exact : new boolean[] {false, true}) {
                        var coords =
                                argument("z", integer(-29999999, 29999999))
                                        .executes(c -> plan(c, exact ? 1 : -1, .6, exact))
                                        .then(
                                                argument("rockets", integer(0, exact ? 2 : RocketSupply.MAX))
                                                        .executes(
                                                                c ->
                                                                        plan(
                                                                                c,
                                                                                getInteger(
                                                                                        c,
                                                                                        "rockets"),
                                                                                .6,
                                                                                exact))
                                                        .then(
                                                                argument("radius", doubleArg(.1, 3))
                                                                        .executes(
                                                                                c ->
                                                                                        plan(
                                                                                                c,
                                                                                                getInteger(
                                                                                                        c,
                                                                                                        "rockets"),
                                                                                                getDouble(
                                                                                                        c,
                                                                                                        "radius"),
                                                                                                exact))));
                        root.then(
                                literal(exact ? "exact" : "plan")
                                        .then(
                                                argument("x", integer(-29999999, 29999999))
                                                        .then(
                                                                argument("y", integer(-2048, 2048))
                                                                        .then(coords))));
                    }
                    var predict = argument("seed", longArg()).executes(c -> SeedPrediction.request(
                            c.getSource().getClient(), destination(c), getLong(c, "seed")));
                    root.then(literal("predict")
                            .then(literal("clear").executes(c -> SeedPrediction.reset(c.getSource().getClient())))
                            .then(argument("x", integer(-29999999, 29999999))
                                    .then(argument("y", integer(-2048, 2048))
                                            .then(argument("z", integer(-29999999, 29999999)).then(predict)))));
                    var command = dispatcher.register(
                            root.then(literal("log").executes(c -> {
                                        var latest = Journal.latest;
                                        notifyPlayer(c.getSource().getClient(),
                                                latest == null ? tr("chat.no_log") : tr("chat.latest"), latest);
                                        return latest == null ? 0 : 1;
                                    }))
                                    .then(
                                            literal("aim")
                                                    .executes(
                                                            c -> aim(c.getSource().getClient(), -1))
                                                    .then(
                                                            argument("rockets", integer(0, RocketSupply.MAX))
                                                                    .executes(
                                                                            c ->
                                                                                    aim(
                                                                                            c.getSource()
                                                                                                    .getClient(),
                                                                                            getInteger(
                                                                                                    c,
                                                                                                    "rockets")))))
                                    .then(
                                            literal("record")
                                                    .executes(
                                                            c -> {
                                                                begin(
                                                                        c.getSource().getClient(),
                                                                        null,
                                                                        0,
                                                                        false);
                                                                return 1;
                                                            }))
                                    .then(
                                            literal("start")
                                                    .executes(
                                                            c -> {
                                                                start(
                                                                        c.getSource().getClient(),
                                                                        false);
                                                                return 1;
                                                            })
                                                    .then(
                                                            literal("divert")
                                                                    .executes(
                                                                            c -> {
                                                                                start(
                                                                                        c.getSource()
                                                                                                .getClient(),
                                                                                        true);
                                                                                return 1;
                                                                            })))
                                    .then(
                                            literal("stop")
                                                    .executes(
                                                            c -> {
                                                                stop("CANCELLED");
                                                                return 1;
                                                            })));
                    dispatcher.register(literal("et").executes(command.getCommand()).redirect(command));
                });
        ClientTickEvents.START_CLIENT_TICK.register(
                mc -> {
                    try {
                        if (active != null && !active.valid()) {
                            FlightKeys.reset();
                            stop("WORLD_CHANGED");
                            return;
                        }
                        FlightKeys.tick(mc);
                        if (active != null) active.before();
                    } catch (RuntimeException e) {
                        failed(e);
                    }
                });
        ClientTickEvents.END_CLIENT_TICK.register(
                mc -> {
                    try {
                        if (!mc.isPaused()) GlideWatch.sample(mc);
                        if (active != null && active.valid()) active.after();
                    } catch (RuntimeException e) {
                        failed(e);
                    }
                });
        ClientChunkEvents.CHUNK_UNLOAD.register((world, c) -> chunk(world, c.getPos()));
        ClientChunkEvents.CHUNK_LOAD.register((world, c) -> chunk(world, c.getPos()));
        ClientPlayConnectionEvents.DISCONNECT.register(
                (handler, mc) ->
                        mc.execute(
                                () -> {
                                    if (trial == handler) trial = null;
                                    if (mc.getConnection() != null && mc.getConnection() != handler)
                                        return;
                                    GlideWatch.reset();
                                    FlightKeys.reset();
                                    Places.reset();
                                    stop("DISCONNECT");
                                }));
        ClientLifecycleEvents.CLIENT_STOPPING.register(
                mc -> {
                    stop("SHUTDOWN");
                    Places.reset();
                    SeedPrediction.shutdown();
                    WORKER.shutdownNow();
                    Journal.shutdown();
                });
    }
}
