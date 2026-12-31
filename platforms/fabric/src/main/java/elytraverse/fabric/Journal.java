package elytraverse.fabric;

import elytraverse.client.FlightLogs;
import elytraverse.core.Cruise;
import elytraverse.core.FlightPolicy;
import elytraverse.core.Guidance;
import elytraverse.core.Physics;
import elytraverse.core.Plan;
import elytraverse.core.Planner;
import elytraverse.core.Replay;
import elytraverse.core.Scenario;
import elytraverse.core.Terrain;
import elytraverse.core.Vec;

import static elytraverse.fabric.Controls.*;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import elytraverse.core.Terrain.*;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.EntitySelector;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Keep a bounded in-memory report. Only explicit traces stream data during flight. */
final class Journal {
    private static final Gson JSON =
            new GsonBuilder().disableHtmlEscaping().serializeNulls().create();
    private static final ExecutorService IO =
            Executors.newSingleThreadExecutor(
                    Thread.ofPlatform().daemon().name("elytraverse-journal").factory());
    private static final int TAIL_TICKS = 40;
    private static final int MAX_PENDING = 256;
    private static final System.Logger LOGGER = System.getLogger("elytraverse");
    static volatile Path latest;
    final String name;
    final Path directory;
    final boolean detailed;
    private final boolean batch;
    private final FlightLogs files;
    private final Map<String, Object> summary = new LinkedHashMap<>();
    private final ArrayDeque<Motion> tail = new ArrayDeque<>(TAIL_TICKS);
    private final AtomicInteger pending = new AtomicInteger();
    private BufferedWriter out, observations;
    private String observationFile;
    private int ignitions;
    volatile String error;
    private final long origin = System.nanoTime();
    private boolean closed;
    private int rows;
    private double maxDrift;
    private int firstDrift = -1;
    private final ArrayList<Scenario.Control> commands = new ArrayList<>();
    private final Map<Integer, Integer> burns = new TreeMap<>();
    private Scenario.Push push;
    private int burnStart;
    private boolean thrust;
    private Integer pendingSlow;
    private final Map<Integer, Integer> slowUpdates = new LinkedHashMap<>();

    record Sample(
            int playerTick,
            Vec p,
            Vec v,
            Physics.Look look,
            boolean grounded,
            boolean gliding,
            boolean horizontalCollision,
            boolean verticalCollision,
            int wings,
            int level,
            int count,
            float health,
            float fallDistance,
            int slowFallingTicks,
            boolean use,
            boolean jump,
            boolean forward,
            boolean back,
            boolean left,
            boolean right,
            boolean sprint,
            boolean sneak) implements elytraverse.client.FlightMonitor.Sample {
        static Sample capture(LocalPlayer player) {
            var options = net.minecraft.client.Minecraft.getInstance().options;
            return new Sample(
                    player.tickCount,
                    position(player),
                    velocity(player),
                    Controls.look(player),
                    player.onGround(),
                    player.isFallFlying(),
                    player.horizontalCollision,
                    player.verticalCollision,
                    Controls.wings(player),
                    Controls.level(player),
                    player.getMainHandItem().getCount(),
                    player.getHealth(),
                    (float) player.fallDistance,
                    FlightEffects.slowFallingTicks(player),
                    options.keyUse.isDown(),
                    options.keyJump.isDown(),
                    options.keyUp.isDown(),
                    options.keyDown.isDown(),
                    options.keyLeft.isDown(),
                    options.keyRight.isDown(),
                    options.keySprint.isDown(),
                    options.keyShift.isDown());
        }
    }

    // No key states, player names or terrain dumps in ordinary reports.
    private record Motion(int tick, Vec position, Vec velocity, Physics.Look look,
            Vec expectedPosition, Vec expectedVelocity, boolean thrust, String fault) {}

    record Residual(
            Vec move,
            Vec coast,
            Vec boost,
            double moveError,
            double coastError,
            double boostError,
            String inferred) {}

