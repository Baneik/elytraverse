package elytraverse.fabric;

import elytraverse.core.Scenario;
import elytraverse.core.Vec;

import static elytraverse.fabric.Settings.INSTANCE;

import static java.lang.Math.*;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import org.joml.Matrix4f;
import org.joml.Vector4f;

final class FlightHud {
    static final int MINT = 0xFF77F6CD, GOLD = 0xFFFFD773, WHITE = 0xFFF2F7FF;

    record Box(int x, int y, int w, int h) {
        boolean contains(double px, double py) {
            return px >= x && px < x + w && py >= y && py < y + h;
        }

        int roomX(int width) {
            return max(1, width - w - 16);
        }

        int roomY(int height) {
            return max(1, height - h - 16);
        }

        static Box at(GuiGraphicsExtractor g, int w, int h, int x, int y) {
            var box = new Box(0, 0, w, h);
            return new Box(
                    8 + box.roomX(g.guiWidth()) * clamp(x, 0, 100) / 100,
                    8 + box.roomY(g.guiHeight()) * clamp(y, 0, 100) / 100,
                    w,
                    h);
        }
    }

    static String fit(Font font, String text, int width) {
        return font.width(text) <= width
                ? text
                : font.plainSubstrByWidth(text, max(0, width - font.width("…"))) + "…";
    }

    static Box wheel(GuiGraphicsExtractor g, Font font, ChoiceWheel wheel) {
        int w = min(wheel == null ? 88 : wheel.longest(font), g.guiWidth() / 2 - 8);
        var box = Box.at(g, w, 90, INSTANCE.listX, INSTANCE.listY);
        for (int i = -2; i <= 2; i++) {
            String label =
                    wheel == null
                            ? new String[] {"#3  营地", "农场", "取消", "#1  主城", "#2  雪原"}[i + 2]
                            : wheel.row(i);
            if (label == null) continue;
            boolean cancel = wheel == null ? i == 0 : wheel.cancelRow(i);
            int x = box.x, y = box.y + (i + 2) * 18;
            g.fill(x, y, x + w, y + 17, i == 0 ? 0xE01A3B40 : 0xB0101924);
            if (i == 0) g.outline(x, y, w, 17, MINT);
            g.text(
                    font,
                    fit(font, label, w - 14),
                    x + 7,
                    y + 5,
                    cancel ? 0xFFF0A09C : label.startsWith("#") ? GOLD : WHITE);
        }
        return box;
    }

    static Box bar(GuiGraphicsExtractor g, Font font, String status, int accent) {
        status = fit(font, status, g.guiWidth() - 34);
        var b = Box.at(g, font.width(status) + 16, 17, INSTANCE.barX, INSTANCE.barY);
        int x = b.x, y = b.y;
        if (y + 17 > g.guiHeight() - 48
                && x < g.guiWidth() / 2 + 98
                && x + b.w > g.guiWidth() / 2 - 98) y = g.guiHeight() - 67;
        g.fill(x, y, x + b.w, y + 17, (INSTANCE.opacity * 255 / 100 << 24) | 0x0D1923);
        g.fill(x, y, x + 2, y + 17, accent);
        g.text(font, status, x + 8, y + 5, WHITE);
        return new Box(x, y, b.w, b.h);
    }

    static void render(GuiGraphicsExtractor g) {
        var mc = Minecraft.getInstance();
        if (mc.gui.screen() != null || mc.gui.hud.isHidden() || mc.player == null) return;
        var s = Elytraverse.active;
        var font = mc.font;
        if (FlightKeys.wheel != null) wheel(g, font, FlightKeys.wheel);
        if (s == null || s.recording || s.survey == null) return;
        if (!s.flying()) {
            String text;
            if (s.automatic()) {
                int tenths = (int) ceil(s.remainingDelay() / 2.);
                String timer = tenths == 0 ? "预检中" : tenths / 10 + "." + tenths % 10 + " 秒后起飞";
                text =
                        timer
                                + "  ·  请勿移动  ·  "
                                + FlightKeys.INTERRUPT.instruction()
                                + " 取消  |  "
                                + s.point.name();
            } else
                text =
                        s.preview == null
                                ? "正在预检  ·  请勿移动"
                                : (s.survey.live ? "起飞段" : "静态预览")
                                        + "  ·  "
                                        + FlightKeys.DESTINATION.instruction()
                                        + " 起飞  ·  "
                                        + FlightKeys.INTERRUPT.instruction()
                                        + " 取消";
            bar(g, font, text, GOLD);
        } else if (INSTANCE.detail != 2) {
            var f = s.current();
            String state =
                    s.pendingDestination().isEmpty()
                            ? s.stage()
                            : "待改道 · " + s.pendingDestination();
            if (INSTANCE.detail == 0)
                state +=
                        "   "
                                + (int) ceil(s.task.target().distance(Controls.position(mc.player)))
                                + " 格   T"
                                + f.tick();
            if (s.diverting()) {
                bar(g, font, state, GOLD);
                return;
            }
            state +=
                    "   烟花 "
                            + (s.spent + f.requested() - (f.pending() ? 1 : 0))
                            + (f.pending() ? "+1" : "")
                            + "/"
                            + s.rocketLimit(s.spent + s.task.limits().rockets())
                            + (s.autoLimit ? " 自动" : "");
            if (INSTANCE.detail == 0)
                state +=
                        "   初估 "
                                + s.estimateCount
                                + "   "
                                + FlightKeys.INTERRUPT.instruction()
                                + " 接管";
            bar(g, font, state, s.survey.live && !s.seen ? GOLD : MINT);
        }
    }

