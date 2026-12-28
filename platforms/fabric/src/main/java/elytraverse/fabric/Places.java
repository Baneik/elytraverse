package elytraverse.fabric;

import elytraverse.client.Place;

import static elytraverse.fabric.Messages.tr;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

final class Places {
    private final ClientLevel world;
    final Path file;
    private List<Place> saved = List.of();
    private boolean broken;
    private static Places current;

    private Places(Minecraft mc) {
        world = mc.level;
        var server = mc.getSingleplayerServer();
        String origin;
        if (server != null) {
            var save = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
            origin = save + "\n" + server.overworld().getSeed();
        } else {
            origin = "server\n" + mc.getCurrentServer().ip.strip().toLowerCase(Locale.ROOT);
        }
        String scope = origin + "\n" + GameData.dimension(world);
        var id = UUID.nameUUIDFromBytes(scope.getBytes(StandardCharsets.UTF_8));
        file = Settings.ROOT.resolve("places").resolve(id + ".json");
        reload();
    }

    static Places get(Minecraft mc) {
        if (!Elytraverse.available(mc)) return null;
        if (current == null || !current.valid(mc)) current = new Places(mc);
        return current;
    }

    static void reset() {
        current = null;
    }

    boolean valid(Minecraft mc) {
        return mc.level == world && Elytraverse.available(mc);
    }

    void reload() {
        try {
            var items =
                    Files.notExists(file)
                            ? List.<Place>of()
                            : List.of(Settings.read(file, Place[].class));
            var pins = new HashSet<Integer>();
            for (var item : items)
                if (item.source() != null || item.pin() > 0 && !pins.add(item.pin()))
                    throw new IllegalArgumentException();
            saved = items;
            broken = false;
        } catch (IOException | RuntimeException error) {
            saved = List.of();
            broken = true;
        }
    }

    String warning() {
        return broken ? tr("places.read_only") : "";
    }

    List<Place> ordered() {
        return saved.stream()
                .sorted(Comparator.comparingInt(p -> p.pin() == 0 ? Integer.MAX_VALUE : p.pin()))
                .toList();
    }

    List<Place> choices() {
        var all = new ArrayList<>(ordered());
        if (MapPoints.installed())
            for (var item : MapPoints.read(world).items()) if (item.y() != null) all.add(item);
        return List.copyOf(all);
    }

    int freePin() {
        var pins = new HashSet<Integer>();
        for (var entry : saved) pins.add(entry.pin());
        int n = 1;
        while (pins.contains(n)) n++;
        return n;
    }

    boolean replace(Place old, Place next) {
        if (broken || !valid(Minecraft.getInstance())) return false;
        var list = new ArrayList<>(saved);
        int index = 0;
        if (old != null) {
            // Equal-looking entries may refer to two independently saved rows.
            while (index < list.size() && list.get(index) != old) index++;
            if (index == list.size()) return false;
            list.remove(index);
        }
        if (next != null) list.add(index, next);
        if (!Settings.write(file, list)) return false;
        saved = List.copyOf(list);
        return true;
    }
}
