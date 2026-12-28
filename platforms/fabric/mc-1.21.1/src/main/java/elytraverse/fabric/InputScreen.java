package elytraverse.fabric;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

abstract class InputScreen extends Screen {
    InputScreen(Component title) { super(title); }

    boolean press(int key) { return false; }
    boolean release(int key) { return false; }
    boolean click(double x, double y, int button) { return false; }
    boolean drag(double x, double y) { return false; }
    void drop() {}

    @Override public boolean keyPressed(int key, int scan, int mods) {
        return press(key) || super.keyPressed(key, scan, mods);
    }
    @Override public boolean keyReleased(int key, int scan, int mods) {
        return release(key) || super.keyReleased(key, scan, mods);
    }
    @Override public boolean mouseClicked(double x, double y, int button) {
        return super.mouseClicked(x, y, button) || click(x, y, button);
    }
    @Override public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        return drag(x, y) || super.mouseDragged(x, y, button, dx, dy);
    }
    @Override public boolean mouseReleased(double x, double y, int button) {
        drop();
        return super.mouseReleased(x, y, button);
    }
}
