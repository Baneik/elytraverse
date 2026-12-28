package elytraverse.fabric;

import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

abstract class GameScreen extends InputScreen {
    GameScreen(Component title) { super(title); }

    static void registerHud() {
        HudElementRegistry.attachElementBefore(
                VanillaHudElements.CROSSHAIR,
                Identifier.fromNamespaceAndPath("elytraverse", "route"),
                (g, delta) -> FlightHud.route(new Canvas(g)));
        HudElementRegistry.addLast(
                Identifier.fromNamespaceAndPath("elytraverse", "flight"),
                (graphics, delta) -> FlightHud.render(new Canvas(graphics)));
    }

    static void show(Button button, boolean visible) { button.visible = visible; }

    @Override
    public void render(GuiGraphics g, int x, int y, float delta) {
        super.render(g, x, y, delta);
        draw(new Canvas(g));
    }

    static void push(GuiGraphics g, int x, int y, float angle) { g.pose().pushMatrix().translate(x, y).rotate(angle); }
    static void pop(GuiGraphics g) { g.pose().popMatrix(); }

    abstract void draw(Canvas g);
}