    private static Residual infer(Sample before, Sample after, Scenario.Control command) {
        if (!(before.gliding || after.gliding)
                || before.grounded
                        && !(command != null && command.actions().contains(Scenario.Action.DEPLOY)))
            return null;
        var off = Physics.glide(before.v, after.look, false, before.slowFallingTicks > 0);
        var on = Physics.glide(before.v, after.look, true, before.slowFallingTicks > 0);
        double move = Guidance.dist(before.p.add(off.move()), after.p);
        double a = Guidance.dist(off.velocity(), after.v),
                b = Guidance.dist(on.velocity(), after.v);
        String label =
                after.grounded || after.horizontalCollision || move > .01
                        ? "CONTACT_OR_MISMATCH"
                        : Math.min(a, b) > Guidance.NOISE || Math.abs(a - b) < .00001
                                ? "UNKNOWN"
                                : a < b ? "COAST" : "BOOST";
        return new Residual(off.move(), off.velocity(), on.velocity(), move, a, b, label);
    }

    Journal(String kind, String dimension, Sample start, boolean detailed) {
        this.detailed = detailed;
        batch = Settings.INSTANCE.batch;
        var loader = FabricLoader.getInstance();
        files = new FlightLogs(loader.getGameDir().resolve("logs").resolve("elytraverse"));
        directory = files.directory;
        name = directory.getFileName().toString();
        String version = loader.getModContainer("elytraverse").orElseThrow()
                .getMetadata().getVersion().getFriendlyString();
        String minecraft = loader.getModContainer("minecraft").orElseThrow()
                .getMetadata().getVersion().getFriendlyString();
        summary.put("schema", 1);
        summary.put("minecraft", minecraft);
        summary.put("remote", Elytraverse.remote(net.minecraft.client.Minecraft.getInstance()));
        summary.put("mod", version);
        summary.put("dimension", dimension);
        summary.put("mode", kind);
        summary.put("detailed", detailed);
        summary.put("origin", start.p());
        if (!detailed) return;
        submit(() -> out = files.writer("events.jsonl"));
        event(
                "begin",
                "schema",
                1,
                "mode",
                kind,
                "dimension",
                dimension,
                "initial",
                start,
                "minecraft",
                minecraft,
                "mod",
                version,
                "budget",
                Planner.DEFAULT_STEPS,
                "assumedAckDelay",
                Plan.ACK,
                "assumedThrustDelay",
                Plan.DELAY);
    }

    private interface Write {
        void run() throws IOException;
    }

    void decision(int tick, String status, Cruise.Evidence evidence) {
        summary.put("decisionTick", tick);
        summary.put("decisionStatus", status);
        summary.put("evidence", evidence);
    }

    boolean tracing() {
        return detailed && error == null;
    }

    private void failed(Exception e) {
        if (error != null) return;
        error = e instanceof FlightLogs.Full ? "TRACE_LIMIT" : "LOG_ERROR";
        if (e instanceof FlightLogs.Full) LOGGER.log(System.Logger.Level.WARNING, e.getMessage());
        else LOGGER.log(System.Logger.Level.WARNING, "Flight trace stopped", e);
    }

    private void submit(Write action) {
        if (!tracing()) return;
        // Back pressure must never stall the client or interrupt steering.
        if (pending.get() >= MAX_PENDING) {
            error = "TRACE_BACKLOG";
            return;
        }
        pending.incrementAndGet();
        IO.execute(() -> {
            try {
                if (error == null) action.run();
            } catch (IOException | RuntimeException e) {
                failed(e);
            } finally {
                pending.decrementAndGet();
            }
        });
    }

    void event(String event, Object... kv) {
        if (closed) return;
        if (event.equals("ignite")) ignitions++;
        if (event.equals("start")) summary.put("started", true);
        boolean retain = switch (event) {
            case "target", "plan", "redirect", "resume", "continue", "invalidation", "exception",
                    "velocityDrift", "pushRecovery", "diversion", "nearby", "support", "refused", "equip", "wingSwap", "restoreChest", "cruise",
                    "disconnectOnDiversion", "damage" -> true;
            default -> false;
        };
        if (!retain && !tracing()) return;
        var row = new LinkedHashMap<String, Object>();
        row.put("event", event);
        row.put("ns", System.nanoTime() - origin);
        for (int i = 0; i < kv.length; i += 2) row.put((String) kv[i], kv[i + 1]);
        if (retain) summary.put(event, row);
        if (tracing()) submit(() -> {
            out.write(JSON.toJson(row));
            out.newLine();
        });
    }

