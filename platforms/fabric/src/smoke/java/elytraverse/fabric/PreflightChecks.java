package elytraverse.fabric;

import elytraverse.client.Place;
import elytraverse.client.Preflight;
import elytraverse.core.CruiseAudit;
import elytraverse.core.Guidance;
import elytraverse.core.Physics;
import elytraverse.core.Replay;
import elytraverse.core.Scenario;
import elytraverse.core.Terrain;
import elytraverse.core.Vec;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;

import static elytraverse.fabric.Elytraverse.*;

final class PreflightChecks {
    private static final int X = 128;

    static void run(ClientGameTestContext ctx, TestSingleplayerContext world) {
        world.getServer().runOnServer(server -> {
            var p = server.getPlayerList().getPlayers().getFirst();
            var level = server.overworld();
            var stone = Blocks.STONE.defaultBlockState();
            for (int x = X - 6; x <= X + 6; x++)
                for (int z = -6; z <= 106; z++) level.setBlock(new BlockPos(x, 189, z), stone, 2);
            level.setBlock(new BlockPos(X, 194, 32), stone, 2);
            level.setBlock(new BlockPos(X, 317, 0), stone, 2);
            level.setBlock(new BlockPos(X, 317, 100), stone, 2);
            level.setBlock(new BlockPos(X + 4, 311, 0), Blocks.OAK_FENCE.defaultBlockState(), 2);
            level.setBlock(new BlockPos(X + 4, 319, 0), Blocks.OAK_FENCE.defaultBlockState(), 2);
            p.setGameMode(GameType.SURVIVAL);
            p.teleportTo(X + .5, 190, .5);
            for (var effect : List.of(MobEffects.NIGHT_VISION, MobEffects.HASTE, MobEffects.RESISTANCE,
                    MobEffects.FIRE_RESISTANCE, MobEffects.STRENGTH, MobEffects.REGENERATION,
                    MobEffects.WATER_BREATHING, MobEffects.INVISIBILITY, MobEffects.SPEED, MobEffects.SLOWNESS,
                    MobEffects.WITHER))
                p.addEffect(new MobEffectInstance(effect, 1199));
            p.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
            p.getInventory().setItem(9, new ItemStack(Items.ELYTRA));
            p.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.FIREWORK_ROCKET));
        });
        world.getConnection().waitForClientboundPackets();
        ctx.waitFor(mc -> mc.player.onGround() && mc.player.getY() == 190
                && mc.player.getActiveEffects().size() == 11 && mc.player.hasEffect(MobEffects.WITHER)
                && mc.player.getInventory().getItem(9).is(Items.ELYTRA)
                && mc.level.getBlockState(new BlockPos(X, 317, 100)).is(Blocks.STONE), 300);
        ctx.runOnClient(PreflightChecks::bounds);
        countdown(ctx, world);
        jumpBoost(ctx, world);
        slowFalling(ctx, world, 80);
        slowFalling(ctx, world, 1200);
        glide(ctx, world);
        world.getServer().runOnServer(server -> server.getPlayerList().getPlayers().getFirst().removeAllEffects());
        ctx.waitFor(mc -> mc.player.getActiveEffects().isEmpty(), 40);
    }

    private static void bounds(Minecraft mc) {
        var start = new Scenario.Start(Scenario.Mode.GROUND, new Vec(X + .5, 318, .5),
                Vec.ZERO, new Physics.Look(0, 0));
        var goal = new Place("Summit", X, 318, 100, 0, null).target();
        var gear = new Scenario.Gear(432, 1, 0);
        var live = new Survey(mc.level, start, goal, gear, 1, true);
        var probe = Preflight.plan(live, live.freeze(), "1", null);
        if (!probe.status().equals("PREFIX")
                || live.read(new Terrain.Cell(X + 4, 320, 0)).shape() != Terrain.Shape.PARTIAL
                || live.read(new Terrain.Cell(X, 321, 0)).shape() != Terrain.Shape.AIR
                || live.read(new Terrain.Cell(X + 10000, 321, 0)).shape() != Terrain.Shape.UNKNOWN)
            throw new AssertionError("build height preflight " + probe.status());

        var perch = new Scenario.Target("pad", start.position(), .6, 0);
        var snapshot = new Survey(mc.level, start, perch, gear, 1, false);
        while (!snapshot.scan()) {
            // Finish the small snapshot in one client callback.
        }
        var fence = new BlockPos(X + 4, 311, 0);
        var cell = new Terrain.Cell(X + 4, 312, 0);
        var upper = snapshot.read(cell);
        if (upper.shape() != Terrain.Shape.PARTIAL || !snapshot.intersects(fence)
                || snapshot.intersects(fence.below())
                || snapshot.freeze().edits().get(0).stream()
                        .noneMatch(e -> e.box().contains(cell) && e.block().equals(upper)))
            throw new AssertionError("lost fence crossing the snapshot floor");
        System.out.println("PREFLIGHT BOUNDS VERIFIED");
    }

    private static void countdown(ClientGameTestContext ctx, TestSingleplayerContext world) {
        var place = new Place("Countdown", X, 190, 100, 0, null);
        ctx.runOnClient(mc -> {
            depart(mc, place);
            if (!"ACTIVE_EFFECT".equals(lastResult) || active != null || !mc.player.onGround()
                    || !FlightEffects.blockers(mc.player).equals(MobEffects.WITHER.value().getDisplayName().getString()))
                throw new AssertionError("expected only Wither to prevent launch " + lastResult);
        });
        world.getServer().runOnServer(server ->
                server.getPlayerList().getPlayers().getFirst().removeEffect(MobEffects.WITHER));
        ctx.waitFor(mc -> !mc.player.hasEffect(MobEffects.WITHER) && mc.player.getActiveEffects().size() == 10, 40);
        preview(ctx, place);
        System.out.println("PREFLIGHT ACTIVE_EFFECT VERIFIED");
        // The new overhang leaves a legal jump but the detour exceeds one rocket.
        var roof = new BlockPos(X, 194, 0);
        world.getServer().runOnServer(server ->
                server.overworld().setBlockAndUpdate(roof, Blocks.STONE.defaultBlockState()));
        ctx.waitFor(mc -> mc.level.getBlockState(roof).is(Blocks.STONE), 40);
        ctx.runOnClient(mc -> active.launchAt = mc.player.tickCount);
        ctx.waitFor(mc -> lastResult != null || !mc.player.onGround(), 50);
        ctx.runOnClient(mc -> {
            if (!"PLAN_ESTIMATE_SPENT".equals(lastResult) || !mc.player.onGround()
                    || !mc.player.getItemBySlot(EquipmentSlot.CHEST).is(Items.IRON_CHESTPLATE)
                    || !mc.player.getInventory().getItem(9).is(Items.ELYTRA)
                    || !mc.player.getMainHandItem().is(Items.FIREWORK_ROCKET))
                throw new AssertionError("stale countdown " + lastResult);
        });
        var dir = ctx.computeOnClient(mc -> lastDirectory);
        ctx.waitFor(mc -> Files.exists(dir.resolve("summary.json")), 80);
        try {
            var view = Scenario.parseTask(Files.readString(dir.resolve("departure.view")));
            var cell = new Terrain.Cell(X, 194, 0);
            if (view.edits().get(0).stream().noneMatch(e ->
                    e.box().contains(cell) && e.block().shape() == Terrain.Shape.SOLID))
                throw new AssertionError("countdown recorded the stale departure");
        } catch (IOException ex) {
            throw new AssertionError(ex);
        }
        System.out.println("PREFLIGHT COUNTDOWN VERIFIED");
    }

    private static void preview(ClientGameTestContext ctx, Place place) {
        ctx.runOnClient(mc -> {
            mc.player.setYRot(0);
            mc.player.setXRot(0);
            var settings = Settings.INSTANCE;
            int delay = settings.delay, cap = settings.cap;
            settings.delay = 200;
            settings.cap = 1;
            try {
                depart(mc, place);
            } finally {
                settings.delay = delay;
                settings.cap = cap;
            }
        });
        ctx.waitFor(mc -> ready() || lastResult != null, 150);
        ctx.runOnClient(mc -> {
            if (!ready() || active.flying()) throw new AssertionError("expected countdown " + lastResult);
        });
    }

    // Replace a verified normal jump during countdown, then lose the effect after deployment.
    private static void jumpBoost(ClientGameTestContext ctx, TestSingleplayerContext world) {
        var roof = new BlockPos(X, 194, 0);
        var overhang = new BlockPos(X, 194, 32);
        world.getServer().runOnServer(server -> {
            server.overworld().setBlockAndUpdate(roof, Blocks.AIR.defaultBlockState());
            server.overworld().setBlockAndUpdate(overhang, Blocks.AIR.defaultBlockState());
        });
        ctx.waitFor(mc -> mc.level.getBlockState(roof).isAir() && mc.level.getBlockState(overhang).isAir(), 40);
        preview(ctx, new Place("Jump", X, 190, 100, 0, null));
        ctx.runOnClient(mc -> {
            if (active.task.start().jumpPower() != Physics.DEFAULT_JUMP_POWER)
                throw new AssertionError("expected an ordinary jump");
        });
        world.getServer().runOnServer(server -> server.getPlayerList().getPlayers().getFirst()
                .addEffect(new MobEffectInstance(MobEffects.JUMP_BOOST, 1200, 1)));
        ctx.waitFor(mc -> mc.player.hasEffect(MobEffects.JUMP_BOOST), 40);
        ctx.runOnClient(mc -> active.launchAt = mc.player.tickCount);
        ctx.waitFor(mc -> lastResult != null || mc.player.isFallFlying(), 60);
        ctx.runOnClient(mc -> {
            if (active == null || !active.flying() || active.task.start().jumpPower() != .42f + .2f)
                throw new AssertionError("stale jump power " + lastResult);
        });
        world.getServer().runOnServer(server ->
                server.getPlayerList().getPlayers().getFirst().removeEffect(MobEffects.JUMP_BOOST));
        ctx.waitFor(mc -> !mc.player.hasEffect(MobEffects.JUMP_BOOST), 40);
        var start = arrival(ctx);
        if (start.jumpPower() != .42f + .2f) throw new AssertionError("lost jump power");
        System.out.println("PREFLIGHT JUMP_BOOST VERIFIED");
    }

    private static void slowFalling(ClientGameTestContext ctx, TestSingleplayerContext world, int duration) {
        world.getServer().runOnServer(server -> {
            var p = server.getPlayerList().getPlayers().getFirst();
            p.teleportTo(X + .5, 190, .5);
            p.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.FIREWORK_ROCKET));
            p.addEffect(new MobEffectInstance(MobEffects.SLOW_FALLING, duration));
        });
        world.getConnection().waitForClientboundPackets();
        ctx.waitFor(mc -> mc.player.onGround() && mc.player.getZ() == .5
                && mc.player.hasEffect(MobEffects.SLOW_FALLING)
                && mc.player.getMainHandItem().is(Items.FIREWORK_ROCKET), 100);
        preview(ctx, new Place("Slow Falling", X, 190, 100, 0, null));
        // Shorten the countdown after preflight so the expiry must move with it.
        ctx.runOnClient(mc -> active.launchAt = mc.player.tickCount + 3);
        boolean expires = duration == 80;
        if (!expires) {
            // Refresh while a rocket is burning. Replanning must preserve its remaining thrust.
            ctx.waitFor(mc -> lastResult != null || mc.player.getZ() > 6, 80);
            world.getServer().runOnServer(server -> server.getPlayerList().getPlayers().getFirst()
                    .addEffect(new MobEffectInstance(MobEffects.SLOW_FALLING, 1600)));
            ctx.waitFor(mc -> FlightEffects.slowFallingTicks(mc.player) > duration, 30);
        }
        var start = arrival(ctx);
        ctx.runOnClient(mc -> {
            if (start.slowFallingTicks() < duration - 30 || start.slowFallingTicks() >= duration
                    || mc.player.hasEffect(MobEffects.SLOW_FALLING) == expires)
                throw new AssertionError("stale slow falling duration " + start);
        });
        if (!expires) {
            world.getServer().runOnServer(server ->
                    server.getPlayerList().getPlayers().getFirst().removeEffect(MobEffects.SLOW_FALLING));
            ctx.waitFor(mc -> !mc.player.hasEffect(MobEffects.SLOW_FALLING), 40);
        }
        System.out.println("PREFLIGHT SLOW_FALLING VERIFIED " + duration);
    }

    private static Scenario.Start arrival(ClientGameTestContext ctx) {
        ctx.waitFor(mc -> lastResult != null, 550);
        var dir = ctx.computeOnClient(mc -> {
            if (!"SUCCESS".equals(lastResult) || !mc.player.onGround())
                throw new AssertionError("effect arrival " + lastResult);
            return lastDirectory;
        });
        ctx.waitFor(mc -> Files.exists(dir.resolve("summary.json")), 80);
        try {
            var view = Scenario.parseTask(Files.readString(dir.resolve("departure.view")));
            String text = Files.readString(dir.resolve("selected.flight"));
            var recorded = Scenario.parse(text);
            if (view.start().slowFallingTicks() > 1000 && recorded.slowFallingUpdates().isEmpty())
                throw new AssertionError("lost mid-flight renewal");
            if (!view.start().equals(recorded.start())
                    || CruiseAudit.check(text, 1).result() != Replay.Result.SUCCESS
                    || Replay.run(recorded, frame -> {}).result() != Replay.Result.SUCCESS)
                throw new AssertionError("departure did not replay");
            return view.start();
        } catch (IOException ex) {
            throw new AssertionError(ex);
        }
    }

    private static void wall(TestSingleplayerContext world, boolean closed) {
        world.getServer().runOnServer(server -> {
            var state = (closed ? Blocks.STONE : Blocks.AIR).defaultBlockState();
            for (int x = X - 24; x <= X + 24; x++)
                for (int y = 195; y <= 278; y++)
                    server.overworld().setBlock(new BlockPos(x, y, 50), state, 2);
        });
    }

    private static void glide(ClientGameTestContext ctx, TestSingleplayerContext world) {
        var perch = new BlockPos(X, 245, 0);
        var pad = new BlockPos(X, 211, 99);
        var obstacle = new BlockPos(X, 240, 50);
        var place = new Place("Missing support", X, 212, 100, 0, null);
        wall(world, true);
        world.getServer().runOnServer(server -> {
            var p = server.getPlayerList().getPlayers().getFirst();
            server.overworld().setBlockAndUpdate(perch, Blocks.STONE.defaultBlockState());
            server.overworld().setBlockAndUpdate(pad, Blocks.STONE.defaultBlockState());
            p.getInventory().setItem(9, ItemStack.EMPTY);
            p.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
            p.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.FIREWORK_ROCKET));
            p.teleportTo(X + .5, 246, .5);
        });
        ctx.waitFor(mc -> mc.player.onGround() && mc.player.getY() == 246 && WingSupply.wearing(mc.player)
                && mc.level.getBlockState(pad).is(Blocks.STONE)
                && mc.level.getBlockState(obstacle).is(Blocks.STONE), 120);
        world.getServer().runOnServer(server ->
                server.overworld().setBlockAndUpdate(perch, Blocks.AIR.defaultBlockState()));
        ctx.waitFor(mc -> !mc.player.onGround() && mc.player.getDeltaMovement().y < 0, 40);
        ctx.getInput().holdKey(InputConstants.KEY_SPACE);
        ctx.waitTicks(2);
        ctx.getInput().releaseKey(InputConstants.KEY_SPACE);
        ctx.waitFor(mc -> mc.player.isFallFlying(), 40);
        ctx.runOnClient(mc -> {
            mc.player.setPos(X + .5, 246, .5);
            mc.player.setYRot(0);
            mc.player.setXRot(0);
            mc.player.setDeltaMovement(0, -.15, .9);
        });
        ctx.waitFor(mc -> GlideWatch.ready(mc.player), 12);
        ctx.runOnClient(mc -> chooseGlide(mc, place));
        ctx.waitFor(mc -> lastResult != null || active != null && active.flying(), 12);
        ctx.runOnClient(mc -> {
            if (!"PLAN_TARGET_SUPPORT".equals(lastResult) || active != null || !mc.player.isFallFlying())
                throw new AssertionError("accepted blocked unpowered alternative " + lastResult);
        });
        wall(world, false);
        ctx.waitFor(mc -> mc.level.getBlockState(obstacle).isAir() && GlideWatch.ready(mc.player), 30);
        ctx.runOnClient(mc -> chooseGlide(mc, place));
        ctx.waitFor(mc -> active != null && active.flying(), 12);
        world.getServer().runOnServer(server ->
                server.getPlayerList().getPlayers().getFirst().removeEffect(MobEffects.SPEED));
        ctx.waitFor(mc -> !mc.player.hasEffect(MobEffects.SPEED), 40);
        ctx.waitFor(mc -> lastResult != null, 450);
        var file = ctx.computeOnClient(mc -> {
            if (!"DIVERTED".equals(lastResult))
                throw new AssertionError("failed unpowered alternative " + lastResult);
            return lastDirectory.resolve("diversion.flight");
        });
        ctx.waitFor(mc -> mc.isPaused() && Files.exists(file.resolveSibling("summary.json")), 80);
        Replay.Frame end;
        try {
            var original = Scenario.parseTask(Files.readString(file.resolveSibling("departure.view")));
            var flight = Scenario.parse(Files.readString(file));
            if (!original.target().equals(place.target()) || !flight.target().surface().equals("alternate")
                    || !flight.target().center().equals(new Vec(X + .5, 212, 99.5)))
                throw new AssertionError("lost requested or alternate landing site");
            end = CruiseAudit.check(flight, 1);
        } catch (IOException ex) {
            throw new AssertionError(ex);
        }
        ctx.runOnClient(mc -> {
            if (end.result() != Replay.Result.SUCCESS || end.requested() != 0
                    || Guidance.dist(end.position(), Controls.position(mc.player)) > Guidance.EPS
                    || !mc.player.onGround()
                    || !mc.player.blockPosition().equals(pad.above())
                    || !mc.player.getMainHandItem().is(Items.FIREWORK_ROCKET))
                throw new AssertionError("unconfirmed unpowered landing " + end);
            System.out.println("PREFLIGHT GLIDE VERIFIED");
            mc.gui.setScreen(null);
        });
        ctx.waitFor(mc -> !mc.isPaused(), 20);
    }

    private static void chooseGlide(Minecraft mc, Place place) {
        int cap = Settings.INSTANCE.cap;
        Settings.INSTANCE.cap = 0;
        try {
            choose(mc, place, null);
        } finally {
            Settings.INSTANCE.cap = cap;
        }
    }
}
