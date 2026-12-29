package elytraverse.fabric;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Objects;
import java.util.regex.Pattern;

/** One optional JSON integer per server, shared by all its dimensions. */
final class ServerSeed {
    private static final int MAX_BYTES = 128;
    private static final Pattern VALUE = Pattern.compile("[ \t\r\n]*(null|-?(?:0|[1-9][0-9]{0,18}))[ \t\r\n]*");
    private final Path file;
    private Long value;
    private boolean readOnly;

    static ServerSeed forServer(String address) {
        return new ServerSeed(Places.serverSeedFile(address));
    }

    private ServerSeed(Path file) {
        this.file = file;
        try {
            value = read();
        } catch (IOException | RuntimeException error) {
            readOnly = true;
        }
    }

    private Long read() throws IOException {
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return null;
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException();
        try (var input = Files.newInputStream(file)) {
            var bytes = input.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) throw new IOException();
            // Numeric coercion can silently round a seed or truncate a fraction.
            var token = VALUE.matcher(new String(bytes, StandardCharsets.US_ASCII));
            if (!token.matches()) throw new IOException();
            return token.group(1).equals("null") ? null : Long.valueOf(token.group(1));
        }
    }

    Path file() {
        return file;
    }

    Long value() {
        return value;
    }

    boolean readOnly() {
        return readOnly;
    }

    boolean save(Long next) {
        if (readOnly) return false;
        try {
            // Another editor may have replaced or cleared the seed while this menu was open.
            Long latest = read();
            if (!Objects.equals(latest, value)) {
                value = latest;
                if (Objects.equals(latest, next)) return true;
                readOnly = true;
                return false;
            }
        } catch (IOException | RuntimeException error) {
            value = null;
            readOnly = true;
            return false;
        }
        if (!Settings.write(file, next)) return false;
        value = next;
        return true;
    }
}
