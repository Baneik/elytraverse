package elytraverse.fabric;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

record Canvas(GuiGraphics g) {
    int guiWidth() { return g.guiWidth(); }
    int guiHeight() { return g.guiHeight(); }
    void fill(int x, int y, int right, int bottom, int color) { g.fill(x, y, right, bottom, color); }
    void outline(int x, int y, int w, int h, int color) { g.renderOutline(x, y, w, h, color); }
    void horizontalLine(int x, int end, int y, int color) { g.hLine(x, end, y, color); }
    void verticalLine(int x, int y, int end, int color) { g.vLine(x, y, end, color); }
    void text(Font font, String s, int x, int y, int color) { g.drawString(font, s, x, y, color); }
    void centeredText(Font font, String s, int x, int y, int color) { g.drawCenteredString(font, s, x, y, color); }
    void centeredText(Font font, Component s, int x, int y, int color) { g.drawCenteredString(font, s, x, y, color); }
    void push(int x, int y, float angle) { GameScreen.push(g, x, y, angle); }
    void pop() { GameScreen.pop(g); }
}
