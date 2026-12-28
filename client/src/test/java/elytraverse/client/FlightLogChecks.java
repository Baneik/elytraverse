package elytraverse.client;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.util.Comparator;

final class FlightLogChecks {
    private static FlightLogs run(Path root, int index) throws IOException {
        var logs = new FlightLogs(root, "2026-01-01T00-00-00Z-%06x".formatted(index), 16);
        logs.finish("{}");
        Files.setLastModifiedTime(logs.directory.resolve("summary.json"), FileTime.fromMillis(index * 1000L));
        return logs;
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    static void run() throws IOException {
        var root = Files.createTempDirectory("elytraverse-logs-");
        try {
            var legacy = Files.createDirectory(root.resolve("2025-01-01T00-00-00.001Z-a1b2c3"));
            Files.writeString(legacy.resolve("events.jsonl"), "old");
            var extra = run(root, 1);
            Files.writeString(extra.directory.resolve("notes.txt"), "mine");
            var nested = run(root, 2);
            Files.createDirectory(nested.directory.resolve("folder"));
            var other = Files.createDirectory(root.resolve("not-a-run"));
            Files.writeString(other.resolve("summary.json"), "{}");
            var oldest = run(root, 3);
            var middle = run(root, 4);
            var newest = run(root, 5);
            newest.rotate(2, 100);
            check(!Files.exists(oldest.directory) && Files.exists(middle.directory), "count rotation");
            Files.writeString(middle.directory.resolve("observed.txt"), "abcdefghi");
            newest.rotate(8, 12);
            check(!Files.exists(middle.directory) && Files.exists(newest.directory), "size rotation");
            check(Files.exists(legacy.resolve("events.jsonl")) && Files.exists(other.resolve("summary.json"))
                    && Files.exists(extra.directory.resolve("summary.json"))
                    && Files.exists(nested.directory.resolve("summary.json")), "protected directories");

            var small = new FlightLogs(root, "2026-01-01T00-00-01Z-000006", 10);
            try (var buffered = small.writer("events.jsonl")) {
                buffered.write("hello");
                check(Files.size(small.directory.resolve("events.jsonl")) == 0, "no per-row flush");
            }
            small.write("observed.txt", "12345");
            try {
                small.write("partial.flight", "x");
                throw new AssertionError("shared trace budget");
            } catch (FlightLogs.Full expected) {
                check(Files.size(small.directory.resolve("partial.flight")) == 0, "trace exceeded cap");
            }
            small.finish("{}");
            small.rotate(1, 80);
            check(Files.exists(small.directory.resolve("summary.json"))
                    && !Files.exists(newest.directory), "summary survives exhausted budget");

            var history = root.resolve("history");
            for (int i = 0; i < 70; i++) run(history, i).rotate();
            try (var runs = Files.list(history)) {
                check(runs.count() == 64, "production segment count");
            }
            check(Files.notExists(history.resolve("2026-01-01T00-00-00Z-000005"))
                    && Files.exists(history.resolve("2026-01-01T00-00-00Z-000006/summary.json")),
                    "oldest segments retire first");
        } finally {
            try (var paths = Files.walk(root)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }
}
