package elytraverse.core;

import static elytraverse.core.KineticReplay.*;
import static elytraverse.core.Terrain.*;
import static java.lang.Math.abs;

import java.util.ArrayList;
import java.util.List;

/** A high offset aperture forces the flyer to leave the direct line and turn back. */
final class KineticChecks {
    private static final int BUDGET = 165_000;
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block PAD = new Block(Shape.SOLID, "pad");

    record Gate(int distance, int offset) {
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
        var stats = verify(task, gate.map(Block.AIR), gate.map(Block.AIR), batch.paths(), count, (t, e) -> {});
        require(stats.used1() == count, "unexpected second ignition");
    }

    private static void reject(Gate gate, List<List<Scenario.Control>> paths) {
        try {
            compile(gate.task(), gate.map(Block.AIR), paths);
        } catch (AssertionError expected) {
            return;
        }
        throw new AssertionError("accepted incomplete or clairvoyant policy");
    }

    private static void twin(boolean extraImpulse) {
        var gate = new Gate(52, 8);
        var task = gate.task();
        int n = extraImpulse ? 26 : 24;
        var batch = ActionSearch.twin(task, gate.map(Block.AIR), 1, BUDGET, extraImpulse);
        var paths = batch.paths();
        require(batch.steps() <= BUDGET && paths.size() == n * n, "incomplete timing product");
        var before = new ArrayList<Outcome>();
        var stats = verify(task, gate.map(Block.AIR), gate.map(Block.AIR), paths, n * n, (t, e) -> before.add(e));
        require(stats.used1() > 0 && stats.used2() > 0 && stats.used2() % n == 0
                && stats.minGap() > 2 * Guidance.NOISE, "invalid timing product " + stats);
        if (extraImpulse) return;
        var capped = ActionSearch.tree(task, gate.map(Block.AIR), 1, batch.steps(), false, 2, true);
        require(capped.paths().equals(paths) && capped.steps() <= batch.steps(), "changed without spare budget");
        var smooth = ActionSearch.tree(task, gate.map(Block.AIR), 1, BUDGET, false, 2, true);
        var history = before.iterator();
        var after = verify(task, gate.map(Block.AIR), gate.map(Block.AIR), smooth.paths(), n * n, (t, end) -> {
            var old = history.next();
            require(end.turns90() <= old.turns90() && end.ticks() <= old.ticks() && end.rockets() == old.rockets(),
                    "polished branch regressed");
        });
        require(smooth.steps() <= BUDGET && after.totalTurns90() < stats.totalTurns90(), "no turn improvement");

        var shortfall = ActionSearch.twin(task, gate.map(Block.AIR), 1, batch.steps() - 1, false);
        require(shortfall.status() == ActionSearch.Status.STEP_LIMIT && shortfall.paths().isEmpty()
                && shortfall.steps() < batch.steps(), "partial second-rocket budget");
        reject(gate, paths.subList(0, paths.size() - 1));

        // Delay 1, burn 20 requires another rocket. The slightly different
        // command still lands, but is chosen before the second burn can differ.
        var altered = new ArrayList<>(paths);
        var path = new ArrayList<>(paths.get(1));
        int request = 0;
        for (int i = 0; i < path.size(); i++)
            if (path.get(i).actions().contains(Scenario.Action.IGNITE)) request = i + 1;
        var c = path.get(request);
        var look = new Physics.Look(c.look().yaw() + .5, c.look().pitch());
        path.set(request, new Scenario.Control(1, look, c.actions()));
        var landing = fixed(task, gate.map(Block.AIR), Timing.branch(1, n * n), path);
        require(landing.rockets() == 2 && landing.status().equals("SUCCESS"), "invalid counterexample");
        altered.set(1, path);
        reject(gate, altered);
    }

    private static void staged() {
        // Waiting before the second ignition recovers the short gate. Trying
        // a single rocket first avoids the entire second timing product.
        var shortGate = new Gate(74, 4);
        var shortTask = shortGate.task();
        var pair = ActionSearch.twin(shortTask, shortGate.map(Block.AIR), 1, BUDGET, true);
        var both = verify(shortTask, shortGate.map(Block.AIR), shortGate.map(Block.AIR),
                pair.paths(), 26 * 26, (t, e) -> {});
        require(both.used2() > 0, "missing second ignition");
        var single = ActionSearch.staged(shortTask, shortGate.map(Block.AIR), 1, BUDGET, true, true);
        var one = verify(shortTask, shortGate.map(Block.AIR), shortGate.map(Block.AIR), single.paths(), 26, (t, e) -> {});
        require(single.slots() == 1 && one.used1() == 26, "expanded unused rocket");

        // A more distant gate needs the second search. Its budget includes the
        // attempts spent on the unsuccessful single-rocket tree.
        var far = new Gate(104, 2);
        var task = far.task();
        int budget = 400_000;
        var result = ActionSearch.staged(task, far.map(Block.AIR), 1, budget, false, false);
        var stats = verify(task, far.map(Block.AIR), far.map(Block.AIR), result.paths(), 24 * 24, (t, e) -> {});
        require(result.slots() == 2 && result.steps() <= budget && stats.used2() > 0, "missing second stage");
        var shortfall = ActionSearch.staged(task, far.map(Block.AIR), 1, result.steps() - 1, false, false);
        require(shortfall.status() == ActionSearch.Status.STEP_LIMIT && shortfall.paths().isEmpty()
                && shortfall.steps() < result.steps(), "second stage reset budget");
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
        twin(false);
        twin(true);
        staged();
        RecoveryChecks.check();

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
        refinedGlide();
        retryEntry();
    }

    private static void refinedGlide() {
        // With a single beam entry only the shorter actions can recover this gate.
        var gate = new Gate(82, 3);
        var task = gate.task();
        var coarse = ActionSearch.staged(task, gate.map(Block.AIR), 1, BUDGET, true, false);
        require(coarse.status() == ActionSearch.Status.NO_CONTINUATION, "expected a missed glide");
        var fine = ActionSearch.staged(task, gate.map(Block.AIR), 1, BUDGET, true, false, true);
        var stats = verify(task, gate.map(Block.AIR), gate.map(Block.AIR), fine.paths(), 26, (t, e) -> {});
        require(fine.steps() <= BUDGET && fine.slots() == 1 && stats.used1() == 26, "incomplete refined glide");
        var capped = ActionSearch.staged(task, gate.map(Block.AIR), 1, fine.steps() - 1, true, false, true);
        require(capped.status() == ActionSearch.Status.STEP_LIMIT && capped.paths().isEmpty()
                && capped.steps() < fine.steps(), "refinement reset budget");
    }

    private static void retryEntry() {
        var gate = new Gate(39, 10);
        var task = gate.task();
        var first = ActionSearch.staged(task, gate.map(Block.AIR), 1, BUDGET, true, false, true);
        require(first.status() == ActionSearch.Status.NO_NOMINAL, "expected a missed entry");
        var retry = ActionSearch.staged(task, gate.map(Block.AIR), 1, BUDGET, true, false, true, true);
        var stats = verify(task, gate.map(Block.AIR), gate.map(Block.AIR), retry.paths(), 26, (t, e) -> {});
        require(retry.slots() == 1 && stats.used1() == 26 && retry.steps() <= BUDGET, "incomplete entry retry");
        var capped = ActionSearch.staged(task, gate.map(Block.AIR), 1, retry.steps() - 1, true, false, true, true);
        require(capped.status() == ActionSearch.Status.STEP_LIMIT && capped.paths().isEmpty()
                && capped.steps() < retry.steps(), "entry retry reset budget");
    }
}
