package elytraverse.fabric;

import net.minecraft.client.Camera;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.network.chat.*;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.BushBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

final class GameData {
    static final int HOTBAR = Inventory.getSelectionSize();
    static int selected(Inventory inv) { return inv.selected; }
    static void select(Inventory inv, int slot) { inv.selected = slot; }
    static boolean canGlide(ItemStack item) { return net.minecraft.world.item.ElytraItem.isFlyEnabled(item); }
    static boolean plant(BlockState state) { return state.getBlock() instanceof BushBlock; }
    static int bottom(ClientLevel level) { return level.getMinBuildHeight(); }
    static int top(ClientLevel level) { return level.getMaxBuildHeight() - 1; }
    static String dimension(ClientLevel level) { return level.dimension().location().toString(); }
    static ResourceLocation id(String ns, String path) { return ResourceLocation.fromNamespaceAndPath(ns, path); }
    static long window(Minecraft mc) { return mc.getWindow().getWindow(); }
    static float delta(Minecraft mc) { return mc.getTimer().getGameTimeDeltaTicks(); }
    static Vec3 origin(Camera camera) { return camera.getPosition(); }
    static void dot(ClientLevel level, elytraverse.core.Vec p, int rgb) {
        level.addParticle(new DustParticleOptions(Vec3.fromRGB24(rgb).toVector3f(), 1.15f),
                true, p.x(), p.y() + .15, p.z(), 0, 0, 0);
    }
    static KeyMapping mapping(String name, int code) { return new KeyMapping(name, code, "key.categories.misc"); }
    static Style link(Style style, String path, Component hint) {
        return style.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, hint)).withClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, path));
    }
}
