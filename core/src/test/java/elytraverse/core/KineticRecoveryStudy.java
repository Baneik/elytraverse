package elytraverse.core;

import static java.lang.Math.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;

/** Paired recovery trials on a fixed CavernStudy window, with a full snapshot for independent replay. */
final class KineticRecoveryStudy {
    private static final int TREE_BUDGET = 3_000_000;
    // Measured horizontal speed change in blocks per tick, rotated through eight directions.
    private static final double PUSH = .01139350844354342;
    private record Motion(Vec position, Vec velocity) {}

    private static void trial(CavernStudy data, int window, int id, int width, int budget) {
        var pair = data.pair(id);
        var task = CavernStudy.task(pair);
        var start = pair.start();
        var truth = new Terrain(task.known(), c -> data.read(c, pair.goal()));
        var view = new Terrain(task.known(), c -> window > 0 && (abs(c.x() - floor(start.x())) > window
                || abs(c.z() - floor(start.z())) > window) ? Terrain.Block.UNKNOWN : data.read(c, pair.goal()));
        var tree = ActionSearch.staged(task, view, width, TREE_BUDGET, true, true, true);
        int total = tree.paths().size();
        String key = id + "," + window + "," + Physics.MODEL + "," + width + "," + tree.status() + ","
                + tree.steps() + "," + total / 2 + "," + budget;
        if (tree.steps() > TREE_BUDGET || (total > 0) != (tree.status() == ActionSearch.Status.SUCCESS))
            throw new AssertionError("inconsistent launch tree");
        if (total == 0) {
            System.out.println(key + ",,,,SKIPPED,0,SKIPPED,0,0");
            return;
        }
        KineticReplay.verify(task, view, truth, tree.paths(), tree.slots() == 1 ? 26 : 676, (timing, end) -> {});
        for (int onset = 1; onset <= Plan.DELAY; onset++) {
            // Ignition is requested at tick 2. Even the shortest burn powers flight tick 22.
            // Use its prefix for every lifetime sharing this observed delay.
            int offset = (onset - 1) * (total / 2);
            var path = tree.paths().get(offset);
            var commands = path.iterator();
            var motion = new ArrayList<Motion>();
            var end = KineticReplay.execute(task, truth, KineticReplay.Timing.branch(offset, total), commands::next,
                    (p, v) -> motion.add(new Motion(p, v)));
            if (!end.status().equals("SUCCESS")) throw new AssertionError("failed nominal replay");
            for (int tick : new int[]{6, 10, 16, 22}) {
                var history = path.subList(0, tick);
                var at = motion.get(tick - 1);
                for (int direction = 0; direction < 8; direction++) {
                    double angle = direction * PI / 4;
                    var v = at.velocity.add(new Vec(PUSH * cos(angle), 0, PUSH * sin(angle)));
                    var old = KineticRecovery.verify(task, view, tree, history, onset, at.position, v, budget);
                    var next = KineticRecovery.repair(task, view, tree, history, onset, at.position, v, budget);
                    for (var result : new KineticRecovery.Result[]{old, next}) {
                        if (result.steps() > budget) throw new AssertionError("exceeded recovery budget");
                        if (result.status().equals("SUCCESS"))
                            RecoveryChecks.verify(task, truth, tree, history, onset, at.position, v, result);
                        else if (!result.paths().isEmpty() || result.policy() != null)
                            throw new AssertionError("partial recovery");
                    }
                    if (old.status().equals("SUCCESS") && !old.paths().equals(next.paths()))
                        throw new AssertionError("changed a successful recovery");
                    int changed = 0;
                    for (int i = 0; i < next.paths().size(); i++) {
                        var original = tree.paths().get(offset + i);
                        if (!next.paths().get(i).equals(original.subList(tick, original.size()))) changed++;
                    }
                    System.out.println(key + "," + onset + "," + tick + "," + direction + "," + old.status()
                            + "," + old.steps() + "," + next.status() + "," + next.steps() + "," + changed);
                }
            }
        }
    }

    public static void main(String[] args) throws IOException {
        if (args.length < 4 || args.length > 5)
            throw new IllegalArgumentException("snapshot.gz window id[,id...] width [recoveryBudget]");
        int window = Integer.parseInt(args[1]), width = Integer.parseInt(args[3]);
        int budget = args.length == 5 ? Integer.parseInt(args[4]) : 24_000;
        if (window < 0 || width < 1 || budget < 0)
            throw new IllegalArgumentException("invalid window, width or budget");
        var data = new CavernStudy(Path.of(args[0]));
        System.out.println("id,window,model,width,tree,treeSteps,leaves,budget,onset,tick,direction,"
                + "verify,verifySteps,repair,repairSteps,changed");
        for (var id : args[2].split(",")) trial(data, window, Integer.parseInt(id), width, budget);
    }
}
