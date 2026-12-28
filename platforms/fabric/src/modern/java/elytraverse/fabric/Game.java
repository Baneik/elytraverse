package elytraverse.fabric;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.Camera;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.joml.Matrix4f;

final class Game {
    static Screen screen(Minecraft mc) { return mc.gui.screen(); }
    static void open(Minecraft mc, Screen screen) { mc.gui.setScreen(screen); }
    static boolean overlay(Minecraft mc) { return mc.gui.overlay() != null; }
    static boolean hidden(Minecraft mc) { return mc.gui.hud.isHidden(); }
    static void chat(Minecraft mc, Component message) { mc.gui.hud.getChat().addClientSystemMessage(message); }
    static void status(Minecraft mc, Component text) { mc.gui.hud.setOverlayMessage(text, false); }

    static Camera camera(Minecraft mc) { return mc.gameRenderer.mainCamera(); }
    static Matrix4f projection(Minecraft mc, Camera camera) {
        return camera.getViewRotationProjectionMatrix(new Matrix4f());
    }

    static KeyMapping register(KeyMapping mapping) { return KeyMappingHelper.registerKeyMapping(mapping); }
    static InputConstants.Key bound(KeyMapping mapping) { return KeyMappingHelper.getBoundKeyOf(mapping); }
    static boolean loaded(ClientChunkCache chunks, ChunkPos c) {
        return chunks.getChunk(c.x(), c.z(), ChunkStatus.FULL, false) != null;
    }

    static void swap(Minecraft mc, int slot, int button) {
        mc.gameMode.handleContainerInput(mc.player.inventoryMenu.containerId, slot, button, ContainerInput.SWAP, mc.player);
    }
}
