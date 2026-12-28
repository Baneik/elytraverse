package elytraverse.fabric;

import static elytraverse.fabric.Elytraverse.*;

import static org.lwjgl.glfw.GLFW.*;

import com.mojang.blaze3d.platform.InputConstants;

import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.*;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.input.KeyEvent;

import java.util.*;
import java.util.stream.Collectors;

/** Resolve key edges before the hotbar. Only the tick callback may start or stop a flight. */
public enum FlightKeys {
    DESTINATION("选择目标 / 改道", GLFW_KEY_GRAVE_ACCENT),
    SETTINGS("打开设置", GLFW_KEY_G),
    INTERRUPT("取消 / 接管（双击）", GLFW_KEY_LEFT_CONTROL);

    private static final long DOUBLE_PRESS_NS = 400_000_000L;
    final String title;
    final int code;
    private KeyMapping mapping;

    FlightKeys(String title, int code) {
        this.title = title;
        this.code = code;
    }

    public static boolean steering() {
        return active != null && active.flying();
    }

    static void register() {
        for (var key : values())
            if (key != INTERRUPT)
                key.mapping =
                        KeyMappingHelper.registerKeyMapping(
                                new KeyMapping(
                                        "key.elytraverse." + key.name().toLowerCase(Locale.ROOT),
                                        key.code,
                                        KeyMapping.Category.MISC));
    }

    private List<Integer> modifiers() {
        return Settings.INSTANCE.modifiers.getOrDefault(name(), List.of());
    }

    // The takeover key is intercepted only during a session. Registering Ctrl
    // as a second vanilla binding could otherwise shadow sprint even on foot.
    private InputConstants.Key primary() {
        if (this == INTERRUPT) {
            int key = Settings.INSTANCE.interrupt;
            if (key == Settings.UNBOUND) return InputConstants.UNKNOWN;
            return InputConstants.Type.KEYSYM.getOrCreate(key < 0 ? code : key);
        }
        return KeyMappingHelper.getBoundKeyOf(mapping);
    }

    static String describe(List<Integer> codes) {
        return codes.stream()
                .map(c -> InputConstants.Type.KEYSYM.getOrCreate(c).getDisplayName().getString())
                .collect(Collectors.joining(" + "));
    }

    boolean unbound() {
        return primary().equals(InputConstants.UNKNOWN);
    }

    String label() {
        if (unbound()) return "未绑定";
        String prefix = describe(modifiers());
        return (prefix.isEmpty() ? "" : prefix + " + ") + primary().getDisplayName().getString();
    }

    String instruction() {
        if (this == INTERRUPT) return unbound() ? "/et stop" : "双击 " + label();
        return this == DESTINATION && unbound() ? "/et start" : label();
    }

    String restore() {
        return bind(List.of(code));
    }

    String bind(List<Integer> keys) {
        var config = Settings.INSTANCE;
        if (config.readOnly) return "设置文件读取失败，已保护原文件";
        var main =
                keys.isEmpty()
                        ? InputConstants.UNKNOWN
                        : InputConstants.Type.KEYSYM.getOrCreate(keys.getLast());
        List<Integer> mods =
                keys.isEmpty() ? List.of() : List.copyOf(keys.subList(0, keys.size() - 1));
        for (var other : values()) {
            if (!keys.isEmpty()
                    && other != this
                    && other.primary().equals(main)
                    && mods.size() == other.modifiers().size()
                    && mods.containsAll(other.modifiers())) return "与「" + other.title + "」重复";
        }
        reset();
        if (this == INTERRUPT)
            config.interrupt = keys.isEmpty() ? Settings.UNBOUND : main.getValue();
        else {
            mapping.setKey(main);
            KeyMapping.resetMapping();
            Minecraft.getInstance().options.save();
        }
        if (mods.isEmpty()) config.modifiers.remove(name());
        else config.modifiers.put(name(), mods);
        if (!config.save()) return "无法保存设置";
        if (keys.isEmpty()) return "";
        if (this == INTERRUPT && main.getValue() == code) return "已绑定 " + instruction();
        for (var other : Minecraft.getInstance().options.keyMappings)
            if (!other.getName().startsWith("key.elytraverse.") && other.matches(main))
                return "已绑定，与游戏按键重叠";
        return "已绑定 " + label();
    }

    private static final Set<Integer> held = new HashSet<>();
    private static final EnumSet<FlightKeys> hits = EnumSet.noneOf(FlightKeys.class);
    private static int launch = -1, ticks;
    private static boolean released, focused, cancelling;
    private static Session selecting, firstTap;
    private static long tappedAt;
    static ChoiceWheel wheel;
    private static Places origin;

    static void reset() {
        held.clear();
        cancelling = false;
        firstTap = null;
        hits.clear();
        clearSelection();
    }

    private static void clearSelection() {
        launch = -1;
        ticks = 0;
        released = false;
        wheel = null;
        origin = null;
        selecting = null;
    }

    private static void press(Minecraft mc, FlightKeys key, int code) {
        if (key == INTERRUPT) {
            long now = System.nanoTime();
            if (active != null && firstTap == active && now - tappedAt <= DOUBLE_PRESS_NS) {
                hits.add(INTERRUPT);
                firstTap = null;
            } else {
                firstTap = active;
                tappedAt = now;
            }
            return;
        }
        firstTap = null;
        if (key == DESTINATION && (active == null || active.canRedirect())) {
            clearSelection();
            selecting = active;
            origin = Places.get(mc);
            launch = code;
            return;
        }
        clearSelection();
        hits.add(key);
    }

