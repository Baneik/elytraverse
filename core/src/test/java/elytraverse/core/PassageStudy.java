package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;

import static java.lang.Math.*;

import java.util.*;

/** Stress the controller with an incoming glide, a low roof and no spare rockets. */
public final class PassageStudy {
    private static final Box BOUNDS = new Box(new Cell(-256, -64, -256), new Cell(256, 319, 256));
    private static final Block PAD = new Block(Shape.SOLID, "pad");
    private static final Block WALL = new Block(Shape.SOLID, "");

    private record Passage(
            int angle, int lead, int length, int height, double y, double speed, double vy) {
        Block obstacle(Cell c, double sx, double sz) {
            double along = c.x() * sx + c.z() * sz;
            if (along >= lead && along < lead + length && c.y() < 100
                    || along >= lead - 18 && along < lead + length + 18 && c.y() == 100 + height)
                return WALL;
            return Block.AIR;
        }

        void run(int left, int actual, boolean verify) {
            double a = toRadians(angle), sx = sin(a), sz = cos(a);
            var start =
                    new Start(
                            Mode.GLIDE,
                            new Vec(.5, y, .5),
                            new Vec(speed * sx, vy, speed * sz),
                            GlidePath.look(a, 0));
            var goal = new Vec(.5 + round(144 * sx), 64, .5 + round(144 * sz));
            var task =
                    new Scenario(
                            BOUNDS,
                            start,
                            new Gear(400, 0, left),
                            new Target("pad", goal, .6, 0),
                            new Limits(800, 0, .35, .2),
                            2,
                            List.of(),
                            Map.of(),
                            Set.of(),
                            Map.of(),
                            Set.of());
            var terrain =
                    new Terrain(
                            BOUNDS,
                            c ->
                                    c.y() == 63
                                                    && abs(c.x() + .5 - goal.x()) <= 2
                                                    && abs(c.z() + .5 - goal.z()) <= 2
                                            ? PAD
                                            : obstacle(c, sx, sz));
            var pilot = new Cruise(task, terrain, 1);
            var real = new Replay(task, terrain);
            var f = real.initial();
            var margin = new Clearance(new Terrain(BOUNDS, c -> obstacle(c, sx, sz)));
            int work = 0, peak = 0;
            boolean passed = false;
            String status = "";
            while (f.result() == Replay.Result.RUNNING) {
                var d = pilot.decide(verify && f.tick() == 0);
                work += d.work();
                peak = max(peak, d.work());
                var cmd = d.command();
                if (verify && f.tick() == 0 && d.preview().size() != 19)
                    throw new AssertionError("incomplete glide horizon");
                if (cmd == null) {
                    status = d.status();
                    break;
                }
                // Only the execution environment sees the sampled expiry time.
                if (f.tick() == actual && actual < left) real = real.coast();
                var before = f.position();
                f = real.frame(real.step(cmd.look(), cmd.actions()));
                if (!pilot.observe(f.velocity()).equals(f)) throw new AssertionError("observation");
                if (f.impact() != null && f.impact().horizontal() >= Physics.MIN_SPEED)
                    throw new AssertionError("residual slide");
                var p = f.position();
                if (f.mode() == Mode.GLIDE) margin.move(before, p);
                // Leave a voxel diagonal beyond the last row before counting passage.
                if ((p.x() - .5) * sx + (p.z() - .5) * sz >= lead + length + 2) passed = true;
            }
            if (status.isEmpty()) status = f.result().name();
            if (verify) {
                if (!passed || f.result() != Replay.Result.SUCCESS || margin.gap() < .25)
                    throw new AssertionError("burnout " + actual + " at " + angle + ": " + status);
                return;
            }
            System.out.printf(
                    Locale.ROOT,
                    "%d,%d,%d,%d,%s,%s,%s,%d,%d,%s,%s,%d,%d,%d,%s,%.3f%n",
                    angle,
                    lead,
                    length,
                    height,
                    y,
                    speed,
                    vy,
                    left,
                    actual,
                    passed,
                    status,
                    f.tick(),
                    work,
                    peak,
                    margin.gap(),
                    f.position().y());
        }
    }

    static void check() {
        // Both extreme burn times worked with a fixed climb. All three
        // intermediate expiries lost the forward speed needed to get out.
        for (int angle : new int[] {0, 45, 180, 225}) {
            var p = new Passage(angle, 12, 24, 4, 100.5, 1.3, -.1);
            for (int actual = 0; actual <= 4; actual++) p.run(4, actual, true);
            // Enter above the same roof. Diving and then repeatedly pulling
            // up used to exhaust forward momentum before reaching its edge.
            new Passage(angle, 12, 24, 4, 112, 1, -.4).run(0, 0, true);
        }
    }

    public static void main(String[] args) {
        boolean all = args.length == 2 && args[0].equals("--all");
        if (!all && args.length != 1)
            throw new IllegalArgumentException("PassageStudy [--all] SEED");
        System.out.println(
                "angle,lead,length,height,y,speed,vy,left,actual,passed,status,ticks,work,peak,clearance,endY");
        var r = new SplittableRandom(Long.parseLong(args[args.length - 1]));
        for (int i = 0; i < 240; i++) {
            int angle = r.nextInt(360), lead = r.nextInt(3, 17);
            int length = r.nextInt(6, 26), height = r.nextInt(2, 13);
            var p =
                    new Passage(
                            angle,
                            lead,
                            length,
                            height,
                            r.nextDouble(99, 100 + height - .7),
                            r.nextDouble(.8, 1.7),
                            r.nextDouble(-.25, .25));
            for (int left : new int[] {0, 4, 12, 20}) {
                p.run(left, left, false);
                int earliest = max(0, left - 11);
                if (left > 0) p.run(left, earliest, false);
                if (all)
                    for (int actual = earliest + 1; actual < left; actual++)
                        p.run(left, actual, false);
            }
        }
    }
}
