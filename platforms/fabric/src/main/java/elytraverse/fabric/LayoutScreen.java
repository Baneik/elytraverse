package elytraverse.fabric;

import static elytraverse.fabric.Messages.tr;
import static elytraverse.fabric.Settings.INSTANCE;

import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

final class LayoutScreen extends GameScreen {
    private final Screen parent;
    private FlightHud.Box bar, list, drag;
    private double offsetX, offsetY;
    private boolean movingList;

    LayoutScreen(Screen parent) {
        super(Component.literal(tr("layout.title")));
        this.parent = parent;
    }

    @Override
    protected void init() {
        add(
                tr("layout.reset_bar"),
                -145,
                () -> {
                    INSTANCE.barX = 50;
                    INSTANCE.barY = 0;
                });
        add(
                tr("layout.reset_wheel"),
                -47,
                () -> {
                    INSTANCE.listX = 100;
                    INSTANCE.listY = 50;
                });
        add(tr("common.done"), 51, this::onClose);
    }

    private void add(String text, int x, Runnable action) {
        addRenderableWidget(
                Button.builder(Component.literal(text), b -> action.run())
                        .bounds(width / 2 + x, height - 27, 94, 20)
                        .build());
    }

    @Override
    void draw(Canvas g) {
        g.centeredText(font, title, width / 2, height - 44, FlightHud.WHITE);
        String sample = INSTANCE.diagnostics ? tr("layout.example")
                : String.join("   ", tr("stage.cruise"), tr("hud.distance", 378), tr("hud.rockets", 1, 8));
        bar = FlightHud.bar(g, font, sample, FlightHud.MINT);
        list = FlightHud.wheel(g, font, null);
    }

    @Override
    boolean click(double x, double y, int button) {
        if (button != 0 || list == null) return false;
        movingList = list.contains(x, y);
        drag = movingList ? list : bar.contains(x, y) ? bar : null;
        if (drag == null) return false;
        offsetX = x - drag.x();
        offsetY = y - drag.y();
        return true;
    }

    @Override
    boolean drag(double xPos, double yPos) {
        if (drag == null) return false;
        int x = Math.clamp(Math.round((xPos - offsetX - 8) * 100 / drag.roomX(width)), 0, 100);
        int y = Math.clamp(Math.round((yPos - offsetY - 8) * 100 / drag.roomY(height)), 0, 100);
        if (movingList) {
            INSTANCE.listX = x;
            INSTANCE.listY = y;
        } else {
            INSTANCE.barX = x;
            INSTANCE.barY = y;
        }
        return true;
    }

    @Override
    void drop() {
        drag = null;
    }

    @Override
    public void onClose() {
        Game.open(minecraft, parent);
    }
}
