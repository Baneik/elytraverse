package elytraverse.fabric;

import elytraverse.core.Scenario;
import elytraverse.core.Vec;

import static elytraverse.fabric.Messages.tr;
import static elytraverse.fabric.Settings.INSTANCE;

import static java.lang.Math.*;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;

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

        static Box at(Canvas g, int w, int h, int x, int y) {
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

    static Box wheel(Canvas g, Font font, ChoiceWheel wheel) {
        int w = min(wheel == null ? 88 : wheel.longest(font), g.guiWidth() / 2 - 8);
        var box = Box.at(g, w, 90, INSTANCE.listX, INSTANCE.listY);
        for (int i = -2; i <= 2; i++) {
            String label =
                    wheel == null
                            ? switch (i) {
                                case -2 -> "#3  " + tr("layout.camp");
                                case -1 -> tr("layout.farm");
                                case 0 -> tr("common.cancel");
                                case 1 -> "#1  " + tr("layout.city");
                                default -> "#2  " + tr("layout.snow");
                            }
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

    static Box bar(Canvas g, Font font, String status, int accent) {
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

    // Fit long destination names into the space left by the rocket count and takeover key.
    static String status(Font font, int width, String state, String distance, int tick,
            String rockets, String estimate, String takeover) {
        String controls = takeover.isEmpty() ? rockets : rockets + "   " + takeover;
        if (!distance.isEmpty()) {
            String progress = state + "   " + distance;
            if (!takeover.isEmpty()) {
                String details = estimate.isEmpty() ? rockets : rockets + "   " + estimate;
                String full = String.join("   ", progress, "T" + tick, details, takeover);
                if (font.width(full) <= width) return full;
            }
            String compact = progress + "   " + controls;
            if (font.width(compact) <= width) return compact;
        }
        int room = width - font.width("   " + controls);
        if (room < font.width("…"))
            return takeover.isEmpty() || font.width(controls) <= width ? controls : takeover;
        return fit(font, state, room) + "   " + controls;
    }

    static void render(Canvas g) {
        var mc = Minecraft.getInstance();
        if (Game.screen(mc) != null || Game.hidden(mc) || mc.player == null) return;
        var s = Elytraverse.active;
        var font = mc.font;
        if (FlightKeys.wheel != null) wheel(g, font, FlightKeys.wheel);
        if (s == null || s.recording || s.survey == null) return;
        if (!s.flying()) {
            String text;
            if (s.automatic()) {
                int tenths = (int) ceil(s.remainingDelay() / 2.);
                String timer =
                        tenths == 0
                                ? tr("hud.checking")
                                : tr("hud.countdown", tenths / 10 + "." + tenths % 10);
                String cancel = FlightKeys.INTERRUPT.instruction();
                text = tr("hud.wait", timer, cancel);
                if (font.width(text) > g.guiWidth() - 34) text = tr("hud.wait_short", timer, cancel);
                text += "  |  " + s.point.name();
            } else
                text =
                        s.preview == null
                                ? tr("hud.check")
                                : tr("hud.preview",
                                        s.survey.live ? tr("hud.launch") : tr("hud.static"),
                                        FlightKeys.DESTINATION.instruction(),
                                        FlightKeys.INTERRUPT.instruction());
            bar(g, font, text, GOLD);
        } else if (INSTANCE.detail != 2) {
            var f = s.current();
            String state =
                    s.pendingDestination().isEmpty()
                            ? s.stage()
                            : tr("hud.pending", s.pendingDestination());
            String distance = INSTANCE.detail == 0
                    ? tr("hud.distance", (int) ceil(s.task.target().distance(Controls.position(mc.player))))
                    : "";
            boolean diverting = s.diverting();
            int used = s.spent + f.requested() - (f.pending() ? 1 : 0);
            int budget = s.task.limits().rockets();
            boolean unpowered = diverting && budget == 0;
            String limit = unpowered ? Integer.toString(s.spent) : s.rocketLimit(s.spent + budget);
            String rockets = tr("hud.rockets", used + (f.pending() ? "+1" : ""), limit);
            if (s.autoLimit && !unpowered) rockets += " " + tr("common.auto");
            // Nearby diversions may still ignite. Keep controls visible even in the minimal bar.
            boolean diagnostics = INSTANCE.detail == 0 && s.log.detailed;
            state = status(font, g.guiWidth() - 34, state, distance, f.tick(), rockets,
                    diagnostics && !diverting ? tr("hud.estimate", s.estimateCount) : "",
                    diverting || diagnostics ? tr("hud.takeover", FlightKeys.INTERRUPT.instruction()) : "");
            bar(g, font, state, diverting || s.survey.live && !s.seen ? GOLD : MINT);
        }
    }

    static void route(Canvas g) {
        var mc = Minecraft.getInstance();
        var s = Elytraverse.active;
        if (!INSTANCE.showRoute
                || s == null
                || s.preview == null
                || Game.screen(mc) != null
                || mc.player == null) return;
        var camera = Game.camera(mc);
        var origin = GameData.origin(camera);
        var matrix = Game.projection(mc, camera);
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
                        g.push(lastX, lastY, (float) atan2(y - lastY, x - lastX));
                        g.fill(0, 0, (int) ceil(length), 1, color);
                        g.pop();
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
            g.push(x, y, (float) atan2(dy, dx));
            for (int i = 0; i < 6; i++) g.fill(i - 2, i - 6, i - 1, 6 - i, color);
            g.pop();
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
        if (unknown) g.centeredText(mc.font, tr("hud.unknown"), x, y + 9, color);
    }
}