    // A post-move overlap is evidence for a possible push, not proof of its cause.
    // Copy only the type and position. Never pass live entities to the IO thread.
    void drift(LocalPlayer player, Sample actual, Replay.Frame frame) {
        record Contact(String type, Vec position) {}

        var contacts = new ArrayList<Contact>();
        // On the client, only the local player can be the recipient of a push.
        // Query from the other entity's perspective, as its tick does.
        for (var entity :
                player.level().getEntities(
                        player,
                        player.getBoundingBox(),
                        e -> e.isPushable() && EntitySelector.pushableBy(e).test(player)))
            contacts.add(
                    new Contact(
                            entity.getType().getDescriptionId(),
                            new Vec(entity.getX(), entity.getY(), entity.getZ())));
        event(
                "velocityDrift",
                "playerTick",
                actual.playerTick(),
                "delta",
                actual.v().add(frame.velocity().scale(-1)),
                "pushable",
                contacts);
    }

    private final Map<Terrain.Cell, Terrain.Block> previous = new HashMap<>();
    private boolean moving;
    private boolean diverted;
    private String rocketLevels = "";
    private Integer cycleFloor;
    private List<Cruise.Passage> passages = List.of();

    void push(int tick, Sample actual) {
        if (tracing()) push = new Scenario.Push(tick, actual.p(), actual.v());
    }

    void departure(Scenario task, Map<Cell, Block> view, Map<Column, Integer> columns,
            String levels, Integer floor, List<Cruise.Passage> hints) {
        if (!tracing()) return;
        rocketLevels = levels;
        cycleFloor = floor;
        passages = List.copyOf(hints);
        var initial = new LinkedHashMap<>(view);
        var heights = new LinkedHashMap<>(columns);
        submit(
                () -> {
                    var b = new StringBuilder(taskText(task));
                    appendHeights(b, 0, heights);
                    initial.forEach(
                            (cell, block) ->
                                    appendEdit(
                                            b,
                                            0,
                                            new Scenario.Edit(new Terrain.Box(cell, cell), block)));
                    files.write("departure.view", b);
                });
    }

    void observation(Map<Terrain.Cell, Terrain.Block> cells, int tick) {
        observation(cells, tick, Map.of());
    }

    void observation(Map<Cell, Block> cells, int tick, Map<Column, Integer> columns) {
        observation(cells, tick, columns, List.of());
    }

    void observation(Map<Cell, Block> cells, int tick, Map<Column, Integer> columns,
            List<Cruise.Passage> incoming) {
        if (!tracing()) return;
        moving = true;
        var delta = new ArrayList<Scenario.Edit>();
        for (var e : cells.entrySet()) {
            if (!e.getValue().equals(previous.put(e.getKey(), e.getValue())))
                delta.add(new Scenario.Edit(new Terrain.Box(e.getKey(), e.getKey()), e.getValue()));
        }
        if (delta.isEmpty() && columns.isEmpty() && incoming.isEmpty()) return;
        var hints = List.copyOf(incoming);
        var heights = columns.isEmpty() ? Map.<Column, Integer>of() : new LinkedHashMap<>(columns);
        String file = diverted ? "diversion-observed.txt" : "observed.txt";
        submit(
                () -> {
                    var b = new StringBuilder();
                    appendHeights(b, tick, heights);
                    for (var hint : hints)
                        b.append("# rolling ").append(tick).append(' ').append(vec(hint.from()))
                                .append(' ').append(vec(hint.to())).append('\n');
                    for (var e : delta) appendEdit(b, tick, e);
                    if (observations == null) {
                        observationFile = file;
                        observations = files.writer(file);
                    }
                    observations.append(b);
                });
    }

    // Keep the original target and its recorded commands intact. The second
    // script starts at the measured glide state and has its own tick origin.
    void divert(Scenario original) {
        if (!tracing()) return;
        var prefix = Plan.schedule(original, List.copyOf(commands));
        var durations = Map.copyOf(burns);
        var originalPush = push;
        var originalUpdates = Map.copyOf(slowUpdates);
        slowUpdates.clear();
        pendingSlow = null;
        push = null;
        submit(
                () -> {
                    writeScript("partial.flight", prefix, durations, originalPush, originalUpdates);
                    cycleFloor = null;
                    observationFile = null;
                });
        commands.clear();
        previous.clear();
        diverted = true;
    }

    void snapshot(Scenario task) {
        submit(() -> files.write("input.task", taskText(task)));
    }

