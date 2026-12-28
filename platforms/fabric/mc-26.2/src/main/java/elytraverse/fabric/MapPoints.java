package elytraverse.fabric;

import elytraverse.client.Place;

import static elytraverse.fabric.Messages.tr;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.resources.Identifier;

import java.util.*;

record MapPoints(List<Place> items, String hint) {
    static boolean installed() {
        return FabricLoader.getInstance().isModLoaded("xaerominimap");
    }

    // Read only the active dimension. Xaero can show another world in its own browser.
    static MapPoints read(ClientLevel level) {
        var player = Minecraft.getInstance().player;
        for (var effect : player.getActiveEffectsMap().keySet())
            if (effect.is(Identifier.fromNamespaceAndPath("xaerominimap", "no_waypoints"))
                    || effect.is(
                            Identifier.fromNamespaceAndPath(
                                    "xaerominimap", "no_waypoints_harmful")))
                return new MapPoints(List.of(), tr("map.denied"));
        try {
            var minimap =
                    Class.forName("xaero.hud.minimap.BuiltInHudModules")
                            .getField("MINIMAP")
                            .get(null);
            var session = call(minimap, "getCurrentSession");
            var world =
                    session == null ? null : call(call(session, "getWorldManager"), "getAutoWorld");
            if (world == null || !level.dimension().equals(call(world, "getDimId")))
                return new MapPoints(List.of(), tr("map.wait"));
            var groups = new LinkedHashSet<>();
            groups.add(call(world, "getCurrentWaypointSet"));
            for (Object group : (Iterable<?>) call(world, "getIterableWaypointSets"))
                groups.add(group);
            groups.remove(null);
            var items = new ArrayList<Place>();
            for (var group : groups) {
                String label = (String) call(group, "getName");
                if ("gui.xaero_default".equals(label)) label = I18n.get(label);
                for (Object point : (Iterable<?>) call(group, "getWaypoints")) {
                    if ((boolean) call(point, "isDisabled")) continue;
                    var name = (String) call(point, "getLocalizedName");
                    Integer y =
                            (boolean) call(point, "isYIncluded")
                                    ? (Integer) call(point, "getY")
                                    : null;
                    try {
                        items.add(
                                new Place(
                                        name.isBlank() ? tr("map.unnamed") : name,
                                        (int) call(point, "getX"),
                                        y,
                                        (int) call(point, "getZ"),
                                        0,
                                        "Xaero · " + label));
                    } catch (IllegalArgumentException ignored) {
                        // Keep the rest of the group usable if a point is out of bounds.
                    }
                }
            }
            return new MapPoints(List.copyOf(items), tr("map.empty"));
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            return new MapPoints(List.of(), tr("map.error"));
        }
    }

    private static Object call(Object obj, String method) throws ReflectiveOperationException {
        return obj.getClass().getMethod(method).invoke(obj);
    }
}
