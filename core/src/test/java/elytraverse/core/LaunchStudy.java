package elytraverse.core;

import elytraverse.core.Physics.Look;
import elytraverse.core.Scenario.Control;

import java.io.IOException;
import java.util.*;

import static elytraverse.core.Planner.DEFAULT_STEPS;
import static elytraverse.core.Scenario.Action.*;

/** Paired takeoff experiments. No exit direction or witness is passed to the geometry method. */
public final class LaunchStudy {
    static String corridor(int width, boolean door, double dx, double dz, int k) {
        String walls = width == 0 ? "" : """
                fill 0 SOLID -2 0 -2 %d 4 2
                fill 0 SOLID %d 0 -2 2 4 2
                fill 0 SOLID -2 0 -2 2 4 -2
                fill 0 SOLID -2 4 -1 2 4 2
                """.formatted(-1 - width / 2, 1 + width / 2);
        if (door) walls += "fill 0 SOLID -1 0 2 -1 4 2\nfill 0 SOLID 1 0 2 1 4 2\n";
        return """
                flight 1
                known -40 -12 -32 40 40 80
                fill 0 SOLID:launch -2 -1 -2 2 -1 2
                %s
                fill 0 SOLID:pad %d 4 44 %d 4 46
                start GROUND %s 0 %s 0 0 0 0 0
                gear 100 1 0
                target pad %s 5 45.5 1.25 0
                limits 140 1 0.35 0.2
                """.formatted(walls, k - 1, k + 1, 0.5 + dx, 0.5 + dz, k + 0.5);
    }

    private static Map<String, Scenario> inputs() throws IOException {
        var tasks = new LinkedHashMap<String, Scenario>();
        for (int w : new int[]{0, 3, 1}) {
            for (double dx : new double[]{0, -0.075, 0.075, -0.15, 0.15}) {
                if (w != 1 && dx != 0) continue;
                for (int k = -18; k <= 18; k++) {
                    tasks.put("width" + w + "/" + dx + "/" + k, Scenario.parseTask(corridor(w, false, dx, 0, k)));
                }
            }
        }
        tasks.putAll(Compare.inputs());
        return tasks;
    }

    private static Map<String, Scenario> doors(long seed) {
        var tasks = new LinkedHashMap<String, Scenario>();
        var random = new Random(seed);
        for (int i = 0; i < 256; i++) {
            double x = random.nextDouble(0.25, 0.45) * (random.nextBoolean() ? 1 : -1);
            double z = random.nextDouble(-0.05, 0.05);
            var task = Scenario.parseTask(corridor(3, true, x, z, random.nextInt(-18, 19)));
            for (int j = 0; j < i % 4; j++) task = PlannerChecks.transform(task, true);
            tasks.put("door/" + seed + "/" + i, task);
        }
        return tasks;
    }

    static List<Replay.Frame> profile(int deploy, int ignite) {
        var s = Scenario.parseTask(corridor(0, false, 0, 0, 0));
        var actions = new ArrayList<Control>();
        var look = new Look(0, 0);
        actions.add(new Control(1, look, Set.of(JUMP)));
        if (deploy > 2) actions.add(new Control(deploy - 2, look, Set.of()));
        for (int tick = deploy; tick < deploy + Planner.STRIDE; tick++) {
            var events = EnumSet.noneOf(Scenario.Action.class);
            if (tick == deploy) events.add(DEPLOY);
            if (tick == ignite) events.add(IGNITE);
            actions.add(new Control(1, look, events));
        }
        var frames = new ArrayList<Replay.Frame>();
        var end = Replay.run(Plan.schedule(s, actions), frames::add);
        if (end.result() != Replay.Result.INPUT_END) throw new AssertionError(end);
        return frames;
    }

    private static void profiles() {
        System.out.println("deploy,ignite,tick,mode,y,distance,vy,speed,thrust");
        for (int deploy = 2; deploy <= 8; deploy++) {
            for (int ignite : new int[]{0, deploy, deploy + 1, deploy + 2}) {
                for (var f : profile(deploy, ignite)) {
                    System.out.printf(Locale.ROOT, "%d,%d,%d,%s,%s,%s,%s,%s,%s%n", deploy, ignite, f.tick(),
                            f.mode(), f.position().y(), f.position().z() - 0.5, f.velocity().y(),
                            f.velocity().horizontal(), f.thrust());
                }
            }
        }
    }