    void preview(Scenario task, FlightPolicy.Path path) {
        submit(
                () -> {
                    var controls = path.actions();
                    var schedule = Plan.schedule(task, controls);
                    var durations = new TreeMap<Integer, Integer>();
                    int start = 0;
                    for (var f : path.frames())
                        if (f.thrust()) {
                            if (!path.frames().get(f.tick() - 1).thrust()) start = f.tick();
                            durations.merge(start, 1, Integer::sum);
                        }
                    writeScript("preview.flight", schedule, durations, null, Map.of());
                });
    }

    void slowFalling(int remaining) {
        // Record only changes that actually led to an issued command on this leg.
        pendingSlow = remaining;
    }

    void tick(
            Sample before,
            Sample after,
            Scenario.Control control,
            Replay.Frame forecast,
            int stable,
            String fault) {
        rows++;
        if (tail.size() == TAIL_TICKS) tail.removeFirst();
        tail.addLast(new Motion(rows, after.p, after.v, after.look,
                forecast == null ? null : forecast.position(),
                forecast == null ? null : forecast.velocity(),
                forecast != null && forecast.thrust(), fault));
        Double drift = null;
        if (forecast != null) {
            drift = Guidance.dist(after.p, forecast.position());
            if (drift > .001 && firstDrift == -1) firstDrift = rows;
            maxDrift = Math.max(maxDrift, drift);
        }
        if (!tracing()) return;
        if (forecast != null) {
            if (pendingSlow != null) {
                slowUpdates.put(forecast.tick(), pendingSlow);
                pendingSlow = null;
            }
            commands.add(control);
            if (forecast.thrust()) {
                if (!thrust) burnStart = forecast.tick();
                burns.merge(burnStart, 1, Integer::sum);
            }
            thrust = forecast.thrust();
        }
        event(
                "tick",
                "tick",
                rows,
                "before",
                before,
                "command",
                control,
                "actual",
                after,
                "forecast",
                forecast,
                "positionError",
                drift,
                "physics",
                infer(before, after, control),
                "stable",
                stable,
                "fault",
                fault);
    }

    void end(String reason, String phase, Scenario task, boolean pauseRequested) {
        if (closed) return;
        event(
                "end",
                "phase",
                phase,
                "reason",
                reason,
                "pauseRequested",
                pauseRequested,
                "ticks",
                rows,
                "firstPositionErrorOver0_001",
                firstDrift,
                "maxPositionError",
                maxDrift,
                "inferredBurns",
                Map.copyOf(burns));
        if (tracing() && task != null
                && (reason.equals("SUCCESS")
                        || reason.equals("ARRIVED")
                        || (moving || reason.equals("REDIRECTED")) && !commands.isEmpty())) {
            var actual = List.copyOf(commands);
            String name =
                    diverted
                            ? "diversion.flight"
                            : switch (reason) {
                                case "SUCCESS" -> "selected.flight";
                                case "DIVERTED" -> "diversion.flight";
                                case "ARRIVED" -> "arrival.flight";
                                default -> "partial.flight";
                            };
            submit(
                    () ->
                            writeScript(
                                    name,
                                    Plan.schedule(task, actual),
                                    diverted ? Map.of() : burns, push, slowUpdates));
        }
        closed = true;
        summary.put("phase", phase);
        summary.put("reason", reason);
        summary.put("pauseRequested", pauseRequested);
        summary.put("ticks", rows);
        summary.put("ignitions", ignitions);
        summary.put("maxPositionError", maxDrift);
        summary.put("firstPositionErrorOver0_001", firstDrift);
        if (!tail.isEmpty()) {
            summary.put("last", tail.getLast());
            switch (reason) {
                case "SUCCESS", "ARRIVED", "CANCELLED", "REDIRECTED", "REPLACED" -> {}
                default -> summary.put("recent", tail);
            }
        }
        // Always finalize, even if a trace hit its budget or the storage device failed.
        IO.execute(this::finish);
    }

    private void finish() {
        try (var events = out; var terrain = observations) {
            // Both streams may be null if only a summary was requested.
        } catch (IOException | RuntimeException e) {
            failed(e);
        }
        if (error != null) summary.put("traceError", error);
        try {
            files.finish(JSON.toJson(summary));
            latest = directory;
        } catch (IOException | RuntimeException e) {
            LOGGER.log(System.Logger.Level.WARNING, "Could not save flight summary", e);
            error = "LOG_ERROR";
        }
        if (error != null && !error.equals(summary.get("reason"))) {
            var mc = net.minecraft.client.Minecraft.getInstance();
            mc.execute(() -> Elytraverse.notifyPlayer(mc, trError()));
        }
        if (!batch) {
            try {
                files.rotate();
            } catch (IOException | RuntimeException e) {
                LOGGER.log(System.Logger.Level.WARNING, "Could not rotate flight logs", e);
            }
        }
    }

