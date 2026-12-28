package elytraverse.fabric;

import net.minecraft.client.Camera;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.network.chat.*;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.VegetationBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

final class GameData {
    static final int HOTBAR = Inventory.SELECTION_SIZE;
    static int selected(Inventory inv) { return inv.getSelectedSlot(); }
    static void select(Inventory inv, int slot) { inv.setSelectedSlot(slot); }
    static boolean canGlide(ItemStack item) { return LivingEntity.canGlideUsing(item, EquipmentSlot.CHEST); }
    static boolean plant(BlockState state) { return state.getBlock() instanceof VegetationBlock; }
    static int bottom(ClientLevel level) { return level.getMinY(); }
    static int top(ClientLevel level) { return level.getMaxY(); }
    static String dimension(ClientLevel level) { return level.dimension().identifier().toString(); }
    static Identifier id(String ns, String path) { return Identifier.fromNamespaceAndPath(ns, path); }
    static long window(Minecraft mc) { return mc.getWindow().handle(); }
    static float delta(Minecraft mc) { return mc.getDeltaTracker().getGameTimeDeltaTicks(); }
    static Vec3 origin(Camera camera) { return camera.position(); }
    static void dot(ClientLevel level, elytraverse.core.Vec p, int rgb) {
        level.addParticle(new DustParticleOptions(rgb, 1.15f),
                true, false, p.x(), p.y() + .15, p.z(), 0, 0, 0);
    }
    static KeyMapping mapping(String name, int code) { return new KeyMapping(name, code, KeyMapping.Category.MISC); }
    static Style link(Style style, String path, Component hint) {
        return style.withHoverEvent(new HoverEvent.ShowText(hint)).withClickEvent(new ClickEvent.CopyToClipboard(path));
    }
}
