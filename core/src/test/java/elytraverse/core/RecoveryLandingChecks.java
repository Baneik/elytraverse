package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;

import java.util.*;

/** Recovery after an observed, powered route failure. */
final class RecoveryLandingChecks {
    private static final Block ROCK = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void bridge() {
        var task = Scenario.parseTask("""
                flight 1
                known -128 0 -128 128 256 512
                start GLIDE 0.5 98 0.5 0 0 1.6 0 0
                gear 400 4 17
                target pad 0.5 96 320.5 0.6 0
                limits 1800 4 0.35 0.2
                """);
        var observed = new LinkedHashMap<Cell, Block>();
        var support = new Cell(0, 95, 320);
        var map = new Terrain(task.known(), c -> observed.computeIfAbsent(c,
                ignored -> c.y() == 64 ? ROCK : Block.AIR));
        var pilot = new Cruise(task, map, 1);
        var real = new Replay(task, map);
        var frame = real.initial();
        var controls = new ArrayList<Control>();
        int waiting = 0;
        for (int i = 0; i < 70; i++) {
            // The target becomes valid again during the burn. A fresh
            // request must not displace the committed recovery maneuver.
            if (i == 1) observed.put(support, PAD);
            var d = pilot.decideLive(false, false);
            if (i == 0) {
                require(d.command() == null && pilot.awaitingCoast(), "missing support during burn");
                d = pilot.waitForCoast();
            }
            if (pilot.awaitingCoast()) {
                require(d.status().equals("COAST_WAIT"), "lost coast on target update");
                waiting++;
            }
            var c = d.command();
            require(pilot.recovering() && c != null && c.actions().isEmpty(), "new ignition during recovery");
            controls.add(c);
            frame = real.frame(real.step(c.look(), c.actions()));
            require(frame.result() == Replay.Result.RUNNING && frame.requested() == 0, "powered recovery");
            require(frame.position().equals(pilot.observeLive(frame.velocity()).position()), "coast drift");
        }
        require(waiting == 17 && !pilot.awaitingCoast(), "wrong coast duration");
        var glide = new Start(Mode.GLIDE, frame.position(), frame.velocity(), frame.look());
        var search = Diversion.find(task, frame, pilot.ignitionHoldUntil(), glide, 390,
                c -> c.y() == 64 ? ROCK : Block.AIR);
        require(search.route() != null, "no local landing after coast");

        var edits = new ArrayList<Edit>();
        observed.forEach((cell, block) -> edits.add(new Edit(new Box(cell, cell),
                cell.equals(support) ? Block.AIR : block)));
        var update = new Edit(new Box(support, support), PAD);
        var input = new Scenario(task.known(), task.start(), task.gear(), task.target(), task.limits(),
                task.glideTicks(), controls, Map.of(0, edits, 2, List.of(update)), Set.of(), Map.of(), Set.of());
        require(CruiseAudit.check(input, 1).equals(frame), "coast replay");
    }

    private static void ledge() {
        var task = Scenario.parseTask("""
                flight 1
                known -128 0 -128 128 256 768
                start GLIDE 0.5 98 0.5 0 -0.15 0.9 0 0
                gear 400 4 0
                target pad 0.5 98 640.5 0.6 0
                limits 1800 4 0.35 0.2
                """);
        var frame = new Replay(task).initial();
        // The high pad is geometrically clear but behind us. The ledge
        // between coarse samples can be reached without another rocket.
        var high = new Cell(8, 96, -4);
        var low = new Cell(1, 65, 1);
        var search = Diversion.find(task, frame, 0, task.start(), 400,
                c -> c.equals(high) || c.equals(low) ? ROCK : Block.AIR);
        require(search.tried() == 2 && search.route() != null && search.route().site().support().equals(low),
                "missed close ledge after the first rejected pad");
        require(search.route().path().stream().allMatch(c -> c.actions().isEmpty()), "powered diversion");
        var unsafe = new Cell(2, 65, 1);
        var blocked = Diversion.find(task, frame, 0, task.start(), 400,
                c -> c.equals(low) ? ROCK : c.equals(unsafe) ? Block.UNKNOWN : Block.AIR);
        require(blocked.route() == null, "unknown neighbor next to a ledge");
    }

    static void check() {
        bridge();
        ledge();
    }

    public static void main(String[] args) {
        check();
    }
}
