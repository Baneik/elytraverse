package elytraverse.fabric;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

/** Share flight preferences and the optional seed across dimensions, but never between worlds. */
public final class ServerScope {
    private static final Map<ServerData, ServerScope> realms = new WeakHashMap<>();
    private static String lastAddress;
    private static ServerScope lastServer;
    private final String key;
    final UUID id;

    private ServerScope(String key) {
        this.key = key;
        id = identifier(key);
    }

    static UUID identifier(String key) {
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
    }

    static ServerScope address(String address) {
        return new ServerScope("server\n" + address.strip().toLowerCase(Locale.ROOT));
    }

    // The connection thread receives a temporary endpoint. Bind the original
    // identity to that exact ServerData so a failed join cannot affect the next one.
    public static synchronized void rememberRealm(ServerData data, long realm, int slot) {
        if (realm > 0) realms.put(data, new ServerScope("realm\n" + realm + "\n" + slot));
    }

    static synchronized ServerScope of(ServerData data) {
        if (data == null) return null;
        if (data.isRealm()) return realms.get(data);
        if (data.ip.isBlank()) return null;
        if (!data.ip.equals(lastAddress)) {
            lastAddress = data.ip;
            lastServer = address(data.ip);
        }
        return lastServer;
    }

    static ServerScope connected(Minecraft mc) {
        if (mc.player == null || mc.level == null || mc.getSingleplayerServer() != null
                || mc.getConnection() == null || !mc.getConnection().getConnection().isConnected())
            return null;
        return of(mc.getCurrentServer());
    }

    Path places(String dimension) {
        return Places.file(key + "\n" + dimension);
    }

    ServerSeed seed() {
        return new ServerSeed(Settings.ROOT.resolve("seeds").resolve(id + ".json"));
    }
}
