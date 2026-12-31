package elytraverse.core;

import static elytraverse.core.Terrain.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;

/** Replay decisions with the terrain observations available at that tick only. */
public final class CruiseAudit {
    private static void reveal(Scenario recording, int tick, Map<Cell, Block> cells) {
        for (var e : recording.edits().getOrDefault(tick, List.of())) {
            if (!e.box().min().equals(e.box().max()))
                throw new IllegalArgumentException("expected a sparse recording");
            cells.put(e.box().min(), e.block());
        }
    }

    // The controller may know the authorized order, never the sampled lifetimes.
    // A comment preserves compatibility with the independent fixed-action replay.
    private static final Pattern LEVELS = Pattern.compile("(?m)^\\h*#\\h*rocket-levels\\b(.*)$");
    private static final Pattern FLOOR = Pattern.compile("(?m)^\\h*#\\h*cycle-floor\\b(.*)$");
    private static final Pattern HEIGHTS = Pattern.compile("(?m)^\\h*#\\h*heights\\b(.*)$");
    private static final Pattern PASSAGE = Pattern.compile("(?m)^\\h*#\\h*passage\\b(.*)$");
    private static final Pattern ROLLING = Pattern.compile("(?m)^\\h*#\\h*rolling\\b(.*)$");

    static List<Cruise.Passage> passages(String source) {
        return passages(source, PASSAGE).getOrDefault(0, List.of());
    }

    // Replay asynchronous results at their original decision, never at departure.
    static Map<Integer, List<Cruise.Passage>> rolling(String source) {
        return passages(source, ROLLING);
    }

    private static Map<Integer, List<Cruise.Passage>> passages(String source, Pattern pattern) {
        var match = pattern.matcher(source);
        var byTick = new HashMap<Integer, List<Cruise.Passage>>();
        int offset = pattern == PASSAGE ? 0 : 1;
        while (match.find()) {
            String[] fields = match.group(1).strip().split("\\h+");
            if (fields.length != 6 + offset) throw new IllegalArgumentException("invalid passage");
            int tick = offset == 0 ? 0 : Integer.parseInt(fields[0]);
            var hints = byTick.computeIfAbsent(tick, ignored -> new ArrayList<>());
            if (tick < offset || hints.size() >= Cruise.MAX_PASSAGES)
                throw new IllegalArgumentException("invalid passage");
            hints.add(new Cruise.Passage(point(fields, offset), point(fields, 3 + offset)));
        }
        return byTick;
    }

    private static Vec point(String[] fields, int i) {
        return new Vec(Double.parseDouble(fields[i]), Double.parseDouble(fields[i + 1]),
                Double.parseDouble(fields[i + 2]));
    }

    // Heights are snapshots of one scan, unlike persistent voxel edits. A
    // formerly loaded column must never be silently reused on a later scan.
    private static final class Heights implements java.util.function.IntBinaryOperator {
        private final Map<Integer, Map<Column, Integer>> scans = new HashMap<>();
        private int tick;

        static Heights parse(String text) {
            var match = HEIGHTS.matcher(text);
            var heights = new Heights();
            while (match.find()) {
                String[] fields = match.group(1).strip().split("\\h+");
                var columns = new HashMap<Column, Integer>();
                if (fields.length < 4 || fields.length % 3 != 1
                        || heights.scans.put(Integer.parseInt(fields[0]), columns) != null)
                    throw new IllegalArgumentException("invalid heights scan");
                for (int i = 1; i < fields.length; i += 3) {
                    var c = new Column(Integer.parseInt(fields[i]), Integer.parseInt(fields[i + 1]));
                    if (columns.put(c, Integer.parseInt(fields[i + 2])) != null)
                        throw new IllegalArgumentException("duplicate column " + c);
                }
            }
            return heights.scans.isEmpty() ? null : heights;
        }

        public int applyAsInt(int x, int z) {
            Integer y = scans.getOrDefault(tick, Map.of()).get(new Column(x, z));
            if (y == null)
                throw new IllegalStateException("unrecorded height at tick " + tick + " " + x + " " + z);
            return y;
        }
    }

    static Integer floor(String text) {
        var match = FLOOR.matcher(text);
        if (!match.find()) return null;
        int y = Integer.parseInt(match.group(1).strip());
        if (match.find()) throw new IllegalArgumentException("expected a single cycle-floor");
        return y;
    }

    public static String levels(String text) {
        var match = LEVELS.matcher(text);
        if (!match.find()) return null;
        String order = match.group(1).strip();
        if (!order.matches("[123]+") || match.find())
            throw new IllegalArgumentException("expected a single nonempty rocket-levels order");
        return order;
    }

    private static Cruise pilot(Scenario task, Terrain terrain, String levels, int tier, Integer floor) {
        return levels == null && floor == null
                ? new Cruise(task, terrain, tier)
                : new Cruise(task, terrain, levels == null ? "" : levels, floor);
    }

    public static Replay.Frame check(String source, int fallbackTier) {
        return check(Scenario.parse(source), levels(source), fallbackTier, floor(source), Heights.parse(source),
                passages(source), rolling(source));
    }

