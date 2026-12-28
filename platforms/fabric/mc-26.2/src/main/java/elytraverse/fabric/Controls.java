package elytraverse.fabric;

import elytraverse.core.Physics;
import elytraverse.core.Scenario;
import elytraverse.core.Vec;

import static elytraverse.core.Scenario.Action.*;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

final class Controls {
    static Vec position(LocalPlayer p) {
        return new Vec(p.getX(), p.getY(), p.getZ());
    }

    static Vec velocity(LocalPlayer p) {
        var v = p.getDeltaMovement();
        return new Vec(v.x, v.y, v.z);
    }

    static Physics.Look look(LocalPlayer p) {
        return new Physics.Look(p.getYRot(), p.getXRot());
    }

    static int wings(LocalPlayer p) {
        var item = p.getItemBySlot(EquipmentSlot.CHEST);
        return item.is(Items.ELYTRA) ? item.getMaxDamage() - item.getDamageValue() : 0;
    }

    static boolean inventoryFree(Minecraft mc) {
        var menu = mc.player.inventoryMenu;
        return mc.player.containerMenu == menu && menu.getCarried().isEmpty()
                && !(mc.gui.screen() instanceof AbstractContainerScreen<?>);
    }

    static int level(LocalPlayer p) {
        return level(p.getMainHandItem());
    }

    static int level(ItemStack item) {
        if (!item.is(Items.FIREWORK_ROCKET)) return 0;
        var f = item.get(DataComponents.FIREWORKS);
        return f == null || !f.explosions().isEmpty() ? 0 : f.flightDuration();
    }

    static String issue(Minecraft mc, Scenario.Control c, RocketSupply supply, Journal log) {
        LocalPlayer p = mc.player;
        var a = c.actions();
        p.setYRot((float) c.look().yaw());
        p.setXRot((float) c.look().pitch());
        if (a.contains(JUMP)) {
            if (!p.onGround()) return "LOST_GROUND";
            p.jumpFromGround();
        }
        if (a.contains(DEPLOY)) {
            if (!p.tryToStartFallFlying()) return "DEPLOY_REJECTED";
            p.connection.send(
                    new ServerboundPlayerCommandPacket(
                            p, ServerboundPlayerCommandPacket.Action.START_FALL_FLYING));
        }
        if (a.contains(IGNITE))
            return supply == null ? "ROCKET_CHANGED" : supply.ignite(mc, log);
        return null;
    }
}
