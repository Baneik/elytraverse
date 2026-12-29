package elytraverse.core;

import static elytraverse.core.KineticReplay.*;
import static elytraverse.core.Terrain.*;
import static java.lang.Math.abs;

/** A high offset aperture forces the flyer to leave the direct line and turn back. */
final class KineticChecks {
    private static final int BUDGET = 165_000;
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");

    private record Gate(int distance, int offset) {
        Scenario task() {
            return CavernStudy.task(new CavernStudy.Pair(new Vec(.5, 64, .5), new Vec(.5, 64, distance + .5)));
        }

        Terrain map(Block opening) {
            return new Terrain(task().known(), c -> {
                int x = c.x(), y = c.y() - 64, z = c.z();
                if (y == -1 && abs(x) <= 1 && abs(z - distance) <= 1) return PAD;
                if (y < 0 || y >= 16 || abs(x) > 24 || z < -6 || z > distance + 12) return WALL;
                if (z >= distance / 2 && z < distance / 2 + 3)
                    return abs(x - offset) <= 2 && y >= 8 ? opening : WALL;
                return Block.AIR;
            });
        }

        ActionSearch.Result plan(int width, int budget, Block opening, Timing timing) {
            var result = ActionSearch.solve(task(), map(opening), width, budget, timing.delays(), timing.durations());
            require(result.steps() <= budget, "search exceeded budget");
            return result;
        }
    }

    private static void require(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }

    private static void branches(Gate gate, boolean extraImpulse) {
        var task = gate.task();
        int count = extraImpulse ? 26 : 24;
        var batch = ActionSearch.branch(task, gate.map(Block.AIR), 16, BUDGET, extraImpulse);
        require(batch.steps() <= BUDGET && batch.paths().size() == count, "missing shared branches");
        if (!extraImpulse) {
            // Even a last-step shortfall must invalidate the entire policy.
            var shortfall = ActionSearch.branch(task, gate.map(Block.AIR), 16, batch.steps() - 1);
            require(shortfall.paths().isEmpty() && shortfall.steps() < batch.steps(), "partial branch budget");
        }
        var policy = compile(task, gate.map(Block.AIR), batch.paths());
        for (int i = 0; i < count; i++) {
            var reached = policy.fly(task, gate.map(Block.AIR), Timing.single(i, count));
            require(reached.status().equals("SUCCESS") && reached.rockets() == 1, "branch " + i + " " + reached);
        }
    }

    static void check() {
        var gate = new Gate(40, 16);
        var task = gate.task();
        var nominal = Timing.repeat(1, Plan.DELAY, Plan.BURN);
        require(gate.plan(1, BUDGET, Block.AIR, nominal).controls().isEmpty(), "single state reached aperture");
        require(gate.plan(16, 4, Block.AIR, nominal).controls().isEmpty(), "accepted partial search");
        var controls = gate.plan(16, BUDGET, Block.AIR, nominal).controls();
        var end = fixed(task, gate.map(Block.AIR), nominal, controls);
        require(end.status().equals("SUCCESS") && end.ticks() == controls.size() && end.rockets() == 1,
                "multi-state replay " + end);
        for (var closure : new Block[]{WALL, Block.UNKNOWN}) {
            require(gate.plan(16, BUDGET, closure, nominal).controls().isEmpty(), "planned through " + closure);
            var blocked = fixed(task, gate.map(closure), nominal, controls);
            require(blocked.status().equals(closure == WALL ? "BLOCKED" : "UNKNOWN"), "ineffective gate " + blocked);
        }

        // One feasible schedule does not suffice if a different burnout strands the craft.
        var longest = Timing.repeat(1, 2, 31);
        require(!gate.plan(3, BUDGET, Block.AIR, longest).controls().isEmpty(), "missing long burn");
        var incomplete = ActionSearch.branch(task, gate.map(Block.AIR), 3, BUDGET);
        require(incomplete.paths().isEmpty(), "accepted incomplete branches");
        branches(gate, false);
        branches(gate, true);

        var longer = new Gate(64, 12);
        var mixed = new Timing(new int[]{2, 1}, new int[]{20, 31});
        var route = longer.plan(16, BUDGET, Block.AIR, mixed).controls();
        var landing = fixed(longer.task(), longer.map(Block.AIR), mixed, route);
        require(landing.status().equals("SUCCESS") && landing.rockets() == 2, "mixed replay " + landing);

        // The nominal route has one ignition. Observing the short first burn
        // must change the control stream, including a second ignition.
        var forecast = longer.plan(16, BUDGET, Block.AIR, Timing.repeat(8, 2, 31)).controls();
        require(forecast.stream().filter(c -> c.actions().contains(Scenario.Action.IGNITE)).count() == 1,
                "expected a single nominal ignition");
        var pilot = ActionSearch.rolling(longer.task(), longer.map(Block.AIR), 16, BUDGET);
        var flown = run(longer.task(), longer.map(Block.AIR), mixed, pilot::next, pilot::observe);
        require(flown.status().equals("SUCCESS") && flown.rockets() == 2 && pilot.searches() > 1
                && pilot.peakSteps() <= BUDGET && pilot.steps() > pilot.peakSteps(), "rolling recovery " + flown);

        var invalid = ActionSearch.rolling(task, gate.map(Block.AIR), 16, BUDGET);
        require(invalid.next() != null, "missing jump");
        invalid.observe(Vec.ZERO);
        require(invalid.next() == null, "continued after an impossible velocity");
    }
}
