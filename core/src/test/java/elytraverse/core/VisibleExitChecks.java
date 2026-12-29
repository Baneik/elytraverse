package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;
import static java.lang.Math.*;

import java.util.*;

/** Two low galleries connected by a vertical shaft well before the pad. */
final class VisibleExitChecks {
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");
    private static final Box MAP = new Box(new Cell(-128, 0, -128), new Cell(380, 256, 380));
    // This rise requires a rolling handoff under all three physics models.
    private static final int UPPER = 116;

    private static Scenario task(int rockets) {
        var start = new Start(Mode.GROUND, new Vec(.5, 64, .5), Vec.ZERO, new Physics.Look(0, 0));
        return new Scenario(MAP, start, new Gear(432, rockets, 0),
                new Target("pad", new Vec(146.5, UPPER, 87.5), .6, 0),
                new Limits(1200, rockets, .35, .2), 2, List.of(), Map.of(), Set.of(), Map.of(), Set.of());
    }

    private static Block read(Cell c) {
        int x = c.x(), y = c.y(), z = c.z();
        if (y == UPPER - 1 && abs(x - 146) <= 1 && abs(z - 87) <= 1) return PAD;
        if (x < -20 || x > 166 || abs(z - x * 87 / 146) >= 45) return WALL;
        boolean open = x < 67 ? y >= 64 && y < 71 : x >= 83 ? y >= UPPER && y < UPPER + 7
                : y >= 64 && y < UPPER + 7 && abs(z - 39) <= 6;
        return open ? Block.AIR : WALL;
    }

    static void check() {
        var task = task(8);
        var view = new Terrain(MAP, VisibleExitChecks::read);
        var pilot = new Cruise(task, view, 1);
        var hint = new Cruise.Passage(task.start().position(), new Vec(54.5, 67, 32.5));
        pilot.suggest(List.of(hint));
        var d = pilot.decide(true);
        if (!pilot.triedVisibleExit() || pilot.triedSuggestion() || d.command() == null
                || !d.targetKnown() || d.work() > 110_000 || !pilot.estimate().enough())
            throw new AssertionError("verified local prefix before hints " + d.status() + " " + d.work());
        var result = EnclosureStudy.run(task, VisibleExitChecks::read, 1, 2, 10, 0, null,
                146 / hypot(146, 87), 87 / hypot(146, 87), hypot(146, 87));
        if (!result.status().equals("SUCCESS")) throw new AssertionError("rolling ascent " + result);

        var scarce = new Cruise(task(2), view, 1);
        if (scarce.decide(false).command() != null || scarce.triedVisibleExit())
            throw new AssertionError("no rolling launch without a reserve");

        // The hinted exit in the lower gallery stays open. It cannot prove
        // that the shaft leads to the upper floor through unknown or solid cells.
        for (var barrier : List.of(WALL, Block.UNKNOWN)) {
            var closed = new Terrain(MAP, c -> c.y() == 96 ? barrier : read(c));
            var blocked = new Cruise(task, closed, 1);
            blocked.suggest(List.of(hint));
            if (blocked.decide(false).command() != null || !blocked.triedVisibleExit()
                    || !blocked.triedSuggestion())
                throw new AssertionError("unverified continuation " + barrier);
        }

        // Retrying the same preview after a failed attempt cannot bypass
        // the sealed gallery. Short approaches never enter rolling mode.
        for (int distance : new int[] {72, 144}) {
            var level = task.withTarget(new Target("pad", new Vec(distance + .5, 64, .5), .6, 0));
            var gallery = new Terrain(MAP, c -> {
                if (c.y() == 63 && c.x() == distance && c.z() == 0) return PAD;
                return c.y() < 64 || c.y() >= 76 || abs(c.z()) > 8 || c.x() < -8
                        || c.x() == 64 ? WALL : Block.AIR;
            });
            var blocked = new Cruise(level, gallery, 1);
            if (blocked.decide(false).command() != null || blocked.triedVisibleExit() != (distance == 144)
                    || blocked.decide(false).command() != null)
                throw new AssertionError("sealed gallery " + distance);
        }
    }
}
