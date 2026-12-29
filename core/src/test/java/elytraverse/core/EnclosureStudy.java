package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

import java.util.*;

/** Powered point-to-point trials under a continuous roof. No surface height map or gate hints. */
public final class EnclosureStudy {
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");
    private static final Box MAP = new Box(new Cell(-512, 0, -512), new Cell(512, 255, 512));

    private enum Gate { NONE, CENTER, SIDE, LOW, HIGH, SEALED, BENDS, LAYERS }

    private record Room(int distance, int angle, int width, int height, Gate gate) {
        Block block(Cell c, Vec goal, double dx, double dz) {
            int y = c.y() - 64;
            if (y < 0)
                return y == -1 && abs(c.x() + .5 - goal.x()) <= 1
                                && abs(c.z() + .5 - goal.z()) <= 1 ? PAD : WALL;
            double along = c.x() * dx + c.z() * dz;
            double side = c.x() * dz - c.z() * dx;
            if (y >= height || abs(side) > width || along < -24 || along > distance + 24)
                return WALL;
            if (gate == Gate.BENDS || gate == Gate.LAYERS) {
                for (int i = 1; i <= 3; i++) {
                    double from = along - distance * i / 4;
                    if (from >= 0 && from < 3) {
                        boolean open = gate == Gate.BENDS ? abs(side - (i == 2 ? -16 : 16)) <= 9
                                : i == 2 ? y >= height - 9 : y < 9;
                        return open ? Block.AIR : WALL;
                    }
                }
                return Block.AIR;
            }
            if (along < distance / 2 || along >= distance / 2 + 3) return Block.AIR;
            boolean open = switch (gate) {
                case NONE -> true;
                case CENTER -> abs(side) <= 7;
                case SIDE -> abs(side - 25) <= 7;
                case LOW -> y < 8;
                case HIGH -> y >= height - 8;
                case SEALED -> false;
                case BENDS, LAYERS -> throw new AssertionError(gate);
            };
            return open ? Block.AIR : WALL;
        }
    }

    record Result(String status, int ticks, int rockets, int estimate,
            boolean passed, int work, int peak, double maxY, int reads, int peakReads, double remaining,
            int turns45, int turns90, int enRoute45) {}

    private static Result fly(Room room, int tier, int delay, int offset, int stock, boolean window) {
        double dx = sin(toRadians(room.angle)), dz = cos(toRadians(room.angle));
        var goal = new Vec(.5 + round(room.distance * dx), 64, .5 + round(room.distance * dz));
        var start = new Start(Mode.GROUND, new Vec(.5, 64, .5), Vec.ZERO, new Physics.Look(0, 0));
        var task = new Scenario(MAP, start, new Gear(428, stock, 0),
                new Target("pad", goal, .6, 0), new Limits(1500, stock, .35, .2), 2,
                List.of(), Map.of(), Set.of(), Map.of(), Set.of());
        return run(task, c -> room.block(c, goal, dx, dz), tier, delay, offset,
                window ? 96 : 0, window ? new SplittableRandom(((long) room.angle << 32) + room.distance) : null,
                dx, dz, room.distance);
    }

    static Result run(Scenario task, java.util.function.Function<Cell, Block> blocks, int tier,
            int delay, int offset, int window, SplittableRandom timing, double dx, double dz, double distance) {
        return run(task, blocks, tier, delay, offset, window, timing, dx, dz, distance, List.of(), null);
    }

