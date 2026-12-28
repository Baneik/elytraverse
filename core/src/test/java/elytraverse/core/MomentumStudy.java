package elytraverse.core;

import elytraverse.core.Physics.Look;
import elytraverse.core.Scenario.Control;

import java.util.*;

import static java.lang.Math.*;

/** Generate known feasible level approaches by prescribing the controls backwards. */
public final class MomentumStudy {
    private static final double DRAG = 0.98f * 0.9;
    private static final double SINK = DRAG * 0.02 / (1 - DRAG);

    // w = v' - c e = a v + b |v| e. Solve |w - b s e|^2 = a^2 s^2 for s >= 0.
    private static Vec previous(Vec next, Look look, double impulse) {
        double a = GlidePath.A, b = GlidePath.B;
        Vec e = Physics.prepare(look).heading();
        Vec w = next.add(e.scale(-impulse));
        double dot = b * (w.x() * e.x() + w.z() * e.z());
        double speed = (hypot(dot, sqrt(a * a - b * b) * w.horizontal()) - dot) / (a * a - b * b);
        return w.add(e.scale(-b * speed)).scale(1 / a);
    }

    static String task(int lead, int brake, double yaw, double turn, double bend, boolean split, int transition) {
        return new Sample(lead, brake, yaw, turn, bend, split ? lead / 2 : 0, 2 * bend, SINK, transition).task();
    }

    private record Sample(int lead, int brake, double yaw, double turn, double bend, int extra, double first,
                          double sink, int transition) {
        String task() {
            List<Control> path = new ArrayList<>();
            if (extra > 0) path.add(new Control(extra, new Look(yaw + first, 0), Set.of()));
            if (lead > extra) path.add(new Control(lead - extra, new Look(yaw + bend, 0), Set.of()));
            path.add(new Control(1, new Look(yaw + turn, 0), Set.of()));
            path.add(new Control(brake, new Look(yaw + 180, 0), Set.of()));
            int ticks = lead + 1 + brake;
            // Level flight fixes the vertical profile even when sink is not yet steady.
            double[] impulse = new double[ticks];
            double u = sink, height = 0;
            for (int i = 0; i < ticks; i++) {
                impulse[i] = GlidePath.A * 0.1 * (u + 0.02);
                u = DRAG * (u + 0.02);
                height += u;
            }
            // Preserve the original steady-state inputs bit for bit.
            height = sink == SINK ? (ticks - 0.5) * SINK : height - u / 2;
            int tick = ticks;
            Vec v = Vec.ZERO, goal = Vec.ZERO;
            for (Control c : path.reversed()) {
                for (int j = 0; j < c.ticks(); j++) {
                    goal = goal.add(v);
                    v = previous(v, c.look(), impulse[--tick]);
                    if (v.horizontal() < Physics.MIN_SPEED) throw new AssertionError("trimmed reference");
                }
            }
            int settling = 21 + transition;
            path.add(new Control(settling, new Look(0, -90), Set.of()));
            String input = """
                    flight 1
                    known -256 -4 -256 256 32 256
                    fill 0 SOLID:pad %d -1 %d
                    start GLIDE 0 %s 0 %s %s %s 0 0
                    gear 100 0 0
                    target pad %s 0 %s 0.1 0
                    limits %d 0 0.003 0.2
                    transition %d
                    """.formatted((int) floor(goal.x()), (int) floor(goal.z()), height,
                    v.x(), -sink, v.z(), goal.x(), goal.z(), ticks + settling, transition);
            var witness = Replay.run(Plan.schedule(Scenario.parseTask(input), path), f -> {});
            if (witness.result() != Replay.Result.SUCCESS) throw new AssertionError("reference " + witness);
            return input;
        }

        void measure(boolean varyPitch, String group) {
            String input = task();
            Scenario task = Scenario.parseTask(input);
            var result = Reachability.solve(task, varyPitch);
            if (result.status() == Reachability.Status.UNREACHABLE || result.steps() > Planner.DEFAULT_STEPS) {
                throw new AssertionError(input + result);
            }
            if (result.plan() != null) {
                var last = Replay.run(Scenario.parse(input + result.plan().script()), f -> {});
                if (last.result() != Replay.Result.SUCCESS || !last.equals(result.plan().execute())) {
                    throw new AssertionError(input + result.plan().script());
                }
            }
            System.out.printf(Locale.ROOT, "%s,%d,%d,%s,%s,%s,%d,%s,%s,%s,%d,%d,%s,%s%n", group, lead, brake,
                    yaw, turn, bend, transition, task.start().velocity().horizontal(), result.status(), result.reason(),
                    result.steps(), extra, first, sink);
        }
    }

    private static void measure(boolean varyPitch, String group, int lead, int brake, double yaw, double turn,
                                double bend, int transition) {
        int extra = group.equals("split") ? lead / 2 : 0;
        new Sample(lead, brake, yaw, turn, bend, extra, 2 * bend, SINK, transition).measure(varyPitch, group);
    }

    public static void main(String... args) {
        boolean varyPitch = args.length > 0 && args[0].equals("--pitch");
        int offset = varyPitch ? 1 : 0;
        if (args.length != offset && (args.length != offset + 2 || !args[offset].equals("--mixed"))) {
            throw new IllegalArgumentException("usage: MomentumStudy [--pitch] [--mixed SEED]");
        }
        System.out.println("group,lead,brake,yaw,turn,bend,transition,speed,status,reason,steps,firstTicks,firstAngle,sink");
        if (args.length > offset) {
            mixed(varyPitch, Long.parseLong(args[offset + 1]));
            return;
        }
        int count = 0;
        for (int lead : new int[]{0, 4, 12}) {
            for (int brake : new int[]{1, 4, 8, 12}) {
                for (int turn : new int[]{-90, 90}) {
                    for (int j = 0; j < 16; j++) {
                        measure(varyPitch, "grid", lead, brake, j * 22.5, turn, 0, count++ % 6);
                    }
                }
            }
        }
        var random = new Random(20261227);
        for (int i = 0; i < 1024; i++) {
            int lead = random.nextInt(17), brake = 1 + random.nextInt(12);
            double yaw = random.nextDouble(-180, 180);
            double turn = random.nextDouble(15, 165) * (random.nextBoolean() ? 1 : -1);
            int transition = random.nextInt(6);
            double bend = copySign(30, turn);
            measure(varyPitch, "straight", lead, brake, yaw, turn, 0, transition);
            if (lead > 0) measure(varyPitch, "bent", lead, brake, yaw, turn, bend, transition);
            if (lead > 1) measure(varyPitch, "split", lead, brake, yaw, turn, bend, transition);
        }
        mixed(varyPitch, 20261228);
    }

    private static void mixed(boolean varyPitch, long seed) {
        var mixed = new Random(seed);
        for (int i = 0; i < 2048; i++) {
            int lead = mixed.nextInt(2, 17), brake = 1 + mixed.nextInt(12);
            double yaw = mixed.nextDouble(-180, 180);
            int sign = mixed.nextBoolean() ? 1 : -1;
            double turn = sign * mixed.nextDouble(15, 165);
            double bend = sign * mixed.nextDouble(85);
            int extra = mixed.nextInt(1, lead);
            double first = sign * mixed.nextDouble(85);
            new Sample(lead, brake, yaw, turn, bend, extra, first, mixed.nextDouble(0.07, 0.19), mixed.nextInt(6))
                    .measure(varyPitch, "mixed");
        }
    }
}
