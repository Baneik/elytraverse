package elytraverse.fabric;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.Camera;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.joml.Matrix4f;

final class Game {
    static Screen screen(Minecraft mc) { return mc.screen; }
    static void open(Minecraft mc, Screen screen) { mc.setScreen(screen); }
    static boolean overlay(Minecraft mc) { return mc.getOverlay() != null; }
    static boolean hidden(Minecraft mc) { return mc.options.hideGui; }
    static void chat(Minecraft mc, Component message) { mc.gui.getChat().addMessage(message); }
    static void status(Minecraft mc, Component text) { mc.gui.setOverlayMessage(text, false); }

    static Camera camera(Minecraft mc) { return mc.gameRenderer.getMainCamera(); }
    static Matrix4f projection(Minecraft mc, Camera camera) {
        var renderer = mc.gameRenderer;
        var lens = (elytraverse.fabric.mixin.ProjectionFov) (Object) renderer;
        return renderer.getProjectionMatrix(lens.elytraverse$fov(camera, 0, true))
                .rotate(camera.rotation().conjugate(new org.joml.Quaternionf()));
    }

    static KeyMapping register(KeyMapping mapping) { return KeyBindingHelper.registerKeyBinding(mapping); }
    static InputConstants.Key bound(KeyMapping mapping) { return KeyBindingHelper.getBoundKeyOf(mapping); }
    static boolean loaded(ClientChunkCache chunks, ChunkPos c) {
        return chunks.getChunk(c.x, c.z, ChunkStatus.FULL, false) != null;
    }

    static void swap(Minecraft mc, int slot, int button) {
        mc.gameMode.handleInventoryMouseClick(mc.player.inventoryMenu.containerId, slot, button, ClickType.SWAP, mc.player);
    }
}