    static Result run(Scenario task, java.util.function.Function<Cell, Block> blocks, int tier,
            int delay, int offset, int window, SplittableRandom timing, double dx, double dz, double distance,
            List<Cruise.Passage> hints, List<Cruise.Passage> learned) {
        var start = task.start();
        class View {
            Vec center = start.position();
            int reads;

            Block read(Cell c) {
                reads++;
                if (window > 0 && (abs(c.x() - floor(center.x())) > window
                        || abs(c.z() - floor(center.z())) > window)) return Block.UNKNOWN;
                return blocks.apply(c);
            }
        }
        var view = new View();
        var pilot = new Cruise(task, new Terrain(task.known(), view::read), tier);
        pilot.suggest(hints);
        var real = new Replay(task, new Terrain(task.known(), blocks));
        var f = real.initial();
        int peakReads = 0;
        int turns45 = 0, turns90 = 0, enRoute45 = 0;
        int fire = -1000, work = 0, peak = 0, estimate = -1;
        boolean passed = false;
        double maxY = 0;
        String status = null;
        while (f.result() == Replay.Result.RUNNING) {
            view.center = f.position();
            int before = view.reads;
            var d = pilot.decide(false);
            peakReads = max(peakReads, view.reads - before);
            work += d.work();
            peak = max(peak, d.work());
            var c = d.command();
            if (c == null) {
                status = d.status();
                break;
            }
            if (f.tick() == 0) {
                var e = pilot.estimate();
                estimate = e.rockets();
                if (!e.enough()) {
                    status = e.status();
                    break;
                }
            }
            if (c.actions().contains(Action.IGNITE)) {
                if (Cruise.mayLeaveOwner(f.velocity().scale(Plan.DELAY)) || f.awaitingThrust()
                        || f.boostLeft() > 0 || f.tick() + 1 < pilot.ignitionHoldUntil())
                    throw new AssertionError("invalid ignition");
                if (timing != null && fire > 0) {
                    delay = timing.nextInt(1, 3);
                    offset = timing.nextInt(12);
                }
                fire = f.tick() + 1;
            }
            int age = f.tick() + 1 - fire;
            f = real.frame(real.step(c.look(), c.actions(), age == Plan.ACK,
                    age == delay ? 10 * (tier + 1) + offset : 0));
            var previous = pilot.frame();
            if (previous.mode() == Mode.GLIDE && f.mode() == Mode.GLIDE) {
                var a = Physics.prepare(previous.look()).sight();
                var b = Physics.prepare(f.look()).sight();
                double cosine = a.x() * b.x() + a.y() * b.y() + a.z() * b.z();
                if (cosine < 0) turns90++;
                if (cosine < sqrt(.5)) {
                    turns45++;
                    if (task.target().distance(previous.position()) > 16) enRoute45++;
                }
            }
            var pred = pilot.observe(f.velocity());
            if (!pred.position().equals(f.position()) || !pred.velocity().equals(f.velocity())
                    || pred.result() != f.result() || pred.requested() != f.requested()
                    || f.impact() != null && f.impact().horizontal() >= Physics.MIN_SPEED)
                throw new AssertionError("execution " + f);
            var p = f.position().add(start.position().scale(-1));
            maxY = max(maxY, p.y());
            if (p.x() * dx + p.z() * dz > distance / 2 + 3.5) passed = true;
        }
        if (learned != null) learned.addAll(pilot.learned());
        return new Result(status == null ? f.result().name() : status, f.tick(), f.requested(),
                estimate, passed, work, peak, maxY, view.reads, peakReads, task.target().distance(f.position()),
                turns45, turns90, enRoute45);
    }

    private record Opening(int x, int y, int radius) {}

    // Offset apertures exercise both steering axes. If we ever launch in
    // the tighter optional case, intermediate burns must also succeed.
    private static void apertures(int distance, boolean requireFlight, Opening... gates) {
        var start = new Start(Mode.GROUND, new Vec(.5, 64, .5), Vec.ZERO, new Physics.Look(0, 0));
        var goal = new Vec(.5, 64, distance + .5);
        var task = new Scenario(MAP, start, new Gear(428, 6, 0),
                new Target("pad", goal, .6, 0), new Limits(1200, 6, .35, .2), 2,
                List.of(), Map.of(), Set.of(), Map.of(), Set.of());
        java.util.function.Function<Cell, Block> read = c -> {
            int y = c.y() - 64;
            if (y == -1 && abs(c.z() - distance) <= 1 && abs(c.x()) <= 1) return PAD;
            if (y < 0 || y > 40 || abs(c.x()) > 48 || c.z() < -30 || c.z() > distance + 30)
                return WALL;
            for (int i = 0; i < gates.length; i++) {
                int z = c.z() - (i + 1) * distance / (gates.length + 1);
                var gate = gates[i];
                if (z >= 0 && z < 3 && (abs(c.x() - gate.x) > gate.radius
                        || abs(y - gate.y) > gate.radius)) return WALL;
            }
            return Block.AIR;
        };
        for (int i = 0; i < 24; i++) {
            var r = run(task, read, 1, 1 + i % 2, i / 2, 0, null, 0, 1, distance);
            if (i == 0 && !requireFlight && r.ticks == 0 && r.status.startsWith("CORRIDOR_")) return;
            if (!r.status.equals("SUCCESS"))
                throw new AssertionError("offset openings " + i + " " + r);
        }
    }