    private String trError() {
        return "LOG_ERROR".equals(error) ? Messages.tr("reason.log_error") : Messages.tr("reason.trace_limit");
    }

    private void writeScript(String name, Scenario s, Map<Integer, Integer> durations, Scenario.Push recordedPush,
            Map<Integer, Integer> updates)
            throws IOException {
        var flight =
                new Scenario(
                        s.known(),
                        s.start(),
                        s.gear(),
                        s.target(),
                        s.limits(),
                        s.glideTicks(),
                        s.controls(),
                        s.edits(),
                        s.confirmations(),
                        Map.copyOf(durations),
                        s.cancellations(), recordedPush, Map.copyOf(updates));
        if (observations != null) {
            observations.close();
            observations = null;
        }
        // Stream the same incremental observations into the replay without retaining a
        // second, flight-length copy in memory.
        try (var script = files.writer(name)) {
            script.write(taskText(flight));
            if (observationFile != null) {
                try (var reader = Files.newBufferedReader(directory.resolve(observationFile))) {
                    reader.transferTo(script);
                }
            }
            script.write(new Plan(flight, List.of()).script());
        }
    }

    static void shutdown() {
        IO.shutdown();
        try {
            IO.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String cell(Cell c) {
        return c.x() + " " + c.y() + " " + c.z();
    }

    private static String box(Box b) {
        return cell(b.min()) + " " + cell(b.max());
    }

    private static String vec(Vec v) {
        return v.x() + " " + v.y() + " " + v.z();
    }

    private static void appendEdit(StringBuilder b, int tick, Scenario.Edit e) {
        var block = e.block();
        b.append("fill ").append(tick).append(" ").append(block.encode());
        b.append(" ").append(cell(e.box().min()));
        if (!e.box().min().equals(e.box().max())) b.append(" ").append(cell(e.box().max()));
        b.append("\n");
    }

    // Keep heightmap samples separate from occupancy: they prove neither air nor support.
    private static void appendHeights(StringBuilder b, int tick, Map<Column, Integer> heights) {
        if (heights.isEmpty()) return;
        b.append("# heights ").append(tick);
        heights.forEach((c, y) -> b.append(' ').append(c.x()).append(' ').append(c.z())
                .append(' ').append(y));
        b.append('\n');
    }

    private String taskText(Scenario t) {
        var b = new StringBuilder("flight 1\nknown " + box(t.known()) + "\n");
        // Diversions share the journal but have no authorized rockets.
        if (!rocketLevels.isEmpty() && t.limits().rockets() > 0)
            b.append("# rocket-levels ").append(rocketLevels).append("\n");
        if (cycleFloor != null)
            b.append("# cycle-floor ").append(cycleFloor).append("\n");
        if (t.limits().rockets() > 0)
            for (var hint : passages)
                b.append("# passage ").append(vec(hint.from())).append(' ').append(vec(hint.to())).append('\n');
        for (var e : t.edits().get(0)) appendEdit(b, 0, e);
        var s = t.start();
        var g = t.gear();
        var p = t.target();
        var l = t.limits();
        b.append(
                "start "
                        + s.mode()
                        + " "
                        + vec(s.position())
                        + " "
                        + vec(s.velocity())
                        + " "
                        + s.look().yaw()
                        + " "
                        + s.look().pitch()
                        + (s.jumpPower() == Physics.DEFAULT_JUMP_POWER ? "" : " " + s.jumpPower())
                        + "\n");
        if (s.slowFallingTicks() > 0) b.append("slow_falling ").append(s.slowFallingTicks()).append('\n');
        b.append("gear " + g.durability() + " " + g.rockets() + " " + g.boostTicks() + "\n");
        b.append(
                "target "
                        + p.surface()
                        + " "
                        + vec(p.center())
                        + " "
                        + p.radius()
                        + " "
                        + p.tolerance()
                        + (p.drop() == 0 ? "" : " " + p.drop())
                        + "\n");
        b.append(
                "limits "
                        + l.ticks()
                        + " "
                        + l.rockets()
                        + " "
                        + l.horizontal()
                        + " "
                        + l.descent()
                        + "\ntransition "
                        + t.glideTicks()
                        + "\n");
        return b.toString();
    }
}
