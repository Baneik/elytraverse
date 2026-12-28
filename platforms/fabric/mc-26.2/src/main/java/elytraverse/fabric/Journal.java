package elytraverse.fabric;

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
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/** One flight per directory. Copy values at the tick boundary, write and flush on the IO thread. */
final class Journal {
    private static final Gson JSON =
            new GsonBuilder().disableHtmlEscaping().serializeNulls().create();
    private static final ExecutorService IO =
            Executors.newSingleThreadExecutor(
                    Thread.ofPlatform().daemon().name("elytraverse-journal").factory());
    final String name;
    final Path directory;
    private BufferedWriter out;
    volatile String error;
    private final long origin = System.nanoTime();
    private boolean closed;
    private int rows;
    private double maxDrift;
    private int firstDrift = -1;
    private final ArrayList<Scenario.Control> commands = new ArrayList<>();
    private final Map<Integer, Integer> burns = new TreeMap<>();
    private int burnStart;
    private boolean thrust;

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
        var off = Physics.glide(before.v, after.look, false);
        var on = Physics.glide(before.v, after.look, true);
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

    Journal(String kind, String dimension, Sample start) {
        name =
                Instant.now().toString().replace(':', '-')
                        + "-"
                        + UUID.randomUUID().toString().substring(0, 6);
        var loader = FabricLoader.getInstance();
        directory = loader.getGameDir().resolve("logs").resolve("elytraverse").resolve(name);
        submit(
                () -> {
                    Files.createDirectories(directory.getParent());
                    Files.createDirectory(directory);
                    out = Files.newBufferedWriter(directory.resolve("events.jsonl"));
                });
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
                "26.2",
                "mod",
                loader.getModContainer("elytraverse")
                        .orElseThrow()
                        .getMetadata()
                        .getVersion()
                        .getFriendlyString(),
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

    private void submit(Write action) {
        IO.execute(
                () -> {
                    if (error != null) return;
                    try {
                        action.run();
                    } catch (IOException | RuntimeException e) {
                        error = e.getClass().getSimpleName();
                        System.getLogger("elytraverse")
                                .log(System.Logger.Level.ERROR, "Flight log write failed", e);
                        try {
                            if (out != null) out.close();
                        } catch (IOException ignored) {
                        }
                    }
                });
    }

    void event(String event, Object... kv) {
        if (closed) return;
        var row = new LinkedHashMap<String, Object>();
        row.put("event", event);
        row.put("ns", System.nanoTime() - origin);
        for (int i = 0; i < kv.length; i += 2) row.put((String) kv[i], kv[i + 1]);
        submit(
                () -> {
                    out.write(JSON.toJson(row));
                    out.newLine();
                    out.flush();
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
    private final StringBuilder changes = new StringBuilder();
    private boolean moving;
    private boolean diverted;
    private String rocketLevels = "";
    private Integer cycleFloor;

    void departure(Scenario task, Map<Cell, Block> view, Map<Column, Integer> columns,
            String levels, Integer floor) {
        rocketLevels = levels;
        cycleFloor = floor;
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
                    Files.writeString(directory.resolve("departure.view"), b);
                });
    }

    void observation(Map<Terrain.Cell, Terrain.Block> cells, int tick) {
        observation(cells, tick, Map.of());
    }

    void observation(Map<Cell, Block> cells, int tick, Map<Column, Integer> columns) {
        moving = true;
        var delta = new ArrayList<Scenario.Edit>();
        for (var e : cells.entrySet()) {
            if (!e.getValue().equals(previous.put(e.getKey(), e.getValue())))
                delta.add(new Scenario.Edit(new Terrain.Box(e.getKey(), e.getKey()), e.getValue()));
        }
        if (delta.isEmpty() && columns.isEmpty()) return;
        var heights = columns.isEmpty() ? Map.<Column, Integer>of() : new LinkedHashMap<>(columns);
        String observationFile = diverted ? "diversion-observed.txt" : "observed.txt";
        submit(
                () -> {
                    var b = new StringBuilder();
                    appendHeights(b, tick, heights);
                    for (var e : delta) appendEdit(b, tick, e);
                    changes.append(b);
                    Files.writeString(
                            directory.resolve(observationFile),
                            b,
                            java.nio.file.StandardOpenOption.CREATE,
                            java.nio.file.StandardOpenOption.APPEND);
                });
    }

    // Keep the original target and its recorded commands intact. The second
    // script starts at the measured glide state and has its own tick origin.
    void divert(Scenario original) {
        var prefix = Plan.schedule(original, List.copyOf(commands));
        var durations = Map.copyOf(burns);
        submit(
                () -> {
                    writeScript("partial.flight", prefix, durations);
                    cycleFloor = null;
                    changes.setLength(0);
                });
        commands.clear();
        previous.clear();
        diverted = true;
    }

    void snapshot(Scenario task) {
        submit(() -> Files.writeString(directory.resolve("input.task"), taskText(task)));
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
                    writeScript("preview.flight", schedule, durations);
                });
    }

    void tick(
            Sample before,
            Sample after,
            Scenario.Control control,
            Replay.Frame forecast,
            int stable,
            String fault) {
        rows++;
        Double drift = null;
        if (forecast != null) {
            drift = Guidance.dist(after.p, forecast.position());
            if (drift > .001 && firstDrift == -1) firstDrift = rows;
            maxDrift = Math.max(maxDrift, drift);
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
        if (task != null
                && (reason.equals("SUCCESS")
                        || reason.equals("ARRIVED")
                        || (moving || reason.equals("REDIRECTED")) && !commands.isEmpty())) {
            var actual = List.copyOf(commands);
            String name =
                    diverted
                            ? "diversion.flight"
                            : switch (reason) {
                                case "SUCCESS" -> "selected.flight";
                                case "ARRIVED" -> "arrival.flight";
                                default -> "partial.flight";
                            };
            submit(
                    () ->
                            writeScript(
                                    name,
                                    Plan.schedule(task, actual),
                                    diverted ? Map.of() : burns));
        }
        closed = true;
        submit(() -> out.close());
    }

    private void writeScript(String name, Scenario s, Map<Integer, Integer> durations)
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
                        s.cancellations());
        Files.writeString(
                directory.resolve(name),
                taskText(flight) + changes + new Plan(flight, List.of()).script());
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
                        + "\n");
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
