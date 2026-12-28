package elytraverse.fabric;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

abstract class InputScreen extends Screen {
    InputScreen(Component title) { super(title); }

    boolean press(int key) { return false; }
    boolean release(int key) { return false; }
    boolean click(double x, double y, int button) { return false; }
    boolean drag(double x, double y) { return false; }
    void drop() {}

    @Override public boolean keyPressed(KeyEvent e) { return press(e.key()) || super.keyPressed(e); }
    @Override public boolean keyReleased(KeyEvent e) { return release(e.key()) || super.keyReleased(e); }
    @Override public boolean mouseClicked(MouseButtonEvent e, boolean twice) {
        return super.mouseClicked(e, twice) || click(e.x(), e.y(), e.button());
    }
    @Override public boolean mouseDragged(MouseButtonEvent e, double dx, double dy) {
        return drag(e.x(), e.y()) || super.mouseDragged(e, dx, dy);
    }
    @Override public boolean mouseReleased(MouseButtonEvent e) {
        drop();
        return super.mouseReleased(e);
    }
}
