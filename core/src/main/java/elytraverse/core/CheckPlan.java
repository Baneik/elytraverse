package elytraverse.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Re-run a captured static task with the client policy, without starting Minecraft. */
public final class CheckPlan {
    public static void main(String[] args) throws IOException {
        if (args.length != 2)
            throw new IllegalArgumentException("usage: elytraverse.core.CheckPlan input.task level");
        var task = Scenario.parseTask(Files.readString(Path.of(args[0])));
        int level = Integer.parseInt(args[1]);
        var report =
                FlightPolicy.solve(
                        task, task.limits().rockets() == 0 ? 1 : level, Planner.DEFAULT_STEPS);
        System.out.println(report.status() + " " + report.work());
    }
}
