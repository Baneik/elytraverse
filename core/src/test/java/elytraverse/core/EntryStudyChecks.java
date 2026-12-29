package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

final class EntryStudyChecks {
    static void check() {
        var gate = new KineticChecks.Gate(80, 0);
        var input = gate.task();
        var task = new Scenario(input.known(), input.start(), new Gear(input.gear().durability(), 1, 0),
                input.target(), input.limits(), input.glideTicks(), input.controls(), input.edits(),
                input.confirmations(), input.burns(), input.cancellations());
        var open = gate.map(Block.AIR);
        var wall = new Block(Shape.SOLID, "");
        // The high gate still has a clear exit, but a second wall interrupts
        // the straight braking path seven blocks before the pad.
        var side = new Terrain(task.known(), c -> c.z() == gate.distance() - 7 && abs(c.x()) <= 4
                ? wall : open.at(c.x(), c.y(), c.z()));
        var straight = EntryStudy.find(task, open, 1000);
        var around = EntryStudy.find(task, side, 1000);
        if (straight.point() == null || around.point() == null || abs(straight.point().x() - around.point().x()) <= 4)
            throw new AssertionError("unchanged blocked approach");
        for (int budget : new int[]{0, 39, around.steps() - 1}) {
            var shortfall = EntryStudy.find(task, side, budget);
            if (shortfall.point() != null || shortfall.steps() > budget)
                throw new AssertionError("unverified landing witness");
        }
        for (var barrier : new Block[]{wall, Block.UNKNOWN, new Block(Shape.DANGER, "")}) {
            var closed = new Terrain(task.known(), c -> max(abs(c.x()), abs(c.z() - gate.distance())) == 6
                    ? barrier : open.at(c.x(), c.y(), c.z()));
            var blocked = EntryStudy.find(task, closed, 3000);
            if (blocked.point() != null || blocked.steps() > 3000)
                throw new AssertionError("crossed " + barrier);
        }

        int budget = 165_000;
        var original = ActionSearch.staged(task, side, 1, budget, true, false, true, true);
        var next = ActionSearch.staged(task, side, 1, budget, true, false, true, true, true);
        if (original.status() != ActionSearch.Status.NO_CONTINUATION || next.status() != ActionSearch.Status.SUCCESS
                || next.steps() <= original.steps() + around.steps() || next.steps() > budget)
            throw new AssertionError("missing alternative entry or incorrect work");
        var stats = KineticReplay.verify(task, side, side, next.paths(), 26, (timing, end) -> {});
        if (stats.used1() != 26) throw new AssertionError("incomplete single-rocket policy");
        var capped = ActionSearch.staged(task, side, 1, next.steps() - 1, true, false, true, true, true);
        if (!capped.paths().isEmpty() || capped.steps() >= next.steps())
            throw new AssertionError("renewed budget during approach retry");
    }
}
