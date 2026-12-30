package elytraverse.fabric;

import elytraverse.client.Place;
import elytraverse.core.Endurance;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.blaze3d.platform.InputConstants;
import com.google.gson.GsonBuilder;

import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Server flight is opt-in per server. Store only opaque IDs in the global settings. */
final class Settings {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    static final Path ROOT = FabricLoader.getInstance().getConfigDir().resolve("elytraverse");
    private static final Path FILE = ROOT.resolve("settings.json");
    static final Settings INSTANCE = load();

    int delay = 40, cap = -1;
    boolean endurance, diagnostics, disconnectOnDiversion;
    private Set<UUID> enabledServers = new HashSet<>();
    transient boolean batch;
    static final int NETHER_ROOF_Y = 128, DEFAULT_NETHER_FLOOR = 160;
    int cycleFloor = Endurance.DEFAULT_FLOOR, netherFloor = DEFAULT_NETHER_FLOOR;
    static final int MIN_FLOOR = -64, MAX_FLOOR = 512;
    boolean autoThirdPerson, showRoute = true, restore = true;
    int detail, trail, marker, opacity = 75;
    int barX = 50, barY, listX = 100, listY = 50;
    transient Map<String, List<Integer>> modifiers = new HashMap<>();
    // Older profiles use -1 to follow the old launch key. They now get the default Ctrl.
    static final int UNBOUND = -2;
    transient int interrupt = -1;
    transient boolean readOnly;

    static Settings load() {
        try {
            if (Files.notExists(FILE)) return new Settings();
            var data = JSON.fromJson(Files.readString(FILE), JsonObject.class);
            var s = JSON.fromJson(data, Settings.class);
            if (s.enabledServers == null) s.enabledServers = new HashSet<>();
            s.delay = Math.max(0, s.delay);
            s.cap = Math.clamp(s.cap, -1, RocketSupply.MAX);
            if (s.cycleFloor < MIN_FLOOR || s.cycleFloor > MAX_FLOOR)
                s.cycleFloor = Endurance.DEFAULT_FLOOR;
            if (s.netherFloor < NETHER_ROOF_Y || s.netherFloor > MAX_FLOOR)
                s.netherFloor = DEFAULT_NETHER_FLOOR;
            s.opacity = Math.clamp(s.opacity, 0, 100);
            s.detail = Math.clamp(s.detail, 0, 2);
            s.trail = Math.clamp(s.trail, 0, 4);
            s.marker = Math.clamp(s.marker, 0, 3);
            if (data.has("interrupt")) s.interrupt = keyCode(data.get("interrupt").getAsString());
            if (data.has("modifiers")) data.getAsJsonObject("modifiers").entrySet().forEach(entry -> {
                var keys = new ArrayList<Integer>();
                for (var raw : entry.getValue().getAsJsonArray()) {
                    int key = keyCode(raw.getAsString());
                    if (key <= 0) return;
                    keys.add(key);
                }
                s.modifiers.put(entry.getKey(), List.copyOf(keys));
            });
            return s;
        } catch (IOException | RuntimeException e) {
            var defaults = new Settings();
            defaults.readOnly = true;
            return defaults;
        }
    }

    // Store keyboard names, since SDL and GLFW can assign the same number to
    // unrelated keys. Negative sentinels preserve default and explicit unbound.
    private static String keyName(int code) {
        return code < 0 ? Integer.toString(code) : InputConstants.UNKNOWN.getType().getOrCreate(code).getName();
    }

