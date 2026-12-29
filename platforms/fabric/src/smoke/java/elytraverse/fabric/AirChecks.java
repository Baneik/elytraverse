package elytraverse.fabric;

import elytraverse.client.Place;
import elytraverse.core.CruiseAudit;
import elytraverse.core.Guidance;
import elytraverse.core.Physics;
import elytraverse.core.Replay;
import elytraverse.core.Scenario;

import static elytraverse.fabric.Elytraverse.*;

import static com.mojang.blaze3d.platform.InputConstants.*;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.Fireworks;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;

final class AirChecks {
    private enum Trial { REDIRECT, MANUAL, SEARCH, CHAT, INVENTORY, CARRYING, QUEUED, DROP, ROTATION }

    private static void clickStick(Minecraft mc) {
        mc.gameMode.handleContainerInput(mc.player.inventoryMenu.containerId,
                InventoryMenu.USE_ROW_SLOT_START, 0, ContainerInput.PICKUP, mc.player);
    }

    private static void select(ClientGameTestContext ctx, int number) {
        var keys = ctx.getInput();
        keys.holdKey(KEY_GRAVE);
        keys.pressKey(number == 0 ? KEY_0 : KEY_1 + number - 1);
        keys.releaseKey(KEY_GRAVE);
        ctx.waitTicks(2);
    }

    private static void wheel(ClientGameTestContext ctx) {
        var keys = ctx.getInput();
        keys.holdKey(KEY_GRAVE);
        ctx.waitTicks(6);
        keys.scroll(-1);
        ctx.waitTick();
        keys.scroll(-1);
        ctx.waitTick();
        keys.releaseKey(KEY_GRAVE);
        ctx.waitTicks(2);
    }

