package elytraverse.fabric;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

record Canvas(GuiGraphicsExtractor g) {
    int guiWidth() { return g.guiWidth(); }
    int guiHeight() { return g.guiHeight(); }
    void fill(int x, int y, int right, int bottom, int color) { g.fill(x, y, right, bottom, color); }
    void outline(int x, int y, int w, int h, int color) { g.outline(x, y, w, h, color); }
    void horizontalLine(int x, int end, int y, int color) { g.horizontalLine(x, end, y, color); }
    void verticalLine(int x, int y, int end, int color) { g.verticalLine(x, y, end, color); }
    void text(Font font, String s, int x, int y, int color) { g.text(font, s, x, y, color); }
    void centeredText(Font font, String s, int x, int y, int color) { g.centeredText(font, s, x, y, color); }
    void centeredText(Font font, Component s, int x, int y, int color) { g.centeredText(font, s, x, y, color); }
    void push(int x, int y, float angle) { g.pose().pushMatrix().translate(x, y).rotate(angle); }
    void pop() { g.pose().popMatrix(); }
}