    static int keyCode(String name) {
        if (name.equals(Integer.toString(UNBOUND))) return UNBOUND;
        try {
            if (!name.startsWith("key.keyboard.")) {
                int code = Integer.parseInt(name);
                if (code < 32 || code > 348) return -1;
                if (InputConstants.KEY_A == 65) return code;
                name = "key.keyboard." + legacyKey(code);
            }
            if (name.equals("key.keyboard.keypad.decimal") && InputConstants.KEY_A != 65)
                name = "key.keyboard.keypad.period";
            if (name.equals("key.keyboard.keypad.period") && InputConstants.KEY_A == 65)
                name = "key.keyboard.keypad.decimal";
            var key = InputConstants.getKey(name);
            return key.getValue() > 0 && key.getName().equals(name) ? key.getValue() : -1;
        } catch (IllegalArgumentException e) {
            return -1;
        }
    }

    private static String legacyKey(int code) {
        if (code >= 65 && code <= 90) return Character.toString('a' + code - 65);
        if (code >= 48 && code <= 57) return Character.toString(code);
        if (code >= 290 && code <= 314) return "f" + (code - 289);
        if (code >= 320 && code <= 329) return "keypad." + (code - 320);
        if (code >= 256 && code <= 269)
            return "escape enter tab backspace insert delete right left down up page.up page.down home end"
                    .split(" ")[code - 256];
        if (code >= 280 && code <= 284)
            return "caps.lock scroll.lock num.lock print.screen pause".split(" ")[code - 280];
        if (code >= 330 && code <= 336)
            return "keypad." + "period divide multiply subtract add enter equal".split(" ")[code - 330];
        if (code >= 340 && code <= 348)
            return "left.shift left.control left.alt left.win right.shift right.control right.alt right.win menu"
                    .split(" ")[code - 340];
        return switch (code) {
            case 32 -> "space";
            case 39 -> "apostrophe";
            case 44 -> "comma";
            case 45 -> "minus";
            case 46 -> "period";
            case 47 -> "slash";
            case 59 -> "semicolon";
            case 61 -> "equal";
            case 91 -> "left.bracket";
            case 92 -> "backslash";
            case 93 -> "right.bracket";
            case 96 -> "grave.accent";
            case 161, 162 -> "world." + (code - 160);
            default -> "unknown";
        };
    }

    boolean enabled(ServerScope server) {
        return server != null && enabledServers.contains(server.id);
    }

    boolean toggle(ServerScope server) {
        boolean wasEnabled = enabledServers.remove(server.id);
        if (!wasEnabled) enabledServers.add(server.id);
        if (save()) return true;
        if (wasEnabled) enabledServers.add(server.id);
        else enabledServers.remove(server.id);
        return false;
    }

    boolean save() {
        if (readOnly) return false;
        var data = JSON.toJsonTree(this).getAsJsonObject();
        data.addProperty("interrupt", keyName(interrupt));
        var chords = new JsonObject();
        modifiers.forEach((name, keys) -> {
            var values = new JsonArray();
            for (int key : keys) values.add(keyName(key));
            chords.add(name, values);
        });
        data.add("modifiers", chords);
        return write(FILE, data);
    }

    static List<Place> readPlaces(Path path) throws IOException {
        var rows = Objects.requireNonNull(JSON.fromJson(Files.readString(path), JsonArray.class));
        var places = new ArrayList<Place>(rows.size());
        for (var row : rows) {
            var data = row.getAsJsonObject();
            // Gson defaults absent primitives to zero and its tree reader truncates fractional ints.
            for (String field : List.of("x", "y", "z", "pin")) {
                if (field.equals("pin") && !data.has(field)) continue;
                if (!(data.get(field) instanceof JsonPrimitive value) || !value.isNumber())
                    throw new IllegalArgumentException("Missing numeric field: " + field);
                value.getAsBigDecimal().intValueExact();
            }
            places.add(JSON.fromJson(data, Place.class));
        }
        return List.copyOf(places);
    }

    static boolean write(Path path, Object value) {
        try {
            Files.createDirectories(path.getParent());
            Path temp = Files.createTempFile(path.getParent(), "lab-", ".tmp");
            try {
                Files.writeString(temp, JSON.toJson(value));
                try {
                    Files.move(
                            temp,
                            path,
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
                }
                return true;
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }
}