    static void route(GuiGraphicsExtractor g) {
        var mc = Minecraft.getInstance();
        var s = Elytraverse.active;
        if (!INSTANCE.showRoute
                || s == null
                || s.preview == null
                || mc.gui.screen() != null
                || mc.player == null) return;
        var camera = mc.gameRenderer.mainCamera();
        var origin = camera.position();
        var matrix = camera.getViewRotationProjectionMatrix(new Matrix4f());
        var clip = new Vector4f();
        int w = g.guiWidth(), h = g.guiHeight();
        if (INSTANCE.trail != 4) {
            int color =
                    switch (INSTANCE.trail) {
                        case 0 -> 0xFFFF6767;
                        case 2 -> GOLD;
                        default -> 0xFF69EAFF;
                    };
            var frames = s.preview.frames();
            int start = s.flying() && !s.survey.live ? s.current().tick() : 0;
            int lastX = -1, lastY = 0;
            for (int i = start; i < min(frames.size(), start + 241); i++) {
                Vec p = frames.get(i).position();
                matrix.transform(
                        clip.set(
                                (float) (p.x() - origin.x),
                                (float) (p.y() + .15 - origin.y),
                                (float) (p.z() - origin.z),
                                1));
                if (clip.w < .05 || abs(clip.x) > clip.w || abs(clip.y) > clip.w) {
                    lastX = -1;
                    continue;
                }
                int x = round((1 + clip.x / clip.w) * w / 2),
                        y = round((1 - clip.y / clip.w) * h / 2);
                if (INSTANCE.trail == 3) g.fill(x - 1, y - 1, x + 1, y + 1, color);
                else if (lastX >= 0 && (INSTANCE.trail != 2 || i % 4 < 2)) {
                    double length = hypot(x - lastX, y - lastY);
                    if (length >= .5) {
                        var pose = g.pose();
                        pose.pushMatrix()
                                .translate(lastX, lastY)
                                .rotate((float) atan2(y - lastY, x - lastX));
                        g.fill(0, 0, (int) ceil(length), 1, color);
                        pose.popMatrix();
                    }
                }
                lastX = x;
                lastY = y;
                if (frames.get(i).mode() == Scenario.Mode.LANDING) {
                    g.horizontalLine(x - 4, x + 4, y, GOLD);
                    g.verticalLine(x, y - 4, y + 4, GOLD);
                    break;
                }
            }
        }
        if (INSTANCE.marker == 3) return;
        var target = s.landing().center();
        matrix.transform(
                clip.set(
                        (float) (target.x() - origin.x),
                        (float) (target.y() - origin.y),
                        (float) (target.z() - origin.z),
                        1));
        float dx = clip.x * w / 2, dy = -clip.y * h / 2;
        float scale = max(abs(dx) / (w / 2 - 28), abs(dy) / (h / 2 - (dy > 0 ? 62 : 32)));
        boolean edge = clip.w < .05 || scale > clip.w;
        float denom = max(.001f, max(scale, clip.w));
        int x = round(w / 2f + dx / denom), y = round(h / 2f + dy / denom);
        boolean unknown = s.survey.live && !s.seen;
        int color = unknown ? GOLD : MINT;
        if (edge) {
            var pose = g.pose();
            pose.pushMatrix().translate(x, y).rotate((float) atan2(dy, dx));
            for (int i = 0; i < 6; i++) g.fill(i - 2, i - 6, i - 1, 6 - i, color);
            pose.popMatrix();
        } else if (INSTANCE.marker == 0) {
            g.fill(x, y - 14, x + 1, y + 1, color);
            g.fill(x + 1, y - 14, x + 9, y - 9, color);
        } else if (INSTANCE.marker == 1) {
            for (int r : new int[] {4, 8})
                for (int i = 0; i < 32; i++) {
                    int a = x + (int) round(cos(i * PI / 16) * r),
                            b = y + (int) round(sin(i * PI / 16) * r);
                    g.fill(a, b, a + 1, b + 1, color);
                }
        } else g.outline(x - 6, y - 6, 13, 13, color);
        if (unknown) g.centeredText(mc.font, "待复核", x, y + 9, color);
    }
}