    public static Replay.Frame check(Scenario input, int tier) {
        return check(input, null, tier, null, null, List.of(), Map.of());
    }

    private static Replay.Frame check(Scenario input, String levels, int tier, Integer floor,
            Heights heights, List<Cruise.Passage> hints, Map<Integer, List<Cruise.Passage>> updates) {
        var task =
                new Scenario(
                        input.known(),
                        input.start(),
                        input.gear(),
                        input.target(),
                        input.limits(),
                        input.glideTicks(),
                        List.of(),
                        Map.of(),
                        Set.of(),
                        Map.of(),
                        Set.of());
        var cells = new HashMap<Cell, Block>();
        var missing = new LinkedHashSet<Cell>();
        var terrain =
                new Terrain(
                        task.known(),
                        cell -> {
                            var block = cells.get(cell);
                            if (block != null) return block;
                            missing.add(cell);
                            return Block.UNKNOWN;
                        }, heights);
        reveal(input, 0, cells);
        var pilot = pilot(task, terrain, levels, tier, floor);
        pilot.suggest(hints);
        var simulation = new Replay(task, terrain);
        var real = simulation.initial();
        for (var control : input.controls()) {
            int tick = real.tick() + 1;
            if (heights != null) heights.tick = tick == 1 ? 0 : tick;
            reveal(input, tick, cells);
            var slow = input.slowFallingUpdates().get(tick);
            if (slow != null) {
                if (!pilot.updateSlowFalling(slow)) throw new IllegalStateException("invalid slow update at " + tick);
                simulation.slowFalling(slow);
            }
            var incoming = updates.get(tick);
            if (incoming != null) pilot.offerPassages(incoming);
            var choice = pilot.decideLive(false, Diversion.recordedAlternate(task));
            if (choice.command() == null && !pilot.recovering() && pilot.awaitingCoast()
                    && pilot.frame().mode() == Scenario.Mode.GLIDE)
                choice = pilot.waitForCoast();
            // An explicitly recorded UNKNOWN is a legitimate observation.
            // A read absent from the log means we cannot reproduce this decision.
            if (!missing.isEmpty())
                throw new IllegalStateException(
                        "unrecorded read at tick "
                                + tick
                                + " "
                                + missing.iterator().next()
                                + " ("
                                + missing.size()
                                + " missing)");
            if (!control.equals(choice.command()))
                throw new IllegalStateException(
                        "decision mismatch at " + tick + " (" + choice.status() + ")");
            // The environment alone knows the recorded burn. Expose only end velocity.
            real =
                    simulation.frame(
                            simulation.step(
                                    control.look(),
                                    control.actions(),
                                    input.confirmations().contains(tick),
                                    input.burns().getOrDefault(tick, 0)));
            var push = input.push();
            boolean pushed = push != null && push.tick() == tick;
            if (pushed) {
                // The pilot can see the disturbed sample only after issuing this tick's command.
                if (real.result() != Replay.Result.RUNNING || !simulation.applyPush(push.position(), push.velocity()))
                    throw new IllegalStateException("invalid recorded push at tick " + tick);
                real = simulation.frame(real.result());
            }
            var predicted = pilot.observeLive(real.velocity());
            if (pushed) {
                if (pilot.recoverPush(real.position(), real.velocity()) <= 0)
                    throw new IllegalStateException("unverified push at tick " + tick);
                if (!missing.isEmpty())
                    throw new IllegalStateException("unrecorded recovery terrain at tick " + tick);
                predicted = pilot.frame();
            }
            if (!real.position().equals(predicted.position())
                    || !real.velocity().equals(predicted.velocity())
                    || real.result() != predicted.result())
                throw new IllegalStateException("observation mismatch at " + tick);
        }
        return real;
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 2)
            throw new IllegalArgumentException("usage: elytraverse.core.CruiseAudit selected.flight level");
        var source = Files.readString(Path.of(args[0]));
        int level = Integer.parseInt(args[1]);
        if (args[0].endsWith(".view")) {
            var input = Scenario.parseTask(source);
            var cells = new HashMap<Cell, Block>();
            reveal(input, 0, cells);
            var pilot =
                    pilot(
                            input,
                            new Terrain(
                                    input.known(), cell -> cells.getOrDefault(cell, Block.UNKNOWN),
                                    Heights.parse(source)),
                            levels(source),
                            level,
                            floor(source));
            pilot.suggest(passages(source));
            var d = pilot.decide(true);
            String status = d.command() == null ? d.status() : pilot.estimate().status();
            System.out.println(
                    status
                            + " work="
                            + d.work()
                            + " targetKnown="
                            + d.targetKnown()
                            + (d.evidence() == null ? "" : " " + d.evidence()));
            return;
        }
        var f = check(source, level);
        System.out.println(f.result() + " ticks=" + f.tick() + " rockets=" + f.requested());
        if (f.result() != Replay.Result.SUCCESS) System.exit(1);
    }
}
