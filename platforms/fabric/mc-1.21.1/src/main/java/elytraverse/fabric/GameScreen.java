package elytraverse.fabric;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;

abstract class GameScreen extends InputScreen {
    GameScreen(Component title) { super(title); }

    static void registerHud() {
        net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback.EVENT.register((graphics, delta) -> {
            var canvas = new Canvas(graphics);
            FlightHud.route(canvas);
            FlightHud.render(canvas);
        });
    }

    static void show(Button button, boolean visible) { button.visible = visible; }

    @Override
    public void render(GuiGraphics g, int x, int y, float delta) {
        super.render(g, x, y, delta);
        draw(new Canvas(g));
    }

    static void push(GuiGraphics g, int x, int y, float angle) {
        g.pose().pushPose();
        g.pose().translate(x, y, 0);
        g.pose().mulPose(com.mojang.math.Axis.ZP.rotation(angle));
    }
    static void pop(GuiGraphics g) { g.pose().popPose(); }

    abstract void draw(Canvas g);
}
