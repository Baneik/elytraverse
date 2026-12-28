package elytraverse.fabric;

import elytraverse.core.Endurance;
import elytraverse.core.Guidance;
import elytraverse.core.Physics;
import elytraverse.core.Plan;
import elytraverse.core.Scenario;
import elytraverse.core.Vec;

import static elytraverse.fabric.Controls.*;
import static java.lang.Math.*;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import java.io.*;
import java.nio.file.Files;
import java.util.Set;

/** Verify the free-space orbit with a continuous, unassisted client flight. */
final class EnduranceSmoke {
    private record Sample(int tick, Vec p, Vec v, int wings, float health) {}

    private static Sample sample(Minecraft mc) {
        var player = mc.player;
        if (!Elytraverse.local(mc)
                || Elytraverse.active != null
                || mc.isPaused()
                || player.onGround()
                || !player.isFallFlying()
                || player.getAbilities().flying
                || !player.getActiveEffects().isEmpty()
                || player.horizontalCollision
                || player.verticalCollision
                || player.getY() < mc.level.getMaxY() + 1 + 16
                || wings(player) < 3
                || !player.getMainHandItem().isEmpty()
                || !player.getOffhandItem().isEmpty()) throw new AssertionError("unsafe glide");
        var box = player.getBoundingBox();
        for (int x = (int) floor(box.minX) >> 4; x <= (int) floor(box.maxX) >> 4; x++)
            for (int z = (int) floor(box.minZ) >> 4; z <= (int) floor(box.maxZ) >> 4; z++)
                if (mc.level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false) == null)
                    throw new AssertionError("unknown chunk at " + player.tickCount);
        return new Sample(player.tickCount, position(player), velocity(player), wings(player),
                player.getHealth());
    }

    private static void issue(Minecraft mc, Scenario.Control cmd) {
        String error = Controls.issue(mc, cmd, null, null);
        if (error != null) throw new AssertionError(error);
    }

    static void run(ClientGameTestContext ctx) {
        var root = FabricLoader.getInstance().getGameDir();
        if (!root.toAbsolutePath().normalize().getParent().endsWith("endurance"))
            throw new AssertionError("unexpected test directory");
        try (var world = ctx.worldBuilder().create();
                var out = new PrintWriter(Files.newBufferedWriter(root.resolve("endurance.csv")))) {
            world.getConnection().waitForChunksDownload();
            ctx.runOnClient(mc -> {
                mc.options.renderDistance().set(12);
                mc.options.broadcastOptions();
            });
            ctx.waitTicks(20);
            world.getServer().runOnServer(server -> {
                var p = server.getPlayerList().getPlayers().getFirst();
                p.setGameMode(GameType.SURVIVAL);
                p.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
                // Use the already-loaded spawn column. Never assign a velocity.
                p.teleportTo(p.getX(), 490, p.getZ());
            });
            world.getConnection().waitForClientboundPackets();
            ctx.waitFor(mc -> mc.player.getY() > 470 && !mc.player.onGround()
                    && wings(mc.player) > 400, 40);
            var deploy = new Scenario.Control(1, new Physics.Look(0, -20),
                    Set.of(Scenario.Action.DEPLOY));
            ctx.runOnClient(mc -> issue(mc, deploy));
            ctx.waitTick();
            var initial = ctx.computeOnClient(EnduranceSmoke::sample);
            out.println("cycle,phase,dive,tick,pitch,y,z,vh,vy,wings,health,position_error,speed_error");
            out.println("0,entry,0,0,-20," + initial.p.y() + ",0," + initial.v.horizontal()
                    + "," + initial.v.y() + "," + initial.wings + "," + initial.health + ",0,0");
            var test = new EnduranceSmoke(ctx, world, initial, out);
            // Only compare equal phases after each change of dive duration has settled.
            test.fixed(220, 6, 2.296);
            test.fixed(230, 3, -.255);
            test.fixed(229, 3, .0113);
            test.adjust(-8);
            test.adjust(8);
            if (out.checkError()) throw new AssertionError("trace error");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private final ClientGameTestContext ctx;
    private final TestSingleplayerContext world;
    private final Sample first;
    private final PrintWriter out;
    private Sample current;
    private int cycle;

    private EnduranceSmoke(ClientGameTestContext ctx, TestSingleplayerContext world,
            Sample first, PrintWriter out) {
        this.ctx = ctx;
        this.world = world;
        this.first = current = first;
        this.out = out;
    }

    private void fixed(int dive, int count, double expected) {
        for (int i = 0; i < count; i++) {
            boolean steady = i == count - 1 || dive == 220 && i == count - 2;
            var start = current;
            var forecast = Endurance.predict(Endurance.cycle(0, dive), current.v);
            fly(steady ? "steady" : cycle == 0 ? "warmup" : "settling", forecast);
            if (steady && (abs(current.p.y() - start.p.y() - expected) > .002
                    || Guidance.dist(current.v, start.v) > .0002))
                throw new AssertionError("orbit not settled at " + cycle);
        }
    }

    private void adjust(double change) {
        double desired = current.p.y() + change;
        for (int i = 0; i < 2; i++) {
            double error = abs(current.p.y() - desired);
            var arc = Endurance.next(current.v, current.p.y(), 0, desired - 124, 561);
            if (arc == null) throw new AssertionError("no feedback arc");
            fly(change < 0 ? "lower" : "raise", arc);
            if (abs(current.p.y() - desired) >= error)
                throw new AssertionError("altitude did not converge");
        }
    }

    private void fly(String phase, Endurance.Profile arc) {
        cycle++;
        var start = current;
        var predicted = start.p;
        var v = start.v;
        double low = start.p.y(), high = low;
        int dive = arc.ticks() - 92;
        for (var cmd : Plan.expand(arc.controls())) {
            if (!cmd.actions().isEmpty()) throw new AssertionError("unexpected action");
            ctx.runOnClient(mc -> issue(mc, cmd));
            ctx.waitTick();
            var after = ctx.computeOnClient(EnduranceSmoke::sample);
            var step = Physics.glide(v, cmd.look(), false);
            predicted = predicted.add(step.move());
            v = step.velocity();
            double positionError = Guidance.dist(predicted, after.p);
            double speedError = Guidance.dist(v, after.v);
            out.println(cycle + "," + phase + "," + dive + "," + (after.tick - first.tick)
                    + "," + cmd.look().pitch() + "," + after.p.y() + "," + (after.p.z() - first.p.z())
                    + "," + after.v.horizontal() + "," + after.v.y() + "," + after.wings
                    + "," + after.health + "," + positionError + "," + speedError);
            if (after.tick != current.tick + 1 || after.health < first.health
                    || positionError > 1e-5 || speedError > 1e-6)
                throw new AssertionError("motion mismatch at " + after.tick + " " + after);
            current = after;
            low = min(low, after.p.y());
            high = max(high, after.p.y());
        }
        out.flush();
        double rise = current.p.y() - start.p.y();
        if (current.tick - start.tick != arc.ticks()
                || abs(low - start.p.y() - arc.low()) > 1e-5
                || abs(high - start.p.y() - arc.high()) > 1e-5
                || Guidance.dist(start.p.add(arc.offset()), current.p) > 1e-5
                || Guidance.dist(arc.end(), current.v) > 1e-6)
            throw new AssertionError("profile mismatch");
        record Server(int wings, double y, double z) {}
        var actual = world.getServer().computeOnServer(server -> {
            var player = server.getPlayerList().getPlayers().getFirst();
            var wings = player.getItemBySlot(EquipmentSlot.CHEST);
            if (!player.isFallFlying() || !wings.is(Items.ELYTRA) || player.getHealth() < first.health)
                throw new AssertionError("server did not confirm glide");
            return new Server(wings.getMaxDamage() - wings.getDamageValue(),
                    player.getY(), player.getZ() - first.p.z());
        });
        int durability = actual.wings;
        int flying = current.tick - first.tick;
        if (abs(first.wings - durability - flying / 20) > 1 || abs(current.wings - durability) > 1)
            throw new AssertionError("unexpected durability " + durability);
        System.out.println("ENDURANCE cycle=" + cycle + " " + phase + " dive=" + dive
                + " ticks=" + flying + " rise=" + rise + " forward=" + (current.p.z() - start.p.z())
                + " height=" + current.p.y() + " low=" + low + " high=" + high
                + " vh=" + current.v.horizontal() + " vy=" + current.v.y() + " wings=" + durability
                + " serverY=" + actual.y + " serverZ=" + actual.z);
    }
}
