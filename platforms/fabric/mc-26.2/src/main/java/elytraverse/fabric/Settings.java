package elytraverse.fabric;

import elytraverse.client.Place;
import elytraverse.core.Endurance;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Preferences are global. Place files are keyed separately for each local save and dimension. */
final class Settings {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    static final Path ROOT = FabricLoader.getInstance().getConfigDir().resolve("elytraverse");
    private static final Path FILE = ROOT.resolve("settings.json");
    static final Settings INSTANCE = load();

    int delay = 40, cap = -1;
    boolean endurance, diagnostics;
    transient boolean batch;
    int cycleFloor = Endurance.DEFAULT_FLOOR;
    static final int MIN_FLOOR = -64, MAX_FLOOR = 512;
    boolean autoThirdPerson, showRoute = true, restore = true;
    int detail, trail, marker, opacity = 75;
    int barX = 50, barY, listX = 100, listY = 50;
    Map<String, List<Integer>> modifiers = new HashMap<>();
    // Older profiles use -1 to follow the old launch key. They now get the default Ctrl.
    static final int UNBOUND = -2;
    int interrupt = -1;
    transient boolean readOnly;

    static Settings load() {
        try {
            if (Files.notExists(FILE)) return new Settings();
            var s =
                    Objects.requireNonNull(
                            JSON.fromJson(Files.readString(FILE), Settings.class));
            s.delay = Math.max(0, s.delay);
            s.cap = Math.clamp(s.cap, -1, RocketSupply.MAX);
            if (s.cycleFloor < MIN_FLOOR || s.cycleFloor > MAX_FLOOR)
                s.cycleFloor = Endurance.DEFAULT_FLOOR;
            s.opacity = Math.clamp(s.opacity, 0, 100);
            s.detail = Math.clamp(s.detail, 0, 2);
            s.trail = Math.clamp(s.trail, 0, 4);
            s.marker = Math.clamp(s.marker, 0, 3);
            if (s.interrupt != UNBOUND && (s.interrupt < 32 || s.interrupt > 348)) s.interrupt = -1;
            s.modifiers
                    .values()
                    .removeIf(
                            v ->
                                    v == null
                                            || v.stream()
                                                    .anyMatch(k -> k == null || k < 32 || k > 348));
            return s;
        } catch (IOException | RuntimeException e) {
            var defaults = new Settings();
            defaults.readOnly = true;
            return defaults;
        }
    }

    boolean save() {
        return !readOnly && write(FILE, this);
    }

    static <T> T read(Path path, Class<T> type) throws IOException {
        return Objects.requireNonNull(JSON.fromJson(Files.readString(path), type));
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
