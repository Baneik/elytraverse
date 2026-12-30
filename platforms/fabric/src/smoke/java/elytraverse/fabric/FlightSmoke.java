package elytraverse.fabric;

import elytraverse.client.FlightMonitor;

import elytraverse.client.Place;
import elytraverse.core.CruiseAudit;
import elytraverse.core.Guidance;
import elytraverse.core.Physics;
import elytraverse.core.Replay;
import elytraverse.core.Scenario;
import elytraverse.core.Terrain;
import elytraverse.core.Vec;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.KeyMapping;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.Fireworks;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;

import com.mojang.blaze3d.platform.InputConstants;

import java.nio.file.Files;
import java.util.List;
import java.util.Set;

public final class FlightSmoke implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext ctx) {
        ctx.runOnClient(mc -> Settings.INSTANCE.diagnostics = true);
        if (Boolean.getBoolean("elytraverse.endurance")) {
            EnduranceSmoke.run(ctx);
            return;
        }
        if (Boolean.getBoolean("elytraverse.air")) {
            AirChecks.run(ctx);
            return;
        }
        if (Boolean.getBoolean("elytraverse.dimensions")) {
            DimensionChecks.run(ctx);
            return;
        }
        var seed = System.getProperty("elytraverse.seed");
        if (Boolean.getBoolean("elytraverse.caverns")) {
            CavernSmoke.run(ctx, seed == null ? "1" : seed);
            return;
        }
        if (seed != null) {
            NaturalTrials.run(ctx, seed);
            return;
        }
        boolean uiOnly = Boolean.getBoolean("elytraverse.ui");
        boolean recovery = Boolean.getBoolean("elytraverse.recovery");
        if (uiOnly) NavigationChecks.menu(ctx);
        try (var world = ctx.worldBuilder().create()) {
            world.getConnection().waitForChunksDownload();
            ctx.runOnClient(
                    mc -> {
                        mc.options.renderDistance().set(12);
                        mc.options.broadcastOptions();
                        // The reusable smoke directory can contain bindings from an older build.
                        for (var key : mc.options.keyMappings)
                            if (key.getName().startsWith("key.elytraverse."))
                                key.setKey(key.getDefaultKey());
                        KeyMapping.resetMapping();
                    });
            if (Boolean.getBoolean("elytraverse.equipment")) {
                OutfitChecks.run(ctx, world);
                return;
            }
            if (Boolean.getBoolean("elytraverse.surfaces")) {
                surfaces(ctx, world);
                return;
            }
            if (Boolean.getBoolean("elytraverse.enclosure")) {
                enclosure(ctx, world, false, 24, Passage.OPEN);
                enclosure(ctx, world, true, 24, Passage.OPEN);
                enclosure(ctx, world, true, 24, Passage.LOW);
                enclosure(ctx, world, true, 24, Passage.BENDS);
                enclosure(ctx, world, true, 6, Passage.OPEN);
                enclosureReturn(ctx, world);
                return;
            }
            if (Boolean.getBoolean("elytraverse.relief")) {
                lowPass(ctx, world);
                ridge(ctx, world, new Ridge(-64, 5, 76, 100, 245, 0, 3, 1));
                ridge(ctx, world, new Ridge(0, 32, 76, 100, 245, 0, 3, 8));
                ridge(ctx, world, new Ridge(72, 16, 60, 81, 196, 200, 1, 1));
                VerticalChecks.run(ctx, world);
                return;
            }
            if (recovery) {
                PreflightChecks.run(ctx, world);
                nearby(ctx, world, 384, 200, 245);
                nearby(ctx, world, 144, 145, 245);
                nearby(ctx, world, 64, 200, 200);
                blockedAfterLaunch(ctx, world);
            }
            if (!uiOnly && !recovery) {
                passage(ctx, world);
                ridge(ctx, world, new Ridge(72, 16, 60, 81, 196, 200, 1, 1));
                ridge(ctx, world, new Ridge(0, 48, 90, 90, 245, 0, 3, 8));
                resupply(ctx, world, Inventory.SELECTION_SIZE, 3);
                resupply(ctx, world, Inventory.SLOT_OFFHAND, 2);
                equipmentChanges(ctx, world);
                creative(ctx, world);
                ridge(ctx, world, new Ridge(0, 48, 90, 90, 245, 252, 3, 8));
            }
            if (!uiOnly) {
                reserve(ctx, world, 640, 18, "DIVERTED");
                reserve(ctx, world, 55, 18, "SUCCESS");
                if (recovery) reserve(ctx, world, 640, 6, "PREFIX_WING_RESERVE");
            }
            for (int trial = recovery ? 9 : 0; trial <= 9; trial++) {
                if (uiOnly && trial != 6) continue;
                boolean ui = trial == 6,
                        aim = trial == 5,
                        gates = trial == 7,
                        abort = trial == 8,
                        drop = trial == 0,
                        emergency = trial == 9;
                int tier = drop || trial >= 4 ? 1 : trial,
                        n = drop ? 0 : trial >= 4 && !aim && !ui ? 2 : 1,
                        distance = emergency ? 32 : drop ? 65 : aim || ui ? 55 : n == 2 ? 150 : 100;
                int height = drop ? 200 : 220;
                world.getServer()
                        .runOnServer(
                                server -> {
                                    var p = server.getPlayerList().getPlayers().getFirst();
                                    p.setGameMode(GameType.SURVIVAL);
                                    for (int z : new int[] {0, distance})
                                        for (int i = -3; i <= 3; i++)
                                            for (int j = -3; j <= (drop && z == 0 ? 0 : 3); j++)
                                                server.overworld()
                                                        .setBlockAndUpdate(
                                                                new BlockPos(
                                                                        i,
                                                                        z == 0 ? 219 : height - 1,
                                                                        z + j),
                                                                Blocks.STONE.defaultBlockState());
                                    if (gates)
                                        for (int z : new int[] {50, 100})
                                            for (int i = z == 50 ? -16 : -4;
                                                    i <= (z == 50 ? 4 : 16);
                                                    i++)
                                                for (int y = 215; y <= 292; y++)
                                                    for (int j = 0; j <= 1; j++)
                                                        server.overworld()
                                                                .setBlock(
                                                                        new BlockPos(i, y, z + j),
                                                                        Blocks.STONE
                                                                                .defaultBlockState(),
                                                                        2);
                                    // The previous manual takeover leaves a gliding player in
                                    // motion.
                                    if (emergency) {
                                        p.stopFallFlying();
                                        p.setDeltaMovement(0, 0, 0);
                                        p.resetFallDistance();
                                    }
                                    p.teleportTo(.5, 220, .5);
                                    p.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
                                    var stack = new ItemStack(Items.FIREWORK_ROCKET, 8);
                                    stack.set(
                                            DataComponents.FIREWORKS,
                                            new Fireworks(tier, List.of()));
                                    if (ui) {
                                        p.setItemSlot(
                                                EquipmentSlot.MAINHAND,
                                                new ItemStack(Items.STICK, 8));
                                        p.getInventory().setItem(1, stack);
                                    } else p.setItemSlot(EquipmentSlot.MAINHAND, stack);
                                });
                world.getConnection().waitForClientboundPackets();
                if (emergency)
                    ctx.runOnClient(
                            mc -> {
                                mc.player.stopFallFlying();
                                mc.player.setDeltaMovement(0, 0, 0);
                            });
                ctx.waitTicks(35);
                ctx.waitFor(
                        mc -> {
                            for (int x = -1; x <= 1; x++)
                                for (int z = -1; z <= (distance + 16) / 16; z++)
                                    if (mc.level
                                                    .getChunkSource()
                                                    .getChunk(
                                                            x,
                                                            z,
                                                            net.minecraft.world.level.chunk.status
                                                                    .ChunkStatus.FULL,
                                                            false)
                                            == null) return false;
                            return true;
                        },
                        350);

                String plan = "et exact 0 " + height + " " + distance + " " + n;
                if (emergency) {
                    ctx.runOnClient(
                            mc -> {
                                Settings.INSTANCE.autoThirdPerson = true;
                                mc.player.setYRot(25);
                                mc.player.setXRot(5);
                            });
                    String live = "et plan 0 220 " + distance + " 2";
                    ctx.runOnClient(
                            mc ->
                                    mc.getConnection()
                                            .sendCommand("et plan 0 222 " + distance + " 2"));
                    ctx.waitFor(mc -> Elytraverse.lastResult != null, 40);
                    require(ctx, "PLAN_TARGET_SUPPORT");
                    world.getServer()
                            .runOnServer(
                                    s ->
                                            s.overworld()
                                                    .setBlockAndUpdate(
                                                            new BlockPos(0, 221, distance),
                                                            Blocks.STONE.defaultBlockState()));
                    world.getConnection().waitForClientboundPackets();
                    ctx.waitTicks(5);
                    ctx.runOnClient(mc -> mc.getConnection().sendCommand(live));
                    ctx.waitFor(mc -> Elytraverse.lastResult != null, 40);
                    require(ctx, "PLAN_TARGET_CLEARANCE");
                    var roof = new BlockPos(0, 222, 0);
                    world.getServer()
                            .runOnServer(
                                    s -> {
                                        s.overworld()
                                                .setBlockAndUpdate(
                                                        new BlockPos(0, 221, distance),
                                                        Blocks.AIR.defaultBlockState());
                                        s.overworld()
                                                .setBlockAndUpdate(
                                                        roof, Blocks.STONE.defaultBlockState());
                                    });
                    world.getConnection().waitForClientboundPackets();
                    ctx.waitTicks(5);
                    ctx.runOnClient(mc -> mc.getConnection().sendCommand(live));
                    ctx.waitFor(mc -> Elytraverse.lastResult != null, 40);
                    require(ctx, "PLAN_JUMP_BLOCKED");
                    ctx.runOnClient(
                            mc -> {
                                if (!mc.player.onGround()
                                        || mc.isPaused()
                                        || mc.player.getMainHandItem().getCount() != 8)
                                    throw new AssertionError("unsafe launch");
                            });
                    world.getServer()
                            .runOnServer(
                                    s ->
                                            s.overworld()
                                                    .setBlockAndUpdate(
                                                            roof, Blocks.AIR.defaultBlockState()));
                    world.getConnection().waitForClientboundPackets();
                    ctx.waitTicks(5);
                    ctx.runOnClient(mc -> mc.getConnection().sendCommand(live));
                    preview(ctx);
                    ctx.runOnClient(mc -> mc.getConnection().sendCommand("et start"));
                    ctx.waitTicks(10);
                    ctx.getInput().holdKey(InputConstants.KEY_A);
                    world.getServer()
                            .runOnServer(
                                    s -> {
                                        // Remove the entire landing area, leaving no nearby substitute.
                                        for (int x = -3; x <= 3; x++)
                                            for (int z = -3; z <= 3; z++)
                                                s.overworld().setBlockAndUpdate(new BlockPos(x, 219, distance + z),
                                                        Blocks.AIR.defaultBlockState());
                                    });
                    ctx.waitFor(mc -> Elytraverse.lastResult != null, 500);
                    require(ctx, "DIVERTED");
                    checkTrigger(ctx, true, "TARGET_SUPPORT");
                    ctx.getInput().releaseKey(InputConstants.KEY_A);
                    ctx.runOnClient(
                            mc -> {
                                if (mc.options.getCameraType() != CameraType.FIRST_PERSON
                                        || !Controls.look(mc.player)
                                                .equals(new Physics.Look(25, 5)))
                                    throw new AssertionError("emergency camera restoration");
                            });
                    verifyPause(ctx);
                    continue;
                }
                if (trial == 1) {
                    ctx.runOnClient(mc -> mc.getConnection().sendCommand("et record"));
                    ctx.waitTicks(5);
                    ctx.runOnClient(mc -> mc.getConnection().sendCommand("et stop"));
                    ctx.waitTicks(4);
                    require(ctx, "CANCELLED");
                    ctx.runOnClient(mc -> mc.getConnection().sendCommand(plan));
                    preview(ctx);
                    world.getServer()
                            .runOnServer(
                                    s ->
                                            s.overworld()
                                                    .setBlockAndUpdate(
                                                            new BlockPos(5, 225, 30),
                                                            Blocks.STONE.defaultBlockState()));
                    ctx.waitFor(mc -> Elytraverse.lastResult != null, 40);
                    require(ctx, "BLOCK_CHANGED");
                    ctx.runOnClient(
                            mc -> {
                                mc.getConnection().sendCommand("et start");
                                if (!mc.player.onGround()
                                        || mc.player.getMainHandItem().getCount() != 8)
                                    throw new AssertionError("Stale action");
                            });
                    ctx.waitTicks(4);
                }
                var view = ui ? NavigationChecks.fly(ctx) : null;
                if (aim) {
                    ctx.runOnClient(
                            mc -> {
                                mc.player.setYRot(0);
                                mc.player.setXRot(
                                        (float)
                                                Math.toDegrees(
                                                        Math.atan2(
                                                                mc.player.getEyeHeight(),
                                                                distance)));
                            });
                    ctx.runOnClient(mc -> mc.getConnection().sendCommand("et aim"));
                    ctx.waitTicks(2);
                } else if (!ui) ctx.runOnClient(mc -> mc.getConnection().sendCommand(plan));
                if (!ui) preview(ctx);
                if (abort) {
                    ctx.runOnClient(
                            mc -> {
                                Settings.INSTANCE.autoThirdPerson = true;
                                mc.player.setYRot(30);
                                mc.player.setXRot(5);
                            });
                    ctx.getInput().pressKey(InputConstants.KEY_GRAVE);
                    ctx.waitFor(mc -> mc.player.getMainHandItem().getCount() == 7, 25);
                    ctx.runOnClient(
                            mc -> {
                                if (mc.player.onGround()
                                        || mc.options.getCameraType()
                                                != CameraType.THIRD_PERSON_BACK)
                                    throw new AssertionError("Did not switch after deployment");
                                Elytraverse.active.camera.turn(20, -20);
                            });
                    ctx.waitTicks(5);
                    ctx.runOnClient(mc -> {
                        if (Elytraverse.active == null || !Elytraverse.active.flying())
                            throw new AssertionError("mouse cancelled navigation");
                    });
                    NavigationChecks.interrupt(ctx);
                    ctx.waitTicks(3);
                    require(ctx, "CANCELLED");
                    ctx.runOnClient(
                            mc -> {
                                if (mc.options.getCameraType() != CameraType.FIRST_PERSON
                                        || !Controls.look(mc.player)
                                                .equals(new Physics.Look(33, 2)))
                                    throw new AssertionError("lost mouse delta on takeover");
                            });
                    ctx.runOnClient(
                            mc -> {
                                if (mc.isPaused() || mc.player.getMainHandItem().getCount() != 7)
                                    throw new AssertionError("Late ignition");
                            });
                    ctx.waitTicks(30);
                    continue;
                }
                if (aim) ctx.getInput().pressKey(InputConstants.KEY_GRAVE);
                else if (!ui) ctx.runOnClient(mc -> mc.getConnection().sendCommand("et start"));
                ctx.waitFor(mc -> Elytraverse.lastResult != null, 400);
                ctx.waitTicks(6);
                require(ctx, "SUCCESS");
                if (ui) {
                    ctx.runOnClient(
                            mc -> {
                                NavigationChecks.checkView(mc, CameraType.FIRST_PERSON, view);
                                if (!Controls.look(mc.player).equals(view))
                                    throw new AssertionError("landing view");
                                System.out.println("LANDING VIEW " + Controls.look(mc.player));
                            });
                    ctx.takeScreenshot("lab-landed");
                }
                var file =
                        ctx.computeOnClient(
                                mc -> Elytraverse.lastDirectory.resolve("selected.flight"));
                ctx.waitFor(mc -> Files.exists(file), 80);
                try {
                    var recording = Files.readString(file);
                    var input = Scenario.parse(recording);
                    if ((aim || ui)
                            && (!input.target().center().equals(new Vec(.5, height, distance + .5))
                                    || CruiseAudit.check(recording, tier).result()
                                            != Replay.Result.SUCCESS))
                        throw new AssertionError("aimed flight");
                    var last = Replay.run(input, f -> {});
                    if (last.result() != Replay.Result.SUCCESS || last.requested() != n)
                        throw new AssertionError(last);
                } catch (java.io.IOException e) {
                    throw new AssertionError(e);
                }
                ctx.runOnClient(
                        mc -> {
                            var inventory = mc.player.getInventory();
                            if (ui
                                    && (inventory.getSelectedSlot() != 0
                                            || !inventory.getSelectedItem().is(Items.STICK)))
                                throw new AssertionError("Did not restore selection");
                            if (!mc.player.onGround()
                                    || (ui ? inventory.getItem(1) : inventory.getSelectedItem())
                                                    .getCount()
                                            != 8 - n
                                    || Math.hypot(
                                                    mc.player.getX() - .5,
                                                    mc.player.getZ() - distance - .5)
                                            > .6) throw new AssertionError("Post-flight state");
                        });
                if (uiOnly) NavigationChecks.walkOnArrival(ctx);
            }
        }
    }

    private static void checkTrigger(ClientGameTestContext ctx, boolean hold, String... reasons) {
        var file = ctx.computeOnClient(mc -> Elytraverse.lastDirectory.resolve("events.jsonl"));
        try {
            var text = Files.readString(file);
            if (java.util.Arrays.stream(reasons).noneMatch(reason ->
                    text.contains("\"trigger\":\"" + reason + "\""))
                    || !text.contains("\"status\":\"VERIFIED\"")
                    || hold && !text.contains("\"status\":\"COAST_WAIT\""))
                throw new AssertionError("missing recovery " + List.of(reasons));
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    private static void nearby(ClientGameTestContext ctx, TestSingleplayerContext world,
            int distance, int start, int y) {
        boolean remote = distance > 240;
        boolean changed = !remote && y > start;
        int x = changed ? -80 : -40;
        world.getServer().runOnServer(server -> {
            var p = server.getPlayerList().getPlayers().getFirst();
            p.setGameMode(GameType.SURVIVAL);
            var stone = Blocks.STONE.defaultBlockState();
            for (int dx = -5; dx <= 5; dx++)
                for (int dz = -5; dz <= 5; dz++) {
                    server.overworld().setBlock(new BlockPos(x + dx, start - 1, dz), stone, 2);
                    server.overworld().setBlock(new BlockPos(x + dx, y - 1, distance + dz), stone, 2);
                }
            if (!changed) server.overworld().setBlock(new BlockPos(x, remote ? y + 1 : y, distance), stone, 2);
            p.teleportTo(x + .5, start, .5);
            p.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
            var rockets = new ItemStack(Items.FIREWORK_ROCKET, 8);
            rockets.set(DataComponents.FIREWORKS, new Fireworks(1, List.of()));
            p.setItemSlot(EquipmentSlot.MAINHAND, rockets);
        });
        world.getConnection().waitForClientboundPackets();
        ctx.waitFor(mc -> mc.player.onGround() && mc.player.getY() == start
                && (remote || mc.level.getBlockState(new BlockPos(x, y - 1, distance)).is(Blocks.STONE)), 300);
        ctx.waitTicks(20);
        var first = ctx.computeOnClient(mc -> {
            if (Game.loaded(mc.level.getChunkSource(), new net.minecraft.world.level.ChunkPos(x >> 4, distance >> 4))
                    == remote) throw new AssertionError("wrong initial visibility");
            Settings.INSTANCE.cap = 6;
            Elytraverse.depart(mc, new Place("Obstructed", x, y, distance, 0, null));
            return Elytraverse.lastDirectory;
        });
        if (changed) {
            ctx.waitFor(mc -> Elytraverse.lastResult != null || mc.player.getZ() > 5, 160);
            world.getServer().runOnServer(server -> server.overworld().setBlockAndUpdate(
                    new BlockPos(x, y + 1, distance), Blocks.STONE.defaultBlockState()));
        }
        ctx.waitFor(mc -> Elytraverse.lastResult != null, 850);
        require(ctx, "DIVERTED");
        var dir = ctx.computeOnClient(mc -> Elytraverse.lastDirectory);
        var file = dir.resolve("diversion.flight");
        ctx.waitFor(mc -> Files.exists(file) && mc.isPaused(), 80);
        try {
            String text = Files.readString(file);
            var leg = Scenario.parse(text);
            var end = CruiseAudit.check(text, 1);
            int used = end.requested();
            if (changed && used == 0) throw new AssertionError("expected further climb after redirect");
            if (remote || changed) {
                var previous = Files.readString(first.resolve("partial.flight"));
                var prefix = CruiseAudit.check(previous, 1);
                if (prefix.result() != Replay.Result.RUNNING
                        || Guidance.dist(prefix.position(), leg.start().position()) > Guidance.EPS
                        || Guidance.dist(prefix.velocity(), leg.start().velocity()) > Guidance.NOISE
                        || leg.limits().rockets() != 6 - prefix.requested()
                        || leg.limits().ticks() > Scenario.parse(previous).limits().ticks() - prefix.tick())
                    throw new AssertionError("lost state or budget");
                used += prefix.requested();
            }
            double error = Guidance.dist(new Vec(x + .5, y, distance + .5), end.position());
            if (error > 2.17 || end.result() != Replay.Result.SUCCESS || used > 6
                    || !Files.readString(dir.resolve("events.jsonl")).contains("\"nearby\""))
                throw new AssertionError("incorrect nearby diversion " + end);
            int remaining = 8 - used;
            ctx.runOnClient(mc -> {
                if (mc.player.getHealth() < 20 || !mc.player.onGround()
                        || mc.player.getMainHandItem().getCount() != remaining
                        || Guidance.dist(end.position(), Controls.position(mc.player)) > Guidance.EPS)
                    throw new AssertionError("unconfirmed landing");
                mc.gui.setScreen(null);
            });
            System.out.println("NEARBY VERIFIED distance=" + distance + " error=" + error + " rockets=" + used
                    + " finalLeg=" + end.requested() + " from=" + leg.start().position());
        } catch (java.io.IOException ex) {
            throw new AssertionError(ex);
        }
        ctx.waitTicks(6);
    }

    // An open tunnel passes the original launch trials. Close it only after
    // the first request and verify the alternate, including actual inventory.
    private static void blockedAfterLaunch(ClientGameTestContext ctx, TestSingleplayerContext world) {
        int x = 64, z = -72;
        world.getServer().runOnServer(server -> {
            var p = server.getPlayerList().getPlayers().getFirst();
            p.setGameMode(GameType.SURVIVAL);
            var stone = Blocks.STONE.defaultBlockState();
            for (int i = -10; i <= 10; i++)
                for (int j = -12; j <= 162; j++) {
                    server.overworld().setBlock(new BlockPos(x + i, 199, z + j), stone, 2);
                    server.overworld().setBlock(new BlockPos(x + i, 212, z + j), stone, 2);
                    if (Math.abs(i) == 10)
                        for (int y = 200; y < 212; y++)
                            server.overworld().setBlock(new BlockPos(x + i, y, z + j), stone, 2);
                }
            p.teleportTo(x + .5, 200, z + .5);
            p.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
            var rockets = new ItemStack(Items.FIREWORK_ROCKET, 2);
            rockets.set(DataComponents.FIREWORKS, new Fireworks(1, List.of()));
            p.setItemSlot(EquipmentSlot.MAINHAND, rockets);
        });
        world.getConnection().waitForClientboundPackets();
        ctx.waitFor(mc -> mc.player.onGround() && mc.player.getY() == 200
                && mc.level.getBlockState(new BlockPos(x, 199, z + 150)).is(Blocks.STONE), 300);
        ctx.waitTicks(10);
        ctx.runOnClient(mc -> {
            Settings.INSTANCE.cap = -1;
            Elytraverse.depart(mc, new Place("Tunnel", x, 200, z + 150, 0, null));
        });
        ctx.waitFor(mc -> Elytraverse.lastResult != null || mc.player.getZ() > z + 6, 160);
        world.getServer().runOnServer(server -> {
            for (int i = -9; i <= 9; i++)
                for (int y = 200; y < 212; y++)
                    server.overworld().setBlock(new BlockPos(x + i, y, z + 80),
                            Blocks.STONE.defaultBlockState(), 2);
        });
        ctx.waitFor(mc -> Elytraverse.lastResult != null, 400);
        require(ctx, "DIVERTED");
        checkTrigger(ctx, false, "ROCKET_RESERVE", "ROUTE_RESERVE");
        ctx.runOnClient(mc -> {
            if (mc.player.getMainHandItem().getCount() != 1 || mc.player.getHealth() < 20)
                throw new AssertionError("lost final rocket or health");
        });
        verifyPause(ctx);
    }

    // A spare vanishes after departure. Neither the original clock nor
    // the initial inventory may be used as evidence for the remaining range.
    private static void reserve(ClientGameTestContext ctx, TestSingleplayerContext world,
            int distance, int life, String result) {
        world.getServer().runOnServer(server -> {
            var p = server.getPlayerList().getPlayers().getFirst();
            p.setGameMode(GameType.SURVIVAL);
            server.overworld().setBlockAndUpdate(new BlockPos(0, 219, 0), Blocks.STONE.defaultBlockState());
            if (distance == 55)
                server.overworld().setBlockAndUpdate(new BlockPos(0, 219, distance),
                        Blocks.STONE.defaultBlockState());
            p.teleportTo(.5, 220, .5);
            var worn = new ItemStack(Items.ELYTRA);
            worn.setDamageValue(worn.getMaxDamage() - life);
            p.setItemSlot(EquipmentSlot.CHEST, worn);
            p.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.ELYTRA));
            var rockets = new ItemStack(Items.FIREWORK_ROCKET, 12);
            rockets.set(DataComponents.FIREWORKS, new Fireworks(1, List.of()));
            p.setItemSlot(EquipmentSlot.MAINHAND, rockets);
        });
        world.getConnection().waitForClientboundPackets();
        ctx.waitTicks(35);
        ctx.runOnClient(mc -> {
            Settings.INSTANCE.cap = -1;
            Elytraverse.depart(mc, new Place("Reserve", 0, distance == 55 ? 220 : 80, distance, 0, null));
        });
        ctx.waitFor(mc -> Elytraverse.lastResult != null || mc.player.isFallFlying(), 120);
        world.getServer().runOnServer(server -> server.getPlayerList().getPlayers().getFirst()
                .setItemSlot(EquipmentSlot.OFFHAND, ItemStack.EMPTY));
        ctx.waitFor(mc -> Elytraverse.lastResult != null, 500);
        require(ctx, result);
        if (result.equals("DIVERTED")) checkTrigger(ctx, false, "WING_RESERVE");
        ctx.runOnClient(mc -> {
            if (Controls.wings(mc.player) < 3 || mc.player.getHealth() < 20
                    || mc.player.getMainHandItem().getCount() != 11)
                throw new AssertionError("exhausted reserve or extra ignition");
        });
        if (!result.equals("SUCCESS")) verifyPause(ctx);
    }

    // Set the incoming glide once, then require genuine unpowered observations
    // before handing off to normal navigation through a three-block opening.
    // The only exit is a one-block-high passage away from the goal, with
    // solid ground below. A premature or overly late impulse clips a surface.
    private static void lowPass(ClientGameTestContext ctx, TestSingleplayerContext world) {
        world.getServer().runOnServer(server -> {
            var p = server.getPlayerList().getPlayers().getFirst();
            var level = server.overworld();
            var stone = Blocks.STONE.defaultBlockState();
            for (int x = -2; x <= 2; x++)
                for (int z = -1; z <= 11; z++)
                    for (int y = -1; y < 14; y++) {
                        if (x == 0 && z == 0 && y >= 0 && y < 3) continue;
                        if (Math.abs(x) < 2 && z >= 1 && z <= 10 && (y == 0 || z > 5 && y > 0))
                            continue;
                        level.setBlock(new BlockPos(x, 200 + y, 80 + z), stone, 2);
                    }
            for (int x = -2; x <= 2; x++)
                for (int z = 38; z <= 42; z++) level.setBlock(new BlockPos(x, 213, z), stone, 2);
            p.setGameMode(GameType.SURVIVAL);
            p.teleportTo(.5, 200, 80.5);
            p.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
            p.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.FIREWORK_ROCKET));
        });
        world.getConnection().waitForClientboundPackets();
        ctx.waitTicks(35);
        ctx.runOnClient(mc -> mc.getConnection().sendCommand("et plan 0 214 40 1"));
        preview(ctx);
        ctx.runOnClient(mc -> mc.getConnection().sendCommand("et start"));
        ctx.waitFor(mc -> Elytraverse.lastResult != null, 400);
        require(ctx, "SUCCESS");
        var file = ctx.computeOnClient(mc -> Elytraverse.lastDirectory.resolve("selected.flight"));
        ctx.waitFor(mc -> Files.exists(file), 80);
        try {
            var recording = Files.readString(file);
            var end = CruiseAudit.check(recording, 1);
            var flight = Scenario.parse(recording);
            if (end.result() != Replay.Result.SUCCESS || end.requested() != 1
                    || flight.controls().get(1).actions().contains(Scenario.Action.IGNITE))
                throw new AssertionError("expected delayed ignition " + end);
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    private static void passage(ClientGameTestContext ctx, TestSingleplayerContext world) {
        int x = -64;
        var perch = new BlockPos(x, 200, 0);
        double floor = perch.getY() + 1;
        world.getServer()
                .runOnServer(
                        server -> {
                            var p = server.getPlayerList().getPlayers().getFirst();
                            var level = server.overworld();
                            var stone = Blocks.STONE.defaultBlockState();
                            for (int i = -16; i <= 16; i++) {
                                for (int z = -7; z <= 50; z++)
                                    level.setBlock(new BlockPos(x + i, 203, z), stone, 2);
                                for (int z = 11; z <= 32; z++)
                                    level.setBlock(new BlockPos(x + i, 199, z), stone, 2);
                            }
                            for (int i = -2; i <= 2; i++)
                                for (int z = 142; z <= 146; z++)
                                    level.setBlock(new BlockPos(x + i, 163, z), stone, 2);
                            level.setBlockAndUpdate(perch, stone);
                            p.setGameMode(GameType.SURVIVAL);
                            p.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
                            p.teleportTo(x + .5, 201, .5);
                        });
        world.getConnection().waitForClientboundPackets();
        ctx.waitFor(
                mc ->
                        mc.player.onGround()
                                && mc.player.getY() == floor
                                && mc.level
                                        .getBlockState(new BlockPos(x, 163, 144))
                                        .is(Blocks.STONE),
                350);
        // Reproduce an observed touch using vanilla collision resolution. The
        // tiny residual gap survives even though the player is on the ground.
        ctx.runOnClient(
                mc -> {
                    var p = mc.player;
                    p.setPos(p.getX(), floor + .00017803394175, p.getZ());
                    p.move(net.minecraft.world.entity.MoverType.SELF,
                            new net.minecraft.world.phys.Vec3(0, -.19, 0));
                    if (!p.onGround() || p.getY() <= floor + 1e-6
                            || !FlightMonitor.atLandingHeight(p.getY(), floor)
                            || FlightMonitor.atLandingHeight(floor - .00017, floor)
                            || FlightMonitor.atLandingHeight(floor + .00032, floor))
                        throw new AssertionError("clipped landing " + p.getY());
                    p.setPos(p.getX(), floor, p.getZ());
                });
        world.getServer()
                .runOnServer(
                        s ->
                                s.overworld()
                                        .setBlockAndUpdate(perch, Blocks.AIR.defaultBlockState()));
        ctx.waitFor(mc -> !mc.player.onGround() && mc.player.getDeltaMovement().y < 0, 40);
        ctx.getInput().holdKey(InputConstants.KEY_SPACE);
        ctx.waitTicks(2);
        ctx.getInput().releaseKey(InputConstants.KEY_SPACE);
        ctx.waitFor(mc -> mc.player.isFallFlying(), 40);
        ctx.runOnClient(
                mc -> {
                    mc.player.setPos(x + .5, 201.3, .5);
                    mc.player.setYRot(0);
                    mc.player.setXRot(0);
                    mc.player.setDeltaMovement(0, 0, 1.65);
                });
        ctx.waitFor(mc -> mc.player.getZ() >= 6 && GlideWatch.ready(mc.player), 12);
        ctx.runOnClient(
                mc -> {
                    int cap = Settings.INSTANCE.cap;
                    Settings.INSTANCE.cap = 0;
                    try {
                        Elytraverse.choose(
                                mc, new Place("Passage", x, 164, 144, 0, null), null);
                    } finally {
                        Settings.INSTANCE.cap = cap;
                    }
                });
        ctx.waitFor(mc -> Elytraverse.lastResult != null, 450);
        require(ctx, "SUCCESS");
        var file = ctx.computeOnClient(mc -> Elytraverse.lastDirectory.resolve("selected.flight"));
        ctx.waitFor(mc -> Files.exists(file), 80);
        try {
            var recording = Files.readString(file);
            var flight = Scenario.parse(recording);
            var end = CruiseAudit.check(recording, 1);
            double pitch = flight.controls().getFirst().look().pitch();
            if (end.result() != Replay.Result.SUCCESS
                    || end.requested() != 0
                    || pitch >= 0
                    || pitch <= -55
                    || pitch == -9)
                throw new AssertionError("expected a shallow initial climb " + pitch + " " + end);
            var positions = new java.util.ArrayList<Vec>();
            Replay.run(flight, f -> positions.add(f.position()));
            if (positions.stream()
                    .noneMatch(
                            p ->
                                    Math.abs(p.z() - 22) < 1
                                            && Math.abs(p.x() - x) < 16
                                            && p.y() >= 200
                                            && p.y() + Terrain.GLIDING <= 203))
                throw new AssertionError("missed passage");
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    private record Pad(net.minecraft.world.level.block.Block block, double top) {}

    private static void surfaces(ClientGameTestContext ctx, TestSingleplayerContext world) {
        ctx.runOnClient(mc -> {
            // Classification only, in an empty neighborhood. This does not
            // certify that every state can be entered or safely stood on.
            var target = new Scenario.Target("pad", new Vec(.5, 177, .5), .6, 0, 1);
            var survey = new Survey(mc.level, new Scenario.Start(Scenario.Mode.GROUND,
                    target.center(), Vec.ZERO, new Physics.Look(0, 0)), target,
                    new Scenario.Gear(432, 4, 0), 4, true);
            survey.read(new Terrain.Cell(0, 176, 0));
            var registry = net.minecraft.core.registries.BuiltInRegistries.BLOCK;
            try (var out = Files.newBufferedWriter(java.nio.file.Path.of("surfaces.tsv"))) {
                out.write("block\tstate\tclassification\tcollision\tupper\tcenterFeet\n");
                for (var block : registry)
                    for (var state : block.getStateDefinition().getPossibleStates()) {
                        var sample = survey.classify(state);
                        var top = survey.above(state);
                        var map = new Terrain(survey.bounds, cell -> {
                            if (cell.x() != 0 || cell.z() != 0) return Terrain.Block.AIR;
                            return switch (cell.y()) {
                                case 176 -> sample;
                                case 177 -> top;
                                default -> Terrain.Block.AIR;
                            };
                        });
                        var feet = map.resolve(target);
                        boolean stands = feet != target && map.sweep(feet.center(), Vec.ZERO, Terrain.STANDING,
                                feet.surface()).kind() == Terrain.Kind.CLEAR;
                        out.write(registry.getKey(block) + "\t" + state + "\t" + sample.shape() + "\t"
                                + sample.encode() + "\t" + top.encode() + "\t"
                                + (stands ? feet.center().y() - 176 : "") + "\n");
                    }
            } catch (java.io.IOException e) {
                throw new AssertionError(e);
            }
        });
        var pads = List.of(new Pad(Blocks.STONE_SLAB, .5), new Pad(Blocks.OAK_STAIRS, 1),
                new Pad(Blocks.OAK_FENCE, 1.5), new Pad(Blocks.GLASS_PANE, 1),
                new Pad(Blocks.MOSS_CARPET, .0625), new Pad(Blocks.SOUL_SAND, .875), new Pad(Blocks.STONE, 1));
        for (int i = 0; i < pads.size(); i++) {
            var from = pads.get(i);
            var to = pads.get((i + 1) % pads.size());
            int y = 176, z = 24;
            world.getServer().runOnServer(server -> {
                var level = server.overworld();
                var p = server.getPlayerList().getPlayers().getFirst();
                for (int k : new int[] {0, z})
                    level.setBlockAndUpdate(new BlockPos(0, y - 1, k), Blocks.STONE.defaultBlockState());
                level.setBlockAndUpdate(new BlockPos(0, y, 0), from.block.defaultBlockState());
                level.setBlockAndUpdate(new BlockPos(0, y, z), to.block.defaultBlockState());
                p.setGameMode(GameType.SURVIVAL);
                p.teleportTo(level, .5, y + from.top, .5, Set.of(), 0, 0, false);
                p.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
                var stack = new ItemStack(Items.FIREWORK_ROCKET, 4);
                stack.set(DataComponents.FIREWORKS, new Fireworks(1, List.of()));
                p.setItemSlot(EquipmentSlot.MAINHAND, stack);
            });
            world.getConnection().waitForClientboundPackets();
            ctx.waitFor(mc -> mc.player.onGround() && mc.player.distanceToSqr(.5, y + from.top, .5) < .001
                    && mc.level.getBlockState(new BlockPos(0, y, z)).is(to.block), 300);
            ctx.waitTicks(5);
            int requested = y + (to.block == Blocks.STONE ? 2 : to.block == Blocks.SOUL_SAND ? 0 : 1);
            ctx.runOnClient(mc -> mc.getConnection().sendCommand("et plan 0 " + requested + " " + z + " 4"));
            preview(ctx);
            ctx.runOnClient(mc -> mc.getConnection().sendCommand("et start"));
            ctx.waitFor(mc -> Elytraverse.lastResult != null, 500);
            require(ctx, "SUCCESS");
            var file = ctx.computeOnClient(mc -> Elytraverse.lastDirectory.resolve("selected.flight"));
            ctx.waitFor(mc -> Files.exists(file), 80);
            try {
                var f = CruiseAudit.check(Files.readString(file), 1);
                if (f.result() != Replay.Result.SUCCESS || f.position().y() != y + to.top
                        || !ctx.computeOnClient(mc -> mc.player.onGround()
                                && FlightMonitor.atLandingHeight(mc.player.getY(), y + to.top)))
                    throw new AssertionError("surface " + f);
                System.out.println("SURFACE " + from.block + " -> " + to.block + " feet " + f.position().y());
            } catch (java.io.IOException e) {
                throw new AssertionError(e);
            }
        }
    }

    private enum Passage { OPEN, LOW, BENDS }

    // Repeat the same flight with and without a dimension ceiling. Only the
    // test server builds the room. The pilot receives the usual client view.
    private static void enclosureRoom(ClientGameTestContext ctx, TestSingleplayerContext world,
            boolean nether, int height, Passage gate, int distance, int stock) {
        var dimension = nether ? Level.NETHER : Level.OVERWORLD;
        boolean mixed = height == 6;
        int width = gate == Passage.BENDS ? 32 : 16;
        world.getServer().runOnServer(server -> {
            var level = server.getLevel(dimension);
            var p = server.getPlayerList().getPlayers().getFirst();
            var pos = new BlockPos.MutableBlockPos();
            for (int z = -6; z <= distance + 6; z++)
                for (int x = -width; x <= width; x++)
                    for (int y = -1; y <= height; y++) {
                        boolean wall = z == -6 || z == distance + 6 || Math.abs(x) == width || y == -1
                                || y == height || gate == Passage.LOW && z >= 80 && z <= 82 && y >= 8
                                || gate == Passage.BENDS && z >= 40 && z <= 122 && z % 40 <= 2
                                        && Math.abs(x - (z / 40 == 2 ? -16 : 16)) > 9;
                        level.setBlock(pos.set(x, 64 + y, z),
                                (wall ? Blocks.STONE : Blocks.AIR).defaultBlockState(), 2);
                    }
            p.setGameMode(GameType.SURVIVAL);
            p.teleportTo(level, .5, 64, .5, Set.of(), 0, 0, false);
            p.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
            var stack = new ItemStack(Items.FIREWORK_ROCKET, stock);
            stack.set(DataComponents.FIREWORKS, new Fireworks(1, List.of()));
            if (mixed) {
                var longer = stack.copy();
                longer.set(DataComponents.FIREWORKS, new Fireworks(3, List.of()));
                p.setItemSlot(EquipmentSlot.MAINHAND, longer);
                p.getInventory().setItem(9, stack);
            } else p.setItemSlot(EquipmentSlot.MAINHAND, stack);
        });
        world.getConnection().waitForClientboundPackets();
        ctx.waitFor(mc -> mc.level != null && mc.level.dimension() == dimension && mc.player != null
                && mc.player.onGround() && mc.player.distanceToSqr(.5, 64, .5) < .001
                && mc.level.getBlockState(new BlockPos(0, 63, 160)).is(Blocks.STONE)
                && mc.level.getBlockState(new BlockPos(0, 64 + height, 0)).is(Blocks.STONE)
                && mc.level.getBlockState(new BlockPos(0, 64 + Math.min(8, height - 1), 80))
                        .is(Blocks.STONE) == (gate != Passage.OPEN)
                && mc.level.getBlockState(new BlockPos(0, 66, 40)).is(Blocks.STONE)
                        == (gate == Passage.BENDS),
                600);
        ctx.waitTicks(20);
    }

    private static String flyEnclosure(ClientGameTestContext ctx, int goal, int stock) throws java.io.IOException {
        ctx.runOnClient(mc -> mc.getConnection().sendCommand("et plan 0 64 " + goal + " " + stock));
        preview(ctx);
        ctx.runOnClient(mc -> mc.getConnection().sendCommand("et start"));
        ctx.waitFor(mc -> Elytraverse.lastResult != null, 900);
        require(ctx, "SUCCESS");
        var dir = ctx.computeOnClient(mc -> Elytraverse.lastDirectory);
        ctx.waitFor(mc -> dir.equals(Journal.latest), 120);
        return Files.readString(dir.resolve("selected.flight"));
    }

    private static void enclosure(ClientGameTestContext ctx, TestSingleplayerContext world,
            boolean nether, int height, Passage gate) {
        enclosureRoom(ctx, world, nether, height, gate, 160, 4);
        try {
            var recording = flyEnclosure(ctx, 160, 4);
            var end = CruiseAudit.check(recording, 1);
            if (end.result() != Replay.Result.SUCCESS || !"1111".equals(CruiseAudit.levels(recording))
                    || (height == 24 && gate == Passage.OPEN && end.requested() != 1))
                throw new AssertionError(end);
            if (height == 6) ctx.runOnClient(mc -> {
                var inv = mc.player.getInventory();
                if (Controls.level(inv.getSelectedItem()) != 3 || inv.getSelectedItem().getCount() != 4
                        || inv.getItem(9).getCount() != 4 - end.requested())
                    throw new AssertionError("tier priority or slot restore");
            });
            System.out.println("ENCLOSURE " + (nether ? Level.NETHER : Level.OVERWORLD)
                    + " height=" + height + " gate=" + gate
                    + " ticks=" + end.tick() + " rockets=" + end.requested());
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    // A single continuous world, with no teleport, refill or injected hints between legs.
    private static void enclosureReturn(ClientGameTestContext ctx, TestSingleplayerContext world) {
        enclosureRoom(ctx, world, true, 24, Passage.OPEN, 360, 16);
        for (int goal : new int[] {360, 0}) {
            try {
                var recording = flyEnclosure(ctx, goal, 8);
                var end = CruiseAudit.check(recording, 1);
                if (end.result() != Replay.Result.SUCCESS || Math.abs(end.position().z() - goal - .5) > .6)
                    throw new AssertionError("enclosed round trip " + end);
                var events = Files.readString(ctx.computeOnClient(mc -> Elytraverse.lastDirectory.resolve("events.jsonl")));
                if (!events.contains("\"event\":\"routeLearned\""))
                    throw new AssertionError("ordinary enclosed flight did not learn a route");
                if (goal == 0) {
                    if (!events.contains("\"cache\":\"REVERSE\"") && !events.contains("\"cache\":\"NEARBY_REVERSE\""))
                        throw new AssertionError("return departure missed its outbound route");
                    // A seed prediction can also supply updates. Require a recorded update
                    // on the same tick as an actual mid-flight reverse cache hit.
                    var hit = events.lines().filter(line -> line.contains("\"event\":\"rollingHints\"")
                                    && line.contains("\"source\":\"NEARBY_REVERSE\""))
                            .findFirst().orElseThrow(() -> new AssertionError("missing rolling return hint"));
                    int tick = com.google.gson.JsonParser.parseString(hit).getAsJsonObject().get("tick").getAsInt();
                    if (!recording.contains("# rolling " + tick + " "))
                        throw new AssertionError("unrecorded return hint at " + tick);
                }
                System.out.println("ENCLOSURE RETURN goal=" + goal + " ticks=" + end.tick()
                        + " rockets=" + end.requested());
            } catch (java.io.IOException e) {
                throw new AssertionError(e);
            }
        }
    }

    private record Ridge(
            int center, int width, int first, int last, int top, int roof, int tier, int stock) {}

    // Keep the single-rocket passage outside the walls of the two high climbs.
    private static void ridge(ClientGameTestContext ctx, TestSingleplayerContext world, Ridge r) {
        boolean covered = r.roof > 0;
        int center = r.center;
        int lead = r.first == r.last ? 50 : 18;
        int tail = r.first == r.last ? 30 : 18;
        world.getServer()
                .runOnServer(
                        server -> {
                            var p = server.getPlayerList().getPlayers().getFirst();
                            var level = server.overworld();
                            var stone = Blocks.STONE.defaultBlockState();
                            for (int z : new int[] {0, -160})
                                for (int x = -2; x <= 2; x++)
                                    for (int j = -2; j <= 2; j++)
                                        level.setBlock(
                                                new BlockPos(center + x, 159, z + j), stone, 2);
                            for (int x = center - r.width; x <= center + r.width; x++)
                                for (int z = -r.last; z <= -r.first; z++)
                                    for (int y = 155; y <= r.top; y++)
                                        level.setBlock(new BlockPos(x, y, z), stone, 2);
                            if (covered)
                                for (int x = center - r.width; x <= center + r.width; x++)
                                    for (int z = -r.last - tail; z <= -r.first + lead; z++)
                                        level.setBlock(new BlockPos(x, r.roof, z), stone, 2);
                            p.setGameMode(GameType.SURVIVAL);
                            p.teleportTo(center + .5, 160, .5);
                            p.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
                            var stack = new ItemStack(Items.FIREWORK_ROCKET, r.stock);
                            stack.set(DataComponents.FIREWORKS, new Fireworks(r.tier, List.of()));
                            p.setItemSlot(EquipmentSlot.MAINHAND, stack);
                        });
        world.getConnection().waitForClientboundPackets();
        ctx.waitTicks(35);
        ctx.waitFor(
                mc ->
                        mc.level
                                        .getBlockState(new BlockPos(center, r.top, -r.first))
                                        .is(Blocks.STONE)
                                && mc.level
                                                .getBlockState(
                                                        new BlockPos(
                                                                center,
                                                                covered ? r.roof : 252,
                                                                -r.first))
                                                .is(Blocks.STONE)
                                        == covered
                                && mc.level
                                        .getBlockState(new BlockPos(center, 159, -160))
                                        .is(Blocks.STONE),
                350);
        ctx.runOnClient(
                mc -> mc.getConnection().sendCommand("et plan " + center + " 160 -160 " + r.stock));
        preview(ctx);
        ctx.runOnClient(mc -> mc.getConnection().sendCommand("et start"));
        ctx.waitFor(mc -> Elytraverse.lastResult != null, 600);
        require(ctx, "SUCCESS");
        var file = ctx.computeOnClient(mc -> Elytraverse.lastDirectory.resolve("selected.flight"));
        ctx.waitFor(mc -> Files.exists(file), 80);
        try {
            var recording = Files.readString(file);
            var flight = Scenario.parse(recording);
            var end = CruiseAudit.check(recording, r.tier);
            if (end.result() != Replay.Result.SUCCESS || end.requested() != (r.stock == 1 ? 1 : 2))
                throw new AssertionError(end);
            var positions = new java.util.ArrayList<Vec>();
            Replay.run(flight, f -> positions.add(f.position()));
            double middleZ = -.5 * (r.first + r.last - 1);
            if (Boolean.getBoolean("elytraverse.relief")) {
                if (!recording.contains("# heights 0 ") || !recording.contains("# heights 6 "))
                    throw new AssertionError("missing terrain scan");
                try {
                    CruiseAudit.check(recording.replaceFirst("(?m)^# heights 6 .*$", ""), r.tier);
                    throw new AssertionError("accepted missing scan");
                } catch (IllegalStateException expected) {
                    if (!expected.getMessage().startsWith("unrecorded height at tick 6 ")) throw expected;
                }
                var middle = positions.stream().filter(p -> Math.abs(p.z() - middleZ) < 1)
                        .findFirst().orElseThrow();
                if (!covered && (r.stock == 1
                        ? Math.abs(middle.x() - center) <= r.width + 1 || middle.y() >= r.top
                        : middle.y() < r.top + 1)) throw new AssertionError("crossing " + middle);
                System.out.println("RELIEF " + r + " " + middle + " rockets=" + end.requested());
            }
            if (covered) {
                // The wall has finite width. Verify passage through the gap, not a detour.
                if (positions.stream()
                        .noneMatch(
                                p ->
                                        Math.abs(p.z() - middleZ) < 1
                                                && Math.abs(p.x() - center) < r.width
                                                && p.y() >= r.top + 1
                                                && p.y() + Terrain.GLIDING <= r.roof))
                    throw new AssertionError("missed opening");
            }
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    // Reuse the same two-ignition ridge and verify the actual stack on both peers.
    private static void creative(ClientGameTestContext ctx, TestSingleplayerContext world) {
        world.getServer().runOnServer(server -> {
            var p = server.getPlayerList().getPlayers().getFirst();
            p.setGameMode(GameType.CREATIVE);
            p.teleportTo(.5, 160, .5);
            p.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
            var single = new ItemStack(Items.FIREWORK_ROCKET);
            single.set(DataComponents.FIREWORKS, new Fireworks(3, List.of()));
            p.getInventory().setItem(0, single);
            p.getInventory().setItem(2, new ItemStack(Items.SNOWBALL, 3));
        });
        world.getConnection().waitForClientboundPackets();
        ctx.waitTicks(35);
        ctx.runOnClient(mc -> {
            var inv = mc.player.getInventory();
            if (!mc.player.hasInfiniteMaterials() || inv.getSelectedSlot() != 0
                    || !RocketSupply.options(inv, 0).isEmpty()) throw new AssertionError("creative setup");
            for (int cap : new int[] {1, 2, -1}) {
                var order = RocketSupply.rolling(RocketSupply.options(inv, cap), cap);
                if (order == null || order.available() != 1
                        || !order.levels().equals("3".repeat(cap < 0 ? RocketSupply.MAX : cap)))
                    throw new AssertionError("creative limit " + cap);
            }
            mc.getConnection().sendCommand("et plan 0 160 -160");
        });
        preview(ctx);
        ctx.runOnClient(mc -> {
            if (!"∞".equals(Elytraverse.active.rocketLimit(RocketSupply.MAX)))
                throw new AssertionError("creative preview limit");
            mc.getConnection().sendCommand("et start");
        });
        ctx.waitFor(mc -> Elytraverse.lastResult != null || mc.player.isFallFlying()
                && Elytraverse.active.current().requested() == 1, 80);
        ctx.getInput().pressKey(InputConstants.KEY_3);
        ctx.waitFor(mc -> Elytraverse.lastResult != null, 600);
        require(ctx, "SUCCESS");
        ctx.waitTicks(6);
        world.getConnection().waitForClientboundPackets();
        ctx.runOnClient(mc -> checkCreative(mc.player.getInventory()));
        world.getServer().runOnServer(server -> {
            var player = server.getPlayerList().getPlayers().getFirst();
            checkCreative(player.getInventory());
            player.setGameMode(GameType.SURVIVAL);
            player.getInventory().setItem(0, ItemStack.EMPTY);
            player.getInventory().setItem(2, ItemStack.EMPTY);
        });
        ctx.getInput().pressKey(InputConstants.KEY_1);
        ctx.waitTicks(4);
        var file = ctx.computeOnClient(mc -> Elytraverse.lastDirectory.resolve("selected.flight"));
        ctx.waitFor(mc -> Files.exists(file), 80);
        try {
            var end = CruiseAudit.check(Files.readString(file), 1);
            if (end.requested() != 2 || end.result() != Replay.Result.SUCCESS)
                throw new AssertionError("creative flight " + end);
            System.out.println("CREATIVE verified one rocket, two ignitions, switched and restored");
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    private static void checkCreative(Inventory inv) {
        if (inv.getSelectedSlot() != 2 || !inv.getSelectedItem().is(Items.SNOWBALL)
                || inv.getSelectedItem().getCount() != 3 || Controls.level(inv.getItem(0)) != 3
                || inv.getItem(0).getCount() != 1)
            throw new AssertionError("creative inventory or selection changed");
    }

    // A refill can move the next authorized rocket to either hand. Allocation
    // must be atomic: a partial match must not rewrite the remaining order.
    private static void stockChecks(Inventory inv) {
        var one = new ItemStack(Items.FIREWORK_ROCKET);
        one.set(DataComponents.FIREWORKS, new Fireworks(1, List.of()));
        var three = one.copyWithCount(3);
        three.set(DataComponents.FIREWORKS, new Fireworks(3, List.of()));
        inv.setItem(0, one);
        inv.setItem(9, one.copyWithCount(2));
        inv.setItem(10, three);
        var supply = RocketSupply.rolling(RocketSupply.options(inv, 5), 5);
        inv.setItem(0, ItemStack.EMPTY);
        inv.setItem(9, ItemStack.EMPTY);
        inv.setItem(Inventory.SLOT_OFFHAND, one.copyWithCount(2));
        if (supply.reconcile(inv)) throw new AssertionError("double counted a merged stack");
        inv.setItem(Inventory.SLOT_OFFHAND, one.copyWithCount(4));
        inv.setItem(10, one.copyWithCount(4));
        if (supply.reconcile(inv)) throw new AssertionError("substituted a different burn");
        inv.setItem(10, three);
        if (!supply.reconcile(inv) || supply.slot() != Inventory.SLOT_OFFHAND
                || !supply.levels().equals("11133") || supply.remaining() != 5)
            throw new AssertionError("refill changed the budget or burn order");
        inv.setItem(Inventory.SLOT_OFFHAND, ItemStack.EMPTY);
        inv.setItem(3, one);
        inv.setItem(12, one.copyWithCount(2));
        if (!supply.reconcile(inv) || supply.slot() != 3 || !supply.reconcile(inv))
            throw new AssertionError("could not split a merged stack");
    }

    // Repeat the two-burn ridge with a hand refill in flight and an armor
    // exchange immediately after verified contact, before the settle timer.
    private static void equipmentChanges(ClientGameTestContext ctx, TestSingleplayerContext world) {
        ctx.runOnClient(mc -> stockChecks(new Inventory(mc.player, new net.minecraft.world.entity.EntityEquipment())));
        world.getServer().runOnServer(server -> {
            var p = server.getPlayerList().getPlayers().getFirst();
            p.teleportTo(.5, 160, .5);
            p.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
            var single = new ItemStack(Items.FIREWORK_ROCKET);
            single.set(DataComponents.FIREWORKS, new Fireworks(3, List.of()));
            p.setItemSlot(EquipmentSlot.MAINHAND, single);
            p.getInventory().setItem(9, single.copyWithCount(31));
            p.getInventory().setItem(4, new ItemStack(Items.DIAMOND_CHESTPLATE));
        });
        world.getConnection().waitForClientboundPackets();
        ctx.waitTicks(35);
        ctx.runOnClient(mc -> {
            Settings.INSTANCE.cap = -1;
            Elytraverse.depart(mc, new Place("Equipment", 0, 160, -160, 0, null));
        });
        ctx.waitFor(mc -> Elytraverse.lastResult != null
                || mc.player.isFallFlying() && mc.player.getMainHandItem().isEmpty(), 400);
        world.getServer().runOnServer(server -> {
            var p = server.getPlayerList().getPlayers().getFirst();
            p.setItemSlot(EquipmentSlot.OFFHAND, p.getInventory().removeItemNoUpdate(9));
        });
        ctx.waitFor(mc -> Elytraverse.lastResult != null
                || Elytraverse.active.current().mode() == Scenario.Mode.LANDING, 600);
        ctx.runOnClient(mc -> {
            if (Elytraverse.lastResult != null) throw new AssertionError(Elytraverse.lastResult);
            var inv = mc.player.getInventory();
            int slot = EquipmentSlot.CHEST.getIndex(Inventory.INVENTORY_SIZE);
            Game.swap(mc, mc.player.inventoryMenu.findSlot(inv, slot).orElseThrow(), 4);
        });
        ctx.waitFor(mc -> Elytraverse.lastResult != null, 100);
        require(ctx, "SUCCESS");
        world.getConnection().waitForClientboundPackets();
        ctx.runOnClient(mc -> checkEquipment(mc.player.getInventory()));
        world.getServer().runOnServer(server -> {
            var inv = server.getPlayerList().getPlayers().getFirst().getInventory();
            checkEquipment(inv);
            inv.setItem(4, ItemStack.EMPTY);
            inv.setItem(Inventory.SLOT_OFFHAND, ItemStack.EMPTY);
        });
        System.out.println("REFILL AND ARMOR VERIFIED");
    }

    private static void checkEquipment(Inventory inv) {
        if (!inv.player.getItemBySlot(EquipmentSlot.CHEST).is(Items.DIAMOND_CHESTPLATE)
                || !inv.getItem(4).is(Items.ELYTRA) || !inv.getItem(9).isEmpty()
                || !inv.getSelectedItem().isEmpty() || inv.getSelectedSlot() != 0
                || Controls.level(inv.player.getOffhandItem()) != 3 || inv.player.getOffhandItem().getCount() != 30)
            throw new AssertionError("unexpected equipment after landing");
    }

    // The first stack runs out before the climb. Try a same-tier reserve in
    // the backpack and a different burn window in the off hand.
    private static void resupply(
            ClientGameTestContext ctx, TestSingleplayerContext world, int source, int first) {
        String order = first + "3".repeat(64);
        world.getServer()
                .runOnServer(
                        server -> {
                            var p = server.getPlayerList().getPlayers().getFirst();
                            p.teleportTo(.5, 160, .5);
                            var worn = new ItemStack(Items.ELYTRA);
                            worn.setDamageValue(worn.getMaxDamage() - WingSupply.CHANGE_AT - 1);
                            p.setItemSlot(EquipmentSlot.CHEST, worn);
                            var inv = p.getInventory();
                            if (inv.getSelectedSlot() != 0) throw new AssertionError("initial slot");
                            var rockets = new ItemStack(Items.FIREWORK_ROCKET, 64);
                            rockets.set(DataComponents.FIREWORKS, new Fireworks(3, List.of()));
                            for (int i = 0; i < Inventory.INVENTORY_SIZE; i++)
                                inv.setItem(i, new ItemStack(Items.STONE, 64));
                            var single = rockets.copyWithCount(1);
                            single.set(DataComponents.FIREWORKS, new Fireworks(first, List.of()));
                            inv.setItem(0, single);
                            inv.setItem(source, rockets);
                            inv.setItem(2, new ItemStack(Items.SNOWBALL, 3));
                            inv.setItem(spareSlot(source), new ItemStack(Items.ELYTRA));
                        });
        world.getConnection().waitForClientboundPackets();
        ctx.waitTicks(35);
        ctx.runOnClient(
                mc -> {
                    var settings = Settings.INSTANCE;
                    settings.cap = -1;
                    settings.restore = true;
                    var inv = mc.player.getInventory();
                    if (!RocketSupply.options(inv, 0).isEmpty())
                        throw new AssertionError("glide budget");
                    for (int cap : new int[] {-1, 64, 70}) {
                        var supply = RocketSupply.rolling(RocketSupply.options(inv, cap), cap);
                        if (supply == null
                                || supply.available() != 65
                                || !order.substring(0, cap == 64 ? 64 : 65).equals(supply.levels()))
                            throw new AssertionError("mixed inventory or cap");
                    }
                    if (source == Inventory.SLOT_OFFHAND)
                        mc.getConnection().sendCommand("et plan 0 160 -160 70");
                    else Elytraverse.choose(mc, new Place("Refill", 0, 160, -160, 0, null), null);
                });
        if (source == Inventory.SLOT_OFFHAND) {
            preview(ctx);
            ctx.runOnClient(mc -> mc.getConnection().sendCommand("et start"));
        }
        ctx.waitFor(
                mc ->
                        Elytraverse.lastResult != null
                                || mc.player.isFallFlying()
                                        && mc.player.getInventory().getItem(0).isEmpty(),
                400);
        ctx.getInput().pressKey(InputConstants.KEY_3);
        // Refill the vacated slot before the second ignition. No spare slot
        // may be assumed or used to put the player's held item aside.
        world.getServer()
                .runOnServer(
                        server ->
                                server.getPlayerList().getPlayers().getFirst().getInventory()
                                        .setItem(0, new ItemStack(Items.STONE, 64)));
        world.getConnection().waitForClientboundPackets();
        ctx.waitTicks(4);
        ctx.runOnClient(
                mc -> {
                    if (!mc.player.isFallFlying() || Elytraverse.active == null)
                        throw new AssertionError("lost flight on manual slot change");
                    verifyInventory(mc.player.getInventory(), source, 64);
                });
        ctx.waitFor(mc -> Elytraverse.lastResult != null, 600);
        require(ctx, "SUCCESS");
        world.getConnection().waitForClientboundPackets();
        ctx.runOnClient(mc -> verifyInventory(mc.player.getInventory(), source, 63));
        world.getServer()
                .runOnServer(
                        server -> {
                            var inv = server.getPlayerList().getPlayers().getFirst().getInventory();
                            verifyInventory(inv, source, 63);
                            for (int i = 0; i < Inventory.INVENTORY_SIZE; i++)
                                inv.setItem(i, ItemStack.EMPTY);
                            inv.setItem(Inventory.SLOT_OFFHAND, ItemStack.EMPTY);
                        });
        ctx.getInput().pressKey(InputConstants.KEY_1);
        ctx.waitTicks(4);
        var file = ctx.computeOnClient(mc -> Elytraverse.lastDirectory.resolve("selected.flight"));
        ctx.waitFor(mc -> Files.exists(file), 80);
        try {
            var recording = Files.readString(file);
            var flight = Scenario.parse(recording);
            var end = CruiseAudit.check(recording, first);
            if (!order.equals(CruiseAudit.levels(recording))
                    || flight.gear().rockets() != 65
                    || flight.limits().rockets() != 65
                    || end.requested() != 2
                    || end.result() != Replay.Result.SUCCESS)
                throw new AssertionError("inventory budget " + end);
            System.out.println("RESUPPLY VERIFIED 65 -> 63, source " + source);
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    private static int spareSlot(int source) {
        return source == Inventory.SLOT_OFFHAND ? 1 : Inventory.INVENTORY_SIZE - 1;
    }

    private static void verifyInventory(Inventory inv, int source, int remaining) {
        if (inv.getSelectedSlot() != 2
                || !inv.getSelectedItem().is(Items.SNOWBALL)
                || inv.getSelectedItem().getCount() != 3
                || Controls.level(inv.getItem(source)) != 3
                || inv.getItem(source).getCount() != remaining)
            throw new AssertionError("wrong inventory or selection, expected " + remaining);
        var stored = inv.getItem(spareSlot(source));
        var worn = inv.player.getItemBySlot(EquipmentSlot.CHEST);
        if (!stored.is(Items.ELYTRA) || !worn.is(Items.ELYTRA)
                || remaining == 63 && (stored.getMaxDamage() - stored.getDamageValue() != WingSupply.CHANGE_AT
                        || worn.getMaxDamage() - worn.getDamageValue() < 400))
            throw new AssertionError("wrong equipment " + stored + " " + worn);
        for (int i = 0; i < Inventory.INVENTORY_SIZE; i++)
            if (i != 2 && i != source && i != spareSlot(source)
                    && (!inv.getItem(i).is(Items.STONE) || inv.getItem(i).getCount() != 64))
                throw new AssertionError("unrelated slot changed " + i);
    }

    static void verifyPause(ClientGameTestContext ctx) {
        ctx.waitFor(mc -> mc.isPaused() && mc.getSingleplayerServer().isPaused(), 30);
        record State(int client, int server, Vec position, Vec velocity, int count) {
            static State capture(net.minecraft.client.Minecraft mc) {
                return new State(
                        mc.player.tickCount,
                        mc.getSingleplayerServer().getTickCount(),
                        Controls.position(mc.player),
                        Controls.velocity(mc.player),
                        mc.player.getMainHandItem().getCount());
            }
        }
        ctx.waitTicks(3);
        var frozen = ctx.computeOnClient(State::capture);
        ctx.waitTicks(40);
        if (ctx.computeOnClient(mc -> "DIVERTED".equals(Elytraverse.lastResult))) {
            var dir = ctx.computeOnClient(mc -> Elytraverse.lastDirectory);
            var file = dir.resolve("diversion.flight");
            ctx.waitFor(mc -> Files.exists(file), 80);
            try {
                var input = Scenario.parse(Files.readString(file));
                var end = CruiseAudit.check(input, 1);
                var prefix = CruiseAudit.check(Files.readString(dir.resolve("partial.flight")), 1);
                if (end.result() != Replay.Result.SUCCESS
                        || end.requested() != 0
                        || prefix.result() != Replay.Result.RUNNING
                        || Guidance.dist(prefix.position(), input.start().position()) > Guidance.EPS
                        || Guidance.dist(prefix.velocity(), input.start().velocity()) > Guidance.NOISE
                        || Files.exists(dir.resolve("selected.flight"))
                        || input.target().outside(frozen.position())
                        || !FlightMonitor.atLandingHeight(frozen.position().y(), input.target().center().y()))
                    throw new AssertionError("invalid diversion");
            } catch (java.io.IOException e) {
                throw new AssertionError(e);
            }
        }
        ctx.runOnClient(
                mc -> {
                    if (!mc.isPaused()
                            || !mc.getSingleplayerServer().isPaused()
                            || mc.player.onGround() != "DIVERTED".equals(Elytraverse.lastResult)
                            || Elytraverse.ready()
                            || !frozen.equals(State.capture(mc)))
                        throw new AssertionError("unsafe pause");
                    System.out.println("PAUSE VERIFIED " + frozen);
                    mc.gui.setScreen(null);
                });
        ctx.waitTicks(6);
        ctx.runOnClient(
                mc -> {
                    if (mc.isPaused()
                            || mc.player.tickCount <= frozen.client()
                            || Elytraverse.ready()
                            || mc.player.getMainHandItem().getCount() != frozen.count())
                        throw new AssertionError("unexpected automatic resume");
                });
    }

    private static void require(ClientGameTestContext ctx, String result) {
        ctx.runOnClient(
                mc -> {
                    System.out.println(
                            "Elytraverse result "
                                    + Elytraverse.lastResult
                                    + " "
                                    + Elytraverse.lastDirectory.getFileName());
                    if (!result.equals(Elytraverse.lastResult))
                        throw new AssertionError(
                                "Expected " + result + ", got " + Elytraverse.lastResult);
                });
    }

    private static void preview(ClientGameTestContext ctx) {
        ctx.waitFor(mc -> Elytraverse.ready() || Elytraverse.lastResult != null, 400);
        ctx.waitTicks(6);
        ctx.runOnClient(
                mc -> {
                    if (!Elytraverse.ready())
                        throw new AssertionError("Preview failed " + Elytraverse.lastResult);
                });
    }
}
