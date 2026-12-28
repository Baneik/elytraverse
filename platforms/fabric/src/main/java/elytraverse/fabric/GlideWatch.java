package elytraverse.fabric;

import elytraverse.core.Guidance;
import elytraverse.core.Physics;
import elytraverse.core.Vec;

import static elytraverse.fabric.Controls.*;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;

/** Observe unassisted movement without ever changing mouse, player or inventory state. */
final class GlideWatch {
    private static LocalPlayer owner;
    private static Vec p, v;
    private static int tick, coast, hold;

    static void sample(LocalPlayer player) {
        if (player == null || owner != player) {
            owner = player;
            p = v = null;
            hold = coast = 0;
        }
        if (player == null) return;
        if (!player.isFallFlying()
                || player.onGround()
                || net.minecraft.client.Minecraft.getInstance().options.keyUse.isDown()) {
            p = v = null;
            coast = 0;
            return;
        }
        Vec now = position(player);
        Vec speed = velocity(player);
        boolean clear = false;
        if (p != null && player.tickCount == tick + 1) {
            var off = Physics.glide(v, look(player), false);
            var on = Physics.glide(v, look(player), true);
            clear =
                    Guidance.dist(now, p.add(off.move())) < 1e-6
                            && Guidance.dist(speed, off.velocity()) < 1e-6
                            && Guidance.dist(speed, on.velocity()) > Guidance.NOISE;
        }
        coast = clear ? Math.min(3, coast + 1) : 0;
        p = now;
        v = speed;
        tick = player.tickCount;
    }

    static void remember(LocalPlayer player, int until) {
        if (owner == player) hold = Math.max(hold, until);
    }

    static boolean ready(LocalPlayer player) {
        return owner == player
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