    static void run(ClientGameTestContext ctx) {
        try (var world = ctx.worldBuilder().create()) {
            world.getConnection().waitForChunksDownload();
            ctx.runOnClient(
                    mc -> {
                        mc.options.renderDistance().set(12);
                        mc.options.broadcastOptions();
                        Settings.INSTANCE.delay = 20;
                        var places = Places.get(mc);
                        if (!places.replace(null, new Place("直行", 0, 180, 400, 1, null))
                                || !places.replace(
                                        null, new Place("侧向", 100, 180, 70, 2, null))
                                || !places.replace(
                                        null, new Place("近处", 0, 180, 85, 3, null))
                                || !places.replace(
                                        null, new Place("滑出", 0, 180, 65, 4, null)))
                            throw new AssertionError("places");
                    });
            for (var trial : Trial.values()) {
                boolean manual = switch (trial) {
                    case MANUAL, SEARCH, CHAT, INVENTORY, CARRYING -> true;
                    default -> false;
                };
                boolean queued = trial == Trial.QUEUED;
                boolean drop = trial == Trial.DROP;
                boolean glideOnly = trial == Trial.SEARCH || drop;
                var original = queued ? CameraType.THIRD_PERSON_FRONT : CameraType.FIRST_PERSON;
                var flyingView = drop || queued ? original : CameraType.THIRD_PERSON_BACK;
                ctx.runOnClient(
                        mc -> {
                            Settings.INSTANCE.cap = drop ? 0 : 4;
                            Settings.INSTANCE.autoThirdPerson = !drop;
                            mc.options.setCameraType(original);
                            mc.player.getInventory().setSelectedSlot(0);
                        });
                ctx.waitTicks(4);
                world.getServer()
                        .runOnServer(
                                server -> {
                                    var player = server.getPlayerList().getPlayers().getFirst();
                                    player.setGameMode(GameType.SURVIVAL);
                                    var w = server.overworld();
                                    for (var site :
                                            new BlockPos[] {
                                                new BlockPos(0, 179, 0),
                                                new BlockPos(0, 179, 400),
                                                new BlockPos(100, 179, 70),
                                                new BlockPos(0, 179, 85)
                                            })
                                        for (int x = -3; x <= 3; x++)
                                            for (int z = -3; z <= 3; z++)
                                                w.setBlockAndUpdate(
                                                        site.offset(x, 0, z),
                                                        Blocks.STONE.defaultBlockState());
                                    if (drop) {
                                        for (int x = -3; x <= 3; x++)
                                            for (int z = -3; z <= 3; z++) {
                                                if (z <= 0)
                                                    w.setBlockAndUpdate(
                                                            new BlockPos(x, 199, z),
                                                            Blocks.STONE.defaultBlockState());
                                                w.setBlockAndUpdate(
                                                        new BlockPos(x, 179, 65 + z),
                                                        Blocks.STONE.defaultBlockState());
                                            }
                                    }
                                    player.teleportTo(.5, drop ? 200 : 180, .5);
                                    player.setItemSlot(
                                            EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
                                    player.getInventory().setItem(0, new ItemStack(Items.STICK, 1));
                                    player.getInventory()
                                            .setItem(
                                                    1,
                                                    new ItemStack(
                                                            Items.FIREWORK_ROCKET, queued ? 2 : 8));
                                    var reserve = new ItemStack(Items.FIREWORK_ROCKET, 6);
                                    reserve.set(DataComponents.FIREWORKS, new Fireworks(3, List.of()));
                                    player.setItemSlot(
                                            EquipmentSlot.OFFHAND, queued ? reserve : ItemStack.EMPTY);
                                });
                world.getConnection().waitForClientboundPackets();
                ctx.waitTicks(48);
                ctx.runOnClient(
                        mc -> {
                            mc.player.setYRot(0);
                            mc.player.setXRot(manual ? -15 : 12);
                        });
                select(ctx, drop ? 4 : 1);
                ctx.waitFor(
                        mc ->
                                (active != null
                                                && active.flying()
                                                && (drop
                                                        ? GlideWatch.ready(mc.player)
                                                        : active.current().thrust()))
                                        || lastResult != null,
                        drop ? 200 : 60);
                var first = ctx.computeOnClient(mc -> active);
                if (first == null) throw new AssertionError("launch " + lastResult);
                if (trial == Trial.ROTATION) {
                    // Change only the entity angle between samples, leaving the free-look camera alone.
                    float yaw = ctx.computeOnClient(mc -> {
                        mc.player.setYRot(mc.player.getYRot() + 1);
                        return mc.player.getYRot();
                    });
                    ctx.waitFor(mc -> lastResult != null, 5);
                    ctx.runOnClient(mc -> {
                        if (active != null || !"ROTATION_CHANGED".equals(lastResult)
                                || mc.player.getYRot() != yaw || mc.options.getCameraType() != original)
                            throw new AssertionError("external rotation handoff " + lastResult);
                    });
                    FlightSmoke.verifyPause(ctx);
                    System.out.println("AIR PASSED ROTATION");
                    continue;
                }
                var path = first.log.directory;
                var facing =
                        ctx.computeOnClient(
                                mc -> {
                                    if (mc.options.getCameraType() != flyingView)
                                        throw new AssertionError(
                                                "unexpected flight perspective "
                                                        + mc.options.getCameraType());
                                    if (!manual && !drop) first.camera.turn(480, -40);
                                    return new Physics.Look(
                                            first.camera.yaw(), first.camera.pitch());
                                });
                if (drop) {
                    ctx.runOnClient(
                            mc -> {
                                if (active.survey.live)
                                    throw new AssertionError("expected fixed departure");
                            });
                    select(ctx, 3);
                    ctx.runOnClient(
                            mc -> {
                                if (active != first
                                        || !active.survey.live
                                        || active.task.limits().ticks() >= 550
                                        || active.task.limits().rockets() != 0
                                        || active.point.pin() != 3)
                                    throw new AssertionError("glide redirect " + lastResult);
                            });
                } else if (manual) {
                    if (trial == Trial.CHAT) {
                        ctx.runOnClient(mc -> Game.open(mc, new ChatScreen("", false)));
                        ctx.waitForScreen(ChatScreen.class);
                    } else if (trial == Trial.INVENTORY || trial == Trial.CARRYING) {
                        ctx.getInput().pressKey(KEY_E);
                        ctx.waitForScreen(InventoryScreen.class);
                        if (trial == Trial.CARRYING) ctx.runOnClient(AirChecks::clickStick);
                    } else if (glideOnly) {
                        ctx.getInput().pressKey(KEY_GRAVE);
                        ctx.waitForScreen(NavigationScreen.class);
                        ctx.runOnClient(
                                mc -> {
                                    var screen = mc.gui.screen();
                                    screen.setFocused(
                                            screen.children().stream()
                                                    .filter(
                                                            net.minecraft.client.gui.components
                                                                            .EditBox.class
                                                                    ::isInstance)
                                                    .findFirst()
                                                    .orElseThrow());
                                });
                    }
                    if (trial == Trial.MANUAL) ctx.getInput().holdKey(KEY_S);
                    NavigationChecks.interrupt(ctx);
                    ctx.waitTicks(2);
                    if (trial == Trial.MANUAL) ctx.getInput().releaseKey(KEY_S);
                    ctx.runOnClient(
                            mc -> {
                                if (trial == Trial.CARRYING) {
                                    if (!(mc.gui.screen() instanceof InventoryScreen inventory)
                                            || !mc.player.inventoryMenu.getCarried().is(Items.STICK))
                                        throw new AssertionError("interrupted an inventory transaction");
                                    clickStick(mc);
                                    inventory.onClose();
                                }
                                if (active != null
                                        || !"CANCELLED".equals(lastResult)
                                        || mc.gui.screen() != null
                                        || mc.isWindowActive() && !mc.mouseHandler.isMouseGrabbed()
                                        || !mc.player.inventoryMenu.getCarried().isEmpty()
                                        || !mc.player.getInventory().getItem(0).is(Items.STICK))
                                    throw new AssertionError("takeover did not return control " + trial);
                                if (mc.options.getCameraType() != original
                                        || !Controls.look(mc.player).equals(facing))
                                    throw new AssertionError("manual camera restoration");
                                choose(mc, first.point, first);
                                if (active != null)
                                    throw new AssertionError("stale menu restarted flight");
                            });
                    select(ctx, 2);
                    ctx.runOnClient(
                            mc -> {
                                if (!"AIR_UNCONFIRMED".equals(lastResult)
                                        || active != null
                                        || mc.isPaused())
                                    throw new AssertionError("boosting takeover " + lastResult);
                            });
                    ctx.waitTicks(38);
                    if (glideOnly) ctx.runOnClient(mc -> Settings.INSTANCE.cap = 0);
                    select(ctx, glideOnly ? 3 : 2);
                    ctx.runOnClient(
                            mc -> {
                                if (active == null
                                        || !active.flying()
                                        || active.task.start().mode() != Scenario.Mode.GLIDE
                                        || active.task.limits().rockets() != (glideOnly ? 0 : 4)
                                        || active.current().tick() > 4)
                                    throw new AssertionError("coasting restart " + lastResult);
                            });
                } else if (queued) {
                    ctx.getInput().pressKey(KEY_GRAVE);
                    ctx.waitForScreen(NavigationScreen.class);
                    ctx.clickScreenButton("#2  侧向");
                    ctx.waitTick();
                    ctx.runOnClient(
                            mc -> {
                                if (active != first || !active.pendingDestination().equals("侧向"))
                                    throw new AssertionError("missing pending reroute");
                            });
                    ctx.waitFor(mc -> active != null && active.point.pin() == 2, 60);
                    ctx.runOnClient(
                            mc -> {
                                if (active != first
                                        || active.spent != 1
                                        || active.task.limits().rockets() != 3
                                        || !active.pendingDestination().isEmpty())
                                    throw new AssertionError("lost budget on deferred reroute");
                            });
                } else {
                    NavigationChecks.cancelWheel(ctx, true);
                    ctx.runOnClient(mc -> {
                        if (active != first || active.point.pin() != 1 || !active.pendingDestination().isEmpty())
                            throw new AssertionError("cancelled redirect altered the original leg");
                    });
                    select(ctx, 2);
                    ctx.runOnClient(
                            mc -> {
                                if (active != first
                                        || active.spent != 0
                                        || active.point.pin() != 1
                                        || !active.pendingDestination().equals("侧向"))
                                    throw new AssertionError("boosting redirect");
                            });
                    select(ctx, 1);
                    ctx.runOnClient(
                            mc -> {
                                if (active != first || !active.pendingDestination().isEmpty())
                                    throw new AssertionError("failed to withdraw reroute");
                            });
                    ctx.waitFor(
                            mc ->
                                    active != null
                                            && active.current().requested() == 2
                                            && !active.current().awaitingThrust()
                                            && GlideWatch.ready(mc.player),
                            150);
                    world.getServer()
                            .runOnServer(
                                    server ->
                                            server.overworld()
                                                    .setBlockAndUpdate(
                                                            new BlockPos(100, 179, 70),
                                                            Blocks.AIR.defaultBlockState()));
                    world.getConnection().waitForClientboundPackets();
                    select(ctx, 2);
                    ctx.runOnClient(
                            mc -> {
                                if (active != first || active.spent != 0 || active.point.pin() != 1)
                                    throw new AssertionError("bad support changed route");
                            });
                    world.getServer()
                            .runOnServer(
                                    server ->
                                            server.overworld()
                                                    .setBlockAndUpdate(
                                                            new BlockPos(100, 179, 70),
                                                            Blocks.STONE.defaultBlockState()));
                    world.getConnection().waitForClientboundPackets();
                    wheel(ctx);
                    ctx.runOnClient(
                            mc -> {
                                if (active != first
                                        || active.spent != 2
                                        || active.task.limits().rockets() != 2
                                        || active.point.pin() != 2
                                        || active.task.start().mode() != Scenario.Mode.GLIDE)
                                    throw new AssertionError("redirect " + lastResult);
                            });
                }
                ctx.runOnClient(
                        mc -> {
                            if (mc.options.getCameraType() != flyingView
                                    || active.camera.yaw() != facing.yaw()
                                    || active.camera.pitch() != facing.pitch())
                                throw new AssertionError("view lost on redirect or restart");
                        });
                ctx.waitFor(mc -> lastResult != null, 650);
                ctx.runOnClient(
                        mc -> {
                            if (mc.options.getCameraType() != original
                                    || !Controls.look(mc.player).equals(facing))
                                throw new AssertionError("final camera restoration " + lastResult);
                            var inventory = mc.player.getInventory();
                            if (!"SUCCESS".equals(lastResult)
                                    || !mc.player.onGround()
                                    || mc.player.distanceToSqr(
                                                    glideOnly ? .5 : 100.5,
                                                    180,
                                                    glideOnly ? 85.5 : 70.5)
                                            > .36
                                    || inventory.getSelectedSlot() != (manual ? 1 : 0)
                                    || glideOnly
                                            && inventory.getItem(1).getCount() != (drop ? 8 : 7)
                                    || inventory.getItem(1).getCount()
                                                    + mc.player.getOffhandItem().getCount()
                                            < 4)
                                throw new AssertionError("settle " + lastResult);
                        });
                var end = ctx.computeOnClient(mc -> lastDirectory);
                ctx.waitFor(mc -> Files.exists(end.resolve("selected.flight")), 60);
                var partial = Files.readString(path.resolve("partial.flight"));
                var old =
                        drop
                                ? Replay.run(Scenario.parse(partial), f -> {})
                                : CruiseAudit.check(partial, 1);
                var recording = Files.readString(end.resolve("selected.flight"));
                if (queued
                        && (!"1133".equals(CruiseAudit.levels(partial))
                                || !"133".equals(CruiseAudit.levels(recording))))
                    throw new AssertionError("redirect must retain the authorized suffix");
                var next = Scenario.parse(recording);
                if (!manual) {
                    int left = Scenario.parse(partial).limits().ticks() - old.tick();
                    int wear = (next.gear().durability() - 3) * 20;
                    if (next.limits().ticks() != Math.min(left, wear))
                        throw new AssertionError("redirect did not preserve remaining flight time");
                }
                if (old.result() != (drop ? Replay.Result.INPUT_END : Replay.Result.RUNNING)
                        || CruiseAudit.check(recording, 1).result() != Replay.Result.SUCCESS
                        || Replay.run(next, f -> {}).result() != Replay.Result.SUCCESS)
                    throw new AssertionError("audit");
                // The new leg uses measured state, not the previous simulation's rounded doubles.
                if (!manual
                        && (Guidance.dist(old.position(), next.start().position()) > 1e-6
                                || Guidance.dist(old.velocity(), next.start().velocity()) > 1e-6))
                    throw new AssertionError("discontinuous redirect");
                System.out.println(
                        "AIR PASSED " + trial + " manual="
                                + manual
                                + " queued="
                                + queued
                                + " glideOnly="
                                + glideOnly
                                + " "
                                + path.getFileName()
                                + " "
                                + end.getFileName());
            }
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }
}
