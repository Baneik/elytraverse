package elytraverse.client;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/** One segment, owned by the journal's single IO thread. */
public final class FlightLogs {
    private static final int MIB = 1024 * 1024;
    private static final int RUNS = 64;
    private static final long TOTAL_BYTES = 64L * MIB;
    private static final Pattern RUN = Pattern.compile(
            "[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}-[0-9]{2}-[0-9]{2}([.][0-9]{1,9})?Z-[a-f0-9]{6}");
    private static final Set<String> FILES = Set.of(
            "summary.json", "events.jsonl", "departure.view", "input.task", "preview.flight",
            "observed.txt", "diversion-observed.txt", "partial.flight", "selected.flight",
            "arrival.flight", "diversion.flight");

    public static final class Full extends IOException {
        private Full() { super("Flight trace size limit reached"); }
    }

    public final Path directory;
    private long remaining;
    private boolean created;

    public FlightLogs(Path root) {
        this(root, Instant.now().toString().replace(':', '-') + "-"
                + UUID.randomUUID().toString().substring(0, 6), 32L * MIB);
    }

    FlightLogs(Path root, String name, long bytes) {
        directory = root.toAbsolutePath().normalize().resolve(name);
        remaining = bytes;
    }

    private void create() throws IOException {
        if (created) return;
        Files.createDirectories(directory.getParent());
        Files.createDirectory(directory);
        created = true;
    }

    // All trace files share one byte budget. The end summary has its own small, bounded payload.
    public BufferedWriter writer(String file) throws IOException {
        if (!FILES.contains(file) || file.equals("summary.json")) throw new IllegalArgumentException(file);
        create();
        var stream = new FilterOutputStream(Files.newOutputStream(directory.resolve(file), CREATE_NEW)) {
            @Override public void write(byte[] data, int offset, int length) throws IOException {
                if (length > remaining) throw new Full();
                out.write(data, offset, length);
                remaining -= length;
            }

            @Override public void write(int value) throws IOException {
                if (remaining == 0) throw new Full();
                out.write(value);
                remaining--;
            }
        };
        return new BufferedWriter(new OutputStreamWriter(
                new BufferedOutputStream(stream, 65536), StandardCharsets.UTF_8));
    }

    public void write(String file, CharSequence text) throws IOException {
        try (var writer = writer(file)) {
            writer.append(text);
        }
    }

    public void finish(String summary) throws IOException {
        create();
        Files.writeString(directory.resolve("summary.json"), summary, CREATE_NEW);
    }

    public void rotate() throws IOException {
        rotate(RUNS, TOTAL_BYTES);
    }

    private record Run(Path path, long time, long size, List<Path> files) {}

    // Only completed journals from this format qualify. Never descend into extra directories,
    // follow links, or remove a run that contains a player's own files.
    private static Run inspect(Path path) throws IOException {
        if (!RUN.matcher(path.getFileName().toString()).matches()) return null;
        var attrs = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (!attrs.isDirectory() || attrs.isOther() || attrs.isSymbolicLink()) return null;
        Path summary = path.resolve("summary.json");
        if (!Files.isRegularFile(summary, NOFOLLOW_LINKS)) return null;
        long size = 0;
        var files = new ArrayList<Path>();
        try (var children = Files.newDirectoryStream(path)) {
            for (var file : children) {
                if (!FILES.contains(file.getFileName().toString())) return null;
                var a = Files.readAttributes(file, BasicFileAttributes.class, NOFOLLOW_LINKS);
                if (!a.isRegularFile() || a.isOther() || a.isSymbolicLink()) return null;
                size += a.size();
                if (!file.equals(summary)) files.add(file);
            }
        }
        files.add(summary);
        return new Run(path, Files.getLastModifiedTime(summary, NOFOLLOW_LINKS).toMillis(), size, files);
    }

    void rotate(int limit, long bytes) throws IOException {
        var root = directory.getParent();
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return;
        var runs = new ArrayList<Run>();
        try (var dirs = Files.newDirectoryStream(root)) {
            for (var dir : dirs) {
                try {
                    var run = inspect(dir);
                    if (run != null) runs.add(run);
                } catch (IOException ignored) {
                    // A locked or disappearing directory must not prevent other runs from rotating.
                }
            }
        }
        runs.sort(Comparator.comparing((Run r) -> r.path().equals(directory))
                .thenComparingLong(Run::time).thenComparing(Run::path).reversed());
        int kept = 0;
        for (var run : runs) {
            if (++kept <= limit && (run.size() <= bytes || run.path().equals(directory))) {
                bytes -= run.size();
                continue;
            }
            // Once the newest retained prefix fills the budget, retire the rest in age order.
            bytes = 0;
            try {
                for (var file : run.files()) Files.delete(file);
                Files.delete(run.path());
            } catch (IOException e) {
                System.getLogger("elytraverse").log(System.Logger.Level.WARNING,
                        "Could not retire a flight log", e);
            }
        }
    }
}