    static Replay.Frame straight(Scenario task, double yaw) {
        var path = List.of(new Control(1, task.start().look(), Set.of(JUMP)),
                new Control(Planner.STRIDE, new Look(yaw, 0), Set.of(DEPLOY, IGNITE)));
        return Replay.run(Plan.schedule(task, path), f -> {});
    }

    // Independent diagnostic after planning. Count only the level, immediate
    // deployment profile, even if search found a different successful flight.
    private static boolean straightExit(Scenario task, Double axis) {
        var p = task.start().position();
        var g = task.target().center();
        double yaw = axis == null ? Math.toDegrees(StrictMath.atan2(p.x() - g.x(), g.z() - p.z())) : axis;
        for (double turn = 0; turn < 360; turn += Planner.TURN_STEP) {
            var end = straight(task, yaw + (turn > 180 ? turn - 360 : turn));
            if (end.result() == Replay.Result.INPUT_END && end.mode() == Scenario.Mode.GLIDE) {
                // The test fixtures rotate about the center of the starting block.
                var q = end.position();
                if (Math.max(Math.abs(q.x() - 0.5), Math.abs(q.z() - 0.5)) >= 2.5 + Terrain.HALF_WIDTH) return true;
            }
        }
        return false;
    }

    private static void measure(String name, Scenario task, String method, Double axis, int round) {
        long start = System.nanoTime();
        int cost = 0, cells = 0;
        if (method.equals("geometry")) {
            var scan = Launch.scan(task);
            axis = scan.deployYaw(task);
            cost = scan.steps();
            cells = scan.cells();
        }
        var report = axis == null ? Planner.solve(task, DEFAULT_STEPS - cost, 0)
                : Planner.withDeployYaw(task, DEFAULT_STEPS - cost, axis);
        long ns = System.nanoTime() - start;
        int steps = report.work().steps() + cost;
        var plan = report.plan();
        if (steps > DEFAULT_STEPS || (name.equals("blocked") && plan != null)
                || report.status() == Planner.Status.VERIFICATION_FAILED) throw new AssertionError(name);
        var end = plan == null ? null : plan.execute();
        if (end != null && end.result() != Replay.Result.SUCCESS) throw new AssertionError(name);
        if (round < 0) return;
        String exit = name.startsWith("width") || name.startsWith("door/")
                ? Boolean.toString(straightExit(task, axis)) : "";
        System.out.printf(Locale.ROOT, "%s,%s,%d,%s,%s,%s,%d,%d,%d,%d,%s,%s,%d%n", name, method, round,
                report.status(), axis == null ? "" : axis, exit, steps, cost, cells, report.work().sweeps(),
                end == null ? "" : end.tick(), end == null ? "" : end.requested(), ns);
    }

    public static void main(String... args) throws IOException {
        if (Arrays.equals(args, new String[]{"--profiles"})) {
            profiles();
            return;
        }
        boolean axes = Arrays.equals(args, new String[]{"--axes"});
        boolean timing = Arrays.equals(args, new String[]{"--timing"});
        boolean doors = args.length == 2 && args[0].equals("--doors");
        if (!axes && !timing && !doors && args.length > 0) {
            throw new IllegalArgumentException("usage: LaunchStudy [--profiles | --axes | --doors SEED | --timing]");
        }
        var tasks = doors ? doors(Long.parseLong(args[1])) : inputs();
        System.out.println("task,method,round,status,axis,straightExit,steps,profileSteps,cells,searchSweeps,ticks,rockets,ns");
        var methods = List.of("search", "geometry");
        for (int round = timing ? -3 : 0; round < (timing ? 6 : 1); round++) {
            var order = (round & 1) == 0 ? methods : methods.reversed();
            for (var entry : tasks.entrySet()) {
                String name = entry.getKey();
                var task = entry.getValue();
                if (!axes) {
                    for (var method : order) measure(name, task, method, null, round);
                } else if (name.startsWith("width1/")) {
                    for (int deg : new int[]{0, 2, 5, 10, 20}) measure(name, task, "axis" + deg, (double) deg, round);
                }
            }
        }
    }
}