    private static ChoiceWheel wheel() {
        if (wheel == null) wheel = new ChoiceWheel(origin.choices());
        return wheel;
    }

    public static boolean scroll(long window, double amount) {
        var mc = Minecraft.getInstance();
        if (launch < 0
                || amount == 0
                || window != mc.getWindow().handle()
                || mc.gui.screen() != null
                || origin == null
                || !origin.valid(mc)) return false;
        wheel().move(amount > 0 ? -1 : 1);
        return true;
    }

    public static boolean key(long window, int action, KeyEvent event) {
        var mc = Minecraft.getInstance();
        if (window != mc.getWindow().handle() || mc.player == null) return false;
        int code = event.key();
        if (code < 0) return false;
        // Consume the entire Escape gesture, including repeats. The destination
        // key may still be down or its release may be queued for the next tick.
        if (code == GLFW_KEY_ESCAPE) {
            if (action == GLFW_PRESS && origin != null && mc.gui.screen() == null) {
                clearSelection();
                firstTap = null;
                cancelling = true;
            }
            if (cancelling) {
                if (action == GLFW_RELEASE) cancelling = false;
                return true;
            }
        }
        if (action == GLFW_RELEASE) {
            held.remove(code);
            if (launch == code) {
                released = true;
                launch = -1;
            }
            return false;
        }
        var screen = mc.gui.screen();
        if (screen instanceof NavigationScreen menu && menu.binding()) return false;
        // Keep the default takeover gesture available while searching for a new point.
        // Never interpret typed characters as custom bindings.
        boolean editing =
                screen instanceof ChatScreen
                        || screen != null && screen.getFocused() instanceof EditBox;
        if (editing && code != GLFW_KEY_LEFT_CONTROL && code != GLFW_KEY_RIGHT_CONTROL) {
            firstTap = null;
            return false;
        }
        boolean digit = code >= GLFW_KEY_0 && code <= GLFW_KEY_9;
        var key = InputConstants.getKey(event);
        if (action != GLFW_PRESS) {
            // Do not let keyboard auto-repeat re-enter through vanilla's click queue.
            if (screen != null) return false;
            if (launch >= 0 && digit) return true;
            for (var k : values())
                if ((k != INTERRUPT || active != null) && k.primary().equals(key)) return true;
            return false;
        }
        if (screen == null && launch >= 0 && digit && origin != null && origin.valid(mc)) {
            wheel().append(code - GLFW_KEY_0);
            return true;
        }
        boolean edge = held.add(code);
        FlightKeys best = null;
        for (var k : values()) {
            if (k == INTERRUPT && active == null
                    || !k.primary().equals(key)
                    || !held.containsAll(k.modifiers())) continue;
            if (screen != null && k != INTERRUPT) continue;
            if (best == null
                    || k.modifiers().size() > best.modifiers().size()
                    || k == INTERRUPT && k.modifiers().size() == best.modifiers().size()) best = k;
        }
        if (best == null) {
            if (!INTERRUPT.modifiers().contains(code)) firstTap = null;
            return false;
        }
        if (edge) press(mc, best, code);
        // A movement binding may also be the double-tap key. Preserve its held state.
        var o = mc.options;
        return !(best == INTERRUPT
                && steering()
                && (o.keyUp.matches(key)
                        || o.keyDown.matches(key)
                        || o.keyLeft.matches(key)
                        || o.keyRight.matches(key)));
    }

    static void tick(Minecraft mc) {
        boolean lost = focused && !mc.isWindowActive();
        focused = mc.isWindowActive();
        // Mouse bindings and programmatic clicks don't pass through KeyboardHandler.
        for (var k : values()) {
            if (k.mapping == null) continue;
            boolean clicked = false;
            while (k.mapping.consumeClick()) clicked = true;
            if (!clicked || k.unbound() || mc.gui.screen() != null) continue;
            if (held.containsAll(k.modifiers())) press(mc, k, Integer.MAX_VALUE);
        }
        if (hits.contains(INTERRUPT)) {
            reset();
            if (active != null && mc.gui.screen() instanceof NavigationScreen)
                mc.gui.setScreen(null);
            stop("CANCELLED");
            return;
        }
        if (active != firstTap || System.nanoTime() - tappedAt > DOUBLE_PRESS_NS) firstTap = null;
        if (lost || mc.player == null || origin != null && !origin.valid(mc)) {
            reset();
            if (lost && active != null && active.automatic() && !active.flying()) stop("CANCELLED");
            return;
        }
        if (mc.gui.screen() != null || mc.isPaused() || mc.gui.overlay() != null) {
            clearSelection();
            hits.clear();
            return;
        }
        if (hits.contains(SETTINGS)) {
            reset();
            mc.gui.setScreen(new NavigationScreen(null, NavigationScreen.Page.STRATEGY));
            return;
        }
        if (hits.contains(DESTINATION)
                && active != null
                && !active.automatic()
                && !active.flying()
                && !active.recording) start(mc, false);
        hits.clear();
        if (launch == Integer.MAX_VALUE && !DESTINATION.mapping.isDown()) released = true;
        if (origin != null && selecting != active) clearSelection();
        if (released) {
            var book = origin;
            var selection = wheel;
            clearSelection();
            if (active != null && !active.canRedirect()) return;
            if (book == null) notifyPlayer(mc, "仅支持未对局域网开放的单人世界");
            else if (selection == null)
                mc.gui.setScreen(new NavigationScreen(null, NavigationScreen.Page.SELECT));
            else if (selection.chosen() != null) choose(mc, selection.chosen(), active);
        } else if (launch >= 0 && origin != null && ++ticks >= 5) wheel();
    }
}
