package elytraverse.core;

import java.io.IOException;
import java.util.Random;

import static elytraverse.core.PhysicsChecks.near;
import static java.lang.Math.*;

public final class LaunchChecks {
    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }

    private static void timing() {
        var early = LaunchStudy.profile(2, 2);
        var late = LaunchStudy.profile(2, 3);
        var coast = LaunchStudy.profile(2, 0);
        for (int i = 1; i <= 7; i++) {
            var f = early.get(i);
            check(f.requested() == (i >= 2 ? 1 : 0) && f.pending() == (i == 2)
                    && f.thrust() == (i >= 4), "rocket timing at " + i);
            check((f.position().z() > 0.5) == (i >= 5), "movement before impulse");
            check((late.get(i).position().z() > 0.5) == (i >= 6), "delayed launch");
            near("level unpowered glide", 0.5, coast.get(i).position().z());
        }
        near("launch clearance", 2.219999986886978, early.get(1).position().y() + Terrain.STANDING);
        near("travel at tick 7", 3.564118614597567, early.getLast().position().z() - 0.5);
        // Until the fall term turns negative, a glide from rest cannot
        // steer horizontally. Ordinary gravity bounds the fastest reversal.
        double vy = early.get(1).velocity().y();
        for (int i = 2; i <= 5; i++) {
            check(vy > 0.08, "early unpowered horizontal motion");
            vy = (vy - 0.08) * 0.98f;
        }
        check(LaunchStudy.profile(6, 0).get(6).position().z() > 0.5, "unpowered departure");
    }

    private static void ceiling() {
        String text = LaunchStudy.corridor(0, false, 0, 0, 0)
                .replace("start GROUND 0.5 0 0.5", "start GROUND 0.5 0.5 0.5")
                + "fill 0 SLAB:launch -2 0 -2 2 0 2\nfill 0 SOLID -2 3 -2 2 3 2\n";
        var immediate = LaunchStudy.straight(Scenario.parseTask(text), 0);
        check(immediate.result() == Replay.Result.INPUT_END && immediate.position().z() >= 3.3, "early deploy");
        var high = Scenario.parseTask(text.replace("start GROUND 0.5 0.5 0.5 0 0 0 0 0",
                "start GROUND 0.5 0.5 0.5 0 0 0 0 0 0.72"));
        check(Launch.scan(high).steps() == 1, "boosted jump must check standing clearance");
        var blocked = LaunchStudy.straight(high, 0);
        check(blocked.tick() == 1 && blocked.result() == Replay.Result.BLOCKED, "boosted jump hit ceiling");
        var late = Replay.run(Scenario.parse(text + "control 2 0 0 JUMP\ncontrol 1 0 0 DEPLOY\n"), f -> {});
        check(late.tick() == 2 && late.result() == Replay.Result.BLOCKED, "standing under ceiling");
    }

    private static void opening(Scenario task, double lo, double hi) {
        for (int i = 0; i < 4; i++) {
            var scan = Launch.scan(task);
            check(scan.sectors().size() == 1, "opening count " + scan);
            var gap = scan.sectors().getFirst();
            near("center", 0, IEEEremainder(gap.center() + i * PI / 2 - (lo + hi) / 2, 2 * PI));
            near("width", hi - lo, gap.halfWidth() * 2);
            var axis = scan.deployYaw(task);
            check(axis != null, "expected an unsampled opening");
            var report = Planner.withDeployYaw(task, Planner.DEFAULT_STEPS - scan.steps(), axis);
            check(report.plan() != null && report.plan().execute().result() == Replay.Result.SUCCESS,
                    "departure did not connect " + report);
            task = PlannerChecks.transform(task, true);
        }
    }

    private static void passages() throws IOException {
        String tunnel = LaunchStudy.corridor(1, false, 0, 0, 12);
        var centered = Scenario.parseTask(tunnel);
        double half = atan(0.2 / 2.8);
        opening(centered, -half, half);
        // The near and far edges of a full-height doorway constrain opposite sides.
        var oblique = Scenario.parseTask(LaunchStudy.corridor(3, true, 0.3, 0, 12));
        opening(oblique, -atan(0.5 / 2.8), -atan(0.1 / 1.2));
        opening(PlannerChecks.transform(oblique, false), atan(0.1 / 1.2), atan(0.5 / 2.8));
        // The narrower 0.4 offset used to pass a continuous sweep, but the
        // client's larger horizontal component moves through the jamb first.
        var jamb = Scenario.parseTask(LaunchStudy.corridor(3, true, 0.4, 0, 12));
        for (int i = 0; i < 4; i++) {
            var gap = Launch.scan(jamb).sectors().getFirst();
            double yaw = -toDegrees(gap.center());
            check(clearLine(jamb, new Physics.Look(yaw, 0)), "continuous gap lost");
            check(LaunchStudy.straight(jamb, yaw).result() == Replay.Result.BLOCKED, "axis clip missed");
            jamb = PlannerChecks.transform(jamb, true);
        }
        for (String shape : new String[]{"SOLID", "SLAB", "UNKNOWN", "DANGER"}) {
            var closed = Scenario.parseTask(tunnel + "fill 0 " + shape + " 0 1 2\n");
            check(Launch.scan(closed).sectors().isEmpty(), "missed " + shape);
            check(LaunchStudy.straight(closed, 0).result() != Replay.Result.INPUT_END, "passed " + shape);
        }
        var low = Scenario.parseTask(tunnel + "fill 0 SOLID 0 0 2\n");
        check(Launch.scan(low).sectors().equals(Launch.scan(centered).sectors()), "shadow under flight");
        var blocked = Scenario.parseTask(PlannerChecks.read("blocked"));
        check(Launch.scan(blocked).steps() == 1 && Launch.scan(blocked).sectors().isEmpty(), "low ceiling");
        var unpowered = Scenario.parseTask(PlannerChecks.read("glide"));
        check(Launch.scan(unpowered).steps() == 0, "assumed unavailable rocket");
        var boundary = Scenario.parseTask("""
                flight 1
                known 31999999 -1 -4 31999999 5 4
                fill 0 SOLID 31999999 -1 0
                start GROUND 31999999.5 0 0.5 0 0 0 0 0
                gear 100 1 0
                target pad 31999999.5 0 4 1 0
                limits 140 1 0.35 0.2
                """);
        check(Launch.scan(boundary).sectors().size() == 2, "known strip near world edge");
    }

    private static void bends() {
        for (int offset : new int[]{9, 5}) {
            String input = BendStudy.room(offset, 0);
            var task = Scenario.parseTask(input);
            var base = Planner.solve(task, Planner.DEFAULT_STEPS, 0);
            var result = BendStudy.retry(task, base);
            int steps = result.work().steps() + (result == base ? 0 : base.work().steps());
            check(steps <= Planner.DEFAULT_STEPS && result.plan() != null, "missed bend " + offset);
            var plan = result.plan();
            var exit = plan.trace().get(BendStudy.exitTick(plan, 0));
            check(exit.mode() == Scenario.Mode.GLIDE && exit.requested() == 1 && exit.thrust(), "unpowered exit");
            var end = Replay.run(Scenario.parse(input + plan.script()), f -> {});
            check(end.result() == Replay.Result.SUCCESS && end.equals(plan.execute()), "bend replay");
        }
        // A clear first stride can leave no space to turn. The passage axis
        // supplies a witness even when the grid aimed at the shifted pad misses.
        var shifted = Scenario.parseTask(BendStudy.room(9, 2));
        var witness = Planner.withDeployYaw(shifted, Planner.DEFAULT_STEPS, 0);
        check(witness.plan() != null && witness.plan().execute().result() == Replay.Result.SUCCESS,
                "lost shifted target witness");
    }

    private static boolean clearLine(Scenario task, Physics.Look look) {
        var map = new Terrain(task.known());
        for (var e : task.edits().get(0)) map.fill(0, e.box(), e.block());
        var jump = Physics.travel(Vec.ZERO, true, true);
        Vec p = task.start().position().add(jump.move()), v = jump.velocity();
        for (int i = 0; i < Planner.STRIDE; i++) {
            var step = Physics.glide(v, look, i >= Plan.DELAY);
            if (map.sweep(p, step.move(), Terrain.GLIDING, null).kind() != Terrain.Kind.CLEAR) return false;
            p = p.add(step.move());
            v = step.velocity();
        }
        return true;
    }

    // Compare the angular projection with continuous swept volumes, including
    // corners on quadrant boundaries and overhangs hit for part of a tick.
    private static void compare() {
        var random = new Random(20270103);
        for (int i = 0; i < 48; i++) {
            StringBuilder text = new StringBuilder(LaunchStudy.corridor(0, false,
                    random.nextDouble(-0.19, 0.19), random.nextDouble(-0.19, 0.19), 0));
            for (int j = 0; j < 12; j++) {
                int x = random.nextInt(-4, 5), z = random.nextInt(-4, 5);
                if (x == 0 && z == 0) continue;
                String shape = random.nextBoolean() ? "SLAB" : "SOLID";
                text.append("fill 0 ").append(shape).append(" ").append(x).append(" ")
                        .append(random.nextInt(3)).append(" ").append(z).append("\n");
            }
            var task = Scenario.parseTask(text.toString());
            var scan = Launch.scan(task);
            for (int j = 0; j < 128; j++) {
                var look = new Physics.Look(-j * 360.0 / 128, 0);
                double angle = GlidePath.bearing(Physics.prepare(look).heading());
                boolean open = scan.sectors().stream().anyMatch(s ->
                        s.halfWidth() == PI || abs(IEEEremainder(angle - s.center(), 2 * PI)) < s.halfWidth());
                var end = LaunchStudy.straight(task, look.yaw());
                check(open == clearLine(task, look), "profile mismatch " + i + "/" + j);
                check(open || end.result() != Replay.Result.INPUT_END, "missed continuous collision");
            }
        }
    }

    public static void main(String... args) throws IOException {
        timing();
        ceiling();
        passages();
        bends();
        compare();
        System.out.println("Launch checks passed");
    }
}
