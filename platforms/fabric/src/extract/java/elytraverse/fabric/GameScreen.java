package elytraverse.fabric;

import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

abstract class GameScreen extends InputScreen {
    GameScreen(Component title) { super(title); }

    static void registerHud() {
        HudElementRegistry.attachElementBefore(
                VanillaHudElements.CROSSHAIR,
                Identifier.fromNamespaceAndPath("elytraverse", "route"),
                g -> FlightHud.route(new Canvas(g)));
        HudElementRegistry.addLast(
                Identifier.fromNamespaceAndPath("elytraverse", "flight"),
                graphics -> FlightHud.render(new Canvas(graphics)));
    }

    static void show(Button button, boolean visible) { button.setVisible(visible); }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g) {
        super.extractRenderState(g);
        draw(new Canvas(g));
    }

    abstract void draw(Canvas g);
}
