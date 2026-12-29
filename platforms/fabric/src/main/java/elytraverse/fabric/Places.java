package elytraverse.fabric;

import elytraverse.client.Place;
import elytraverse.client.RouteCache;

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
    final RouteCache routes = new RouteCache();
    final SeedPrediction prediction = new SeedPrediction();
    final Path file;
    private Long seed;
    private List<Place> saved = List.of();
    private boolean broken;
    private static Places current;

    Places(ClientLevel world, Path file) {
        this.world = world;
        this.file = file;
        reload();
    }

    private static Places open(Minecraft mc) {
        String dimension = GameData.dimension(mc.level);
        var server = mc.getSingleplayerServer();
        if (server == null) {
            String address = mc.getCurrentServer().ip;
            var places = new Places(mc.level, serverFile(address, dimension));
            places.seed = ServerSeed.forServer(address).value();
            return places;
        }
        long seed = server.overworld().getSeed();
        var save = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
        var places = new Places(mc.level, scopedFile("places", save + "\n" + seed + "\n" + dimension));
        places.seed = seed;
        return places;
    }

    private static String serverScope(String address) {
        return "server\n" + address.strip().toLowerCase(Locale.ROOT);
    }

    static Path serverFile(String address, String dimension) {
        return scopedFile("places", serverScope(address) + "\n" + dimension);
    }

    static Path serverSeedFile(String address) {
        return scopedFile("seeds", serverScope(address));
    }

    private static Path scopedFile(String folder, String scope) {
        var id = UUID.nameUUIDFromBytes(scope.getBytes(StandardCharsets.UTF_8));
        return Settings.ROOT.resolve(folder).resolve(id + ".json");
    }

    static Places get(Minecraft mc) {
        if (!Elytraverse.available(mc)) return null;
        if (current == null || !current.valid(mc)) {
            reset();
            current = open(mc);
        }
        return current;
    }

    Long seed() {
        return seed;
    }

    static void syncSeed(Minecraft mc, Long seed) {
        // The editor remains usable after server flight has been switched off.
        if (current == null || current.world != mc.level || !Elytraverse.remote(mc)
                || Objects.equals(current.seed, seed)) return;
        current.prediction.clear();
        current.routes.clear();
        current.seed = seed;
    }

    static void reset() {
        if (current != null) current.prediction.clear();
        current = null;
    }

    boolean valid(Minecraft mc) {
        return mc.level == world && Elytraverse.available(mc);
    }

    void reload() {
        try {
            var items = Files.notExists(file) ? List.<Place>of() : Settings.readPlaces(file);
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
