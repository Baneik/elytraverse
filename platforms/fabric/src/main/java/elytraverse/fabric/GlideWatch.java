package elytraverse.fabric;

import elytraverse.core.Guidance;
import elytraverse.core.Physics;
import elytraverse.core.Vec;

import static elytraverse.fabric.Controls.*;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;

/** Observe unassisted movement without ever changing mouse, player or inventory state. */
final class GlideWatch {
    private static LocalPlayer owner;
    private static ClientLevel world;
    private static ClientPacketListener connection;
    private static Vec p, v;
    private static int tick, coast, hold;
    private static boolean slowFalling;

    private static boolean samePlayer(LocalPlayer player) {
        return player != null && owner == player && world == player.level() && connection == player.connection;
    }

    static void reset() {
        owner = null;
        world = null;
        connection = null;
        p = v = null;
        hold = coast = 0;
    }

    static void sample(Minecraft mc) {
        var player = mc.player;
        boolean enabled = Elytraverse.available(mc);
        if (!samePlayer(player)) {
            reset();
            if (!enabled) return;
            owner = player;
            world = mc.level;
            connection = mc.getConnection();
        }
        // Opting out invalidates coast samples, but cannot shorten a previous rocket's hold.
        if (!enabled
                || !player.isFallFlying()
                || player.onGround()
                || mc.options.keyUse.isDown()) {
            p = v = null;
            coast = 0;
            return;
        }
        Vec now = position(player);
        Vec speed = velocity(player);
        boolean clear = false;
        if (p != null && player.tickCount == tick + 1) {
            var off = Physics.glide(v, look(player), false, slowFalling);
            var on = Physics.glide(v, look(player), true, slowFalling);
            clear =
                    Guidance.dist(now, p.add(off.move())) < 1e-6
                            && Guidance.dist(speed, off.velocity()) < 1e-6
                            && Guidance.dist(speed, on.velocity()) > Guidance.NOISE;
        }
        coast = clear ? Math.min(3, coast + 1) : 0;
        p = now;
        v = speed;
        tick = player.tickCount;
        slowFalling = FlightEffects.slowFallingTicks(player) > 0;
    }

    static void remember(LocalPlayer player, int until) {
        if (samePlayer(player)) hold = Math.max(hold, until);
    }

    static boolean ready(LocalPlayer player) {
        return samePlayer(player)
                && coast >= 3
                && tick == player.tickCount
                && tick >= hold
                && player.isFallFlying()
                && !player.onGround()
                && Guidance.dist(position(player), p) < 1e-6
                && Guidance.dist(velocity(player), v) < 1e-6
                && player.level()
                        .getEntitiesOfClass(
                                FireworkRocketEntity.class, player.getBoundingBox().inflate(5))
                        .isEmpty();
    }
}