    static void check() {
        apertures(74, true, new Opening(16, 14, 4), new Opening(20, 14, 2), new Opening(-16, 5, 4));
        apertures(124, false, new Opening(-9, 6, 5), new Opening(-19, 26, 1), new Opening(4, 25, 1));
        // A late climb through a narrow opening and an early lateral turn.
        // The distance-first guides miss both connections.
        apertures(109, true, new Opening(-2, 10, 2), new Opening(-4, 9, 4), new Opening(4, 21, 2));
        apertures(70, true, new Opening(-16, 18, 2), new Opening(5, 23, 5), new Opening(14, 12, 5));
        for (var room : List.of(new Room(160, 0, 48, 24, Gate.NONE),
                new Room(160, 0, 48, 12, Gate.NONE),
                new Room(160, 0, 48, 6, Gate.NONE),
                new Room(160, 0, 48, 48, Gate.LOW),
                new Room(160, 0, 48, 24, Gate.SIDE),
                new Room(160, 0, 48, 24, Gate.LAYERS),
                new Room(320, 0, 48, 24, Gate.LAYERS),
                new Room(320, 0, 48, 24, Gate.BENDS))) {
            int stock = room.height == 24 && room.gate == Gate.NONE ? 1 : 4;
            for (int delay = 1; delay <= 2; delay++)
                for (int offset = 0; offset < 12; offset++) {
                    var r = fly(room, 1, delay, offset, stock, room.distance > 160);
                    if (!r.status.equals("SUCCESS") || !r.passed || r.rockets > stock)
                        throw new AssertionError(room + " delay=" + delay + " offset=" + offset + " " + r);
                }
        }
        for (int height : new int[] {24, 48}) {
            var r = fly(new Room(160, 0, 48, height, Gate.SEALED), 1, 1, 0, 4, false);
            if (r.ticks != 0 || r.rockets != 0 || !r.status.startsWith("CORRIDOR_"))
                throw new AssertionError("departed for a sealed room " + r);
        }
    }

    private static void row(Room room, int tier, int delay, int offset, boolean window) {
        var r = fly(room, tier, delay, offset, 4, window);
        System.out.printf(Locale.ROOT, "%d,%d,%d,%d,%s,%d,%d,%d,%s,%s,%d,%d,%d,%d,%d,%.3f%n",
                room.distance, room.angle, room.width, room.height, room.gate, tier, delay, offset,
                r.status, r.passed, r.ticks, r.rockets, r.estimate, r.work, r.peak, r.maxY);
    }

    public static void main(String[] args) {
        System.out.println("distance,angle,halfWidth,height,gate,tier,delay,offset,status,passed,"
                + "ticks,rockets,estimate,work,peak,maxY");
        if (args.length == 1 && args[0].equals("--chain")) {
            for (var gate : List.of(Gate.BENDS, Gate.LAYERS))
                for (int distance : new int[] {160, 320})
                    for (int delay = 1; delay <= 2; delay++)
                        for (int offset = 0; offset < 12; offset++)
                            row(new Room(distance, 0, 48, 24, gate), 1, delay, offset, distance > 160);
            return;
        }
        if (args.length == 1) {
            var random = new SplittableRandom(Long.parseLong(args[0]));
            for (int i = 0; i < 128; i++) {
                var room = new Room(random.nextInt(96, 321), random.nextInt(360),
                        random.nextInt(8, 49), random.nextInt(6, 33), Gate.NONE);
                int offset = random.nextInt(12);
                for (int delay = 1; delay <= 2; delay++) row(room, 1, delay, offset, true);
            }
            return;
        }
        for (int height : new int[] {160, 48, 24, 12, 6})
            for (var gate : Gate.values()) {
                if (gate == Gate.BENDS || gate == Gate.LAYERS) continue;
                if (gate != Gate.NONE && height != 48 && height != 24) continue;
                var room = new Room(160, 0, 48, height, gate);
                for (int tier = 1; tier <= 3; tier++)
                    for (int delay = 1; delay <= 2; delay++)
                        for (int offset = 0; offset < 12; offset++)
                            row(room, tier, delay, offset, false);
            }
    }
}
