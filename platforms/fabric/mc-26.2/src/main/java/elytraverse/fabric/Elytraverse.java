package elytraverse.fabric;

import elytraverse.client.Place;
import elytraverse.core.Scenario;
import elytraverse.core.Terrain;
import elytraverse.core.Vec;

import static com.mojang.brigadier.arguments.DoubleArgumentType.*;
import static com.mojang.brigadier.arguments.IntegerArgumentType.*;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.*;

import com.mojang.brigadier.context.CommandContext;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.*;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.*;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.*;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;

import java.util.concurrent.*;

public final class Elytraverse implements ClientModInitializer {
    static final ExecutorService WORKER =
            Executors.newSingleThreadExecutor(
                    Thread.ofPlatform().daemon().name("elytraverse-solver").factory());
    static Session active;
    static String lastResult;
    static java.nio.file.Path lastDirectory;

    static void notifyPlayer(Minecraft mc, String text) {
        notifyPlayer(mc, text, null);
    }

    static void notifyPlayer(Minecraft mc, String text, String log) {
        if (mc.player == null) return;
        var message = Component.literal("§b[Elytraverse] §r" + text);
        if (log != null) {
            var path = "logs/elytraverse/" + log;
            message.append(
                    Component.literal(" §7[日志]")
                            .withStyle(
                                    style ->
                                            style.withHoverEvent(
                                                            new HoverEvent.ShowText(
                                                                    Component.literal(
                                                                            path + "\n点击复制相对路径")))
                                                    .withClickEvent(
                                                            new ClickEvent.CopyToClipboard(path))));
        }
        mc.gui.hud.getChat().addClientSystemMessage(message);
    }

    static boolean local(Minecraft mc) {
        var server = mc.getSingleplayerServer();
        return mc.player != null && mc.level != null && server != null && !server.isPublished();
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
        if (active != owner || !local(mc)) return;
        if (owner == null) depart(mc, point);
        else owner.redirect(point);
    }

    static void depart(Minecraft mc, Place point) {
        if (active != null || !local(mc) || mc.gui.screen() != null) return;
        begin(mc, point.target(), Settings.INSTANCE.cap, false, point);
    }

    private static void begin(
            Minecraft mc, Scenario.Target target, int rockets, boolean exact, Place point) {
        if (active != null && (active.flying() || active.automatic())) {
            notifyPlayer(mc, "请先取消当前任务，再选择新目标");
            return;
        }
        FlightKeys.reset();
        stop("REPLACED");
        if (!local(mc)) {
            notifyPlayer(mc, "仅支持未对局域网开放的单人世界");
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
            notifyPlayer(mc, "已确认目的地，正在等待起飞");
            return;
        }
        if (active == null || active.preview == null || active.flying()) {
            notifyPlayer(mc, "先用 /et plan 或 /et aim 预览航线");
            return;
        }
        if (divert && !active.survey.live) {
            notifyPlayer(mc, "只有滚动任务支持备降");
            return;
        }
        active.requested = true;
    }

    // Invalidations are latched, never execute stale callbacks or issue a replacement action.
    public static void changed(ClientLevel world, BlockPos pos) {
        if (active == null || active.world != world || active.survey == null || active.survey.live)
            return;
        if (active.survey.bounds.contains(new Terrain.Cell(pos.getX(), pos.getY(), pos.getZ())))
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
        var p = new Vec(getInteger(c, "x") + .5, getInteger(c, "y"), getInteger(c, "z") + .5);
        begin(c.getSource().getClient(), new Scenario.Target("pad", p, radius, 0, 1), n, exact);
        return 1;
    }

    static int aim(Minecraft mc, int n) {
        if (!local(mc)) {
            notifyPlayer(mc, "仅可在单人世界使用");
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
            notifyPlayer(mc, "未选中方块");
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
        HudElementRegistry.attachElementBefore(
                VanillaHudElements.CROSSHAIR,
                Identifier.fromNamespaceAndPath("elytraverse", "route"),
                (g, delta) -> FlightHud.route(g));
        HudElementRegistry.addLast(
                Identifier.fromNamespaceAndPath("elytraverse", "flight"),
                (graphics, delta) -> FlightHud.render(graphics));
        ClientCommandRegistrationCallback.EVENT.register(
                (dispatcher, access) -> {
                    var root =
                            literal("elytraverse")
                                    .executes(
                                            c -> {
                                                notifyPlayer(
                                                        c.getSource().getClient(),
                                                        "/et plan <x> <脚底Y> <z> [烟花上限] [半径] • /et"
                                                            + " aim [上限] • /et exact <x> <y> <z>"
                                                            + " [枚数] [半径] • /et record • /et start"
                                                            + " [divert] • /et stop");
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
                    var command = dispatcher.register(
                            root.then(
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
                        if (!mc.isPaused()) GlideWatch.sample(local(mc) ? mc.player : null);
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
                                    if (mc.getConnection() != null && mc.getConnection() != handler)
                                        return;
                                    GlideWatch.sample(null);
                                    FlightKeys.reset();
                                    Places.reset();
                                    stop("DISCONNECT");
                                }));
        ClientLifecycleEvents.CLIENT_STOPPING.register(
                mc -> {
                    stop("SHUTDOWN");
                    WORKER.shutdownNow();
                    Journal.shutdown();
                });
    }
}
