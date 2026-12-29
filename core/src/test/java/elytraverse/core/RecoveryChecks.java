package elytraverse.core;

import static elytraverse.core.KineticReplay.*;
import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Check a recovery policy with independent, exhaustive runs from the observed state. */
final class RecoveryChecks {
    private static final int BUDGET = 10_000;
    private static final Vec PUSH = new Vec(.012, 0, 0);

    private static void require(boolean valid, String reason) {
        if (!valid) throw new AssertionError(reason);
    }

    private record Prefix(Replay.Frame frame, int impulses, Vec lead) {}

    // All allowed lifetimes are indistinguishable here. Use the shortest for
    // the prefix so no observation is taken from a future branch.
    private static Prefix prefix(Scenario task, Terrain map, List<Control> history, int onset) {
        var world = new Replay(task, map);
        var f = world.initial();
        Vec lead = null;
        int fire = -100;
        for (var c : history) {
            if (c.actions().contains(Action.IGNITE)) fire = f.tick() + 1;
            int age = f.tick() + 1 - fire;
            if (age == 0) lead = Physics.glide(f.velocity(), c.look(), true).velocity();
            else if (lead != null) lead = Physics.glide(lead, c.look(), true).velocity();
            f = world.frame(world.step(c.look(), c.actions(), age == Plan.ACK, age == onset ? Plan.BURN : 0));
            require(f.result() == Replay.Result.RUNNING, "failed history " + f);
        }
        return new Prefix(f, f.tick() - fire - onset + 1, lead);
    }

    // A fresh in-air replay already includes the first rocket's remaining thrust.
    // Check its outstanding lateral sweeps from both candidate server velocities.
    private static void lateral(Scenario rest, Terrain map, Prefix prefix, List<Control> suffix) {
        var world = new Replay(rest, map);
        var f = world.initial();
        var delta = Guidance.diff(f.velocity(), prefix.frame.velocity());
        Vec[] probes = {prefix.lead, prefix.lead.add(delta)};
        for (int i = 0; i <= 8 - prefix.impulses; i++) {
            var c = suffix.get(i);
            var result = world.step(c.look(), c.actions(), false, 0);
            require(result == Replay.Result.RUNNING, "unsafe early continuation");
            for (int j = 0; j < probes.length; j++) {
                var step = Physics.glide(probes[j], c.look(), true);
                require(world.checkLateral(f, step.move()) == Replay.Result.RUNNING, "unsafe lateral sweep");
                probes[j] = step.velocity();
            }
            f = world.frame(result);
        }
    }

    static void verify(Scenario task, Terrain truth, ActionSearch.Branches tree, List<Control> history,
                       int onset, Vec position, Vec velocity, KineticRecovery.Result recovery) {
        int total = tree.paths().size();
        int count = total / 2;
        require(recovery.status().equals("SUCCESS") && recovery.paths().size() == count && recovery.policy() != null
                && recovery.policy().minGap() > 2 * Guidance.NOISE, "incomplete recovery " + recovery.status());
        var map = truth.snapshot();
        var prefix = prefix(task, map, history, onset);
        require(prefix.impulses >= 2 && prefix.impulses <= Plan.BURN, "unconfirmed thrust");
        var start = new Start(Mode.GLIDE, position, velocity, prefix.frame.look());
        var limit = task.limits();
        var remaining = new Limits(limit.ticks() - history.size(), limit.rockets() - 1,
                limit.horizontal(), limit.descent());
        for (int i = 0; i < count; i++) {
            var timing = Timing.branch((onset - 1) * count + i, total);
            require(timing.delays()[0] == onset, "wrong observed delay");
            var gear = new Gear(task.gear().durability(), task.gear().rockets() - 1,
                    timing.durations()[0] - prefix.impulses);
            var rest = new Scenario(task.known(), start, gear, task.target(), remaining, task.glideTicks(),
                    List.of(), Map.of(), Set.of(), Map.of(), Set.of());
            var next = timing.delays().length == 1 ? new Timing(new int[0], new int[0])
                    : Timing.repeat(1, timing.delays()[1], timing.durations()[1]);
            var path = recovery.paths().get(i);
            var original = tree.paths().get((onset - 1) * count + i);
            var old = original.subList(history.size(), original.size());
            if (!path.equals(old)) {
                var prior = fixed(rest, map, next, old);
                require(!prior.status().equals("SUCCESS"), "replaced a valid glide");
            }
            // No burnout or new ignition is possible during the remaining
            // lead interval. This check is shared across all candidate timings.
            if (i == 0 && prefix.impulses <= 8) lateral(rest, map, prefix, path);
            var commands = path.iterator();
            Policy[] cursor = {recovery.policy()};
            var end = execute(rest, map, next, () -> {
                var action = cursor[0].action();
                require(commands.hasNext() && commands.next().equals(action), "policy disagrees with branch");
                return action;
            }, (p, v) -> {
                var node = cursor[0];
                cursor[0] = node.select(p, v);
                require(cursor[0] != null, "lost observation");
                if (node == recovery.policy()) {
                    require(node.select(p.add(PUSH), v) == null, "ignored position error");
                    require(node.select(p, v.add(new Vec(0, 0, 1))) == null, "ignored velocity error");
                }
            });
            require(end.status().equals("SUCCESS") && !commands.hasNext(), "recovery " + i + " " + end);
        }
    }

    private static void refused(KineticRecovery.Result result, String status) {
        require(result.paths().isEmpty() && result.policy() == null && result.status().equals(status),
                "expected " + status + ", got " + result.status());
    }

    private static void test(KineticChecks.Gate gate, ActionSearch.Branches tree, int onset, int tick) {
        var task = gate.task();
        var history = tree.paths().get((onset - 1) * tree.paths().size() / 2).subList(0, tick);
        var map = gate.map(Block.AIR);
        var f = prefix(task, map, history, onset).frame;
        var position = f.position().add(new Vec(.0005, 0, 0));
        var velocity = f.velocity().add(PUSH);
        var recovered = KineticRecovery.verify(task, map, tree, history, onset, position, velocity, BUDGET);
        require(recovered.steps() <= BUDGET, "recovery exceeded budget");
        verify(task, gate.map(Block.AIR), tree, history, onset, position, velocity, recovered);
        var unchanged = KineticRecovery.repair(task, map, tree, history, onset, position, velocity, BUDGET);
        require(unchanged.policy() != null && unchanged.paths().equals(recovered.paths()),
                "repair changed a valid policy");
        int budget = recovered.steps() - 1;
        var partial = KineticRecovery.verify(task, map, tree, history, onset, position, velocity, budget);
        refused(partial, "STEP_LIMIT");
        require(partial.steps() <= budget, "exceeded shortened limit");

        refused(KineticRecovery.verify(task, map, tree, history, 0, position, velocity, BUDGET), "NOT_APPLICABLE");
        refused(KineticRecovery.verify(task, map, tree, history, onset, position.add(PUSH), velocity, BUDGET),
                "OUT_OF_RANGE");
        refused(KineticRecovery.verify(task, map, tree, history, onset, position, velocity.withY(0), BUDGET),
                "OUT_OF_RANGE");
        refused(KineticRecovery.verify(task, map, tree, history, onset, position, velocity.add(PUSH.scale(2)), BUDGET),
                "OUT_OF_RANGE");
        refused(KineticRecovery.verify(task, gate.map(Block.UNKNOWN), tree, history, onset, position, velocity, BUDGET),
                "UNKNOWN");
        refused(KineticRecovery.verify(task, gate.map(new Block(Shape.SOLID, "")), tree, history, onset,
                position, velocity, BUDGET), "BLOCKED");
        var incomplete = new ActionSearch.Branches(tree.paths().subList(0, tree.paths().size() - 1),
                tree.steps(), tree.status(), tree.slots());
        refused(KineticRecovery.verify(task, map, incomplete, history, onset, position, velocity, BUDGET),
                "NOT_APPLICABLE");
    }

    static void check() {
        var gate = new KineticChecks.Gate(52, 8);
        var twin = ActionSearch.twin(gate.task(), gate.map(Block.AIR), 1, 165_000, true);
        test(gate, twin, 1, 4);

        var longer = new KineticChecks.Gate(74, 4);
        var task = longer.task();
        var map = longer.map(Block.AIR);
        var single = ActionSearch.staged(task, map, 1, 165_000, true, false);
        test(longer, single, 2, 5);
        // Near steady flight the observed velocity could also be a coast.
        var history = single.paths().getFirst().subList(0, 11);
        var f = prefix(task, map, history, 1).frame;
        refused(KineticRecovery.verify(task, map, single, history, 1, f.position(), f.velocity().add(PUSH), BUDGET),
                "AMBIGUOUS");
        refused(KineticRecovery.repair(task, map, single, history, 1, f.position(), f.velocity().add(PUSH), BUDGET),
                "AMBIGUOUS");

        // The last common powered tick still admits the shortest and longest
        // burns. A backward push leaves unsafe horizontal speed at touchdown.
        history = single.paths().getLast().subList(0, 23);
        f = prefix(task, map, history, 2).frame;
        var position = f.position().add(new Vec(.0005, 0, 0));
        var velocity = f.velocity().add(new Vec(0, 0, -.012));
        refused(KineticRecovery.verify(task, map, single, history, 2, position, velocity, BUDGET), "IMPACT");
        var repaired = KineticRecovery.repair(task, map, single, history, 2, position, velocity, BUDGET);
        require(repaired.steps() <= BUDGET, "repair exceeded budget");
        verify(task, longer.map(Block.AIR), single, history, 2, position, velocity, repaired);
        int count = repaired.paths().size(), changed = 0;
        for (int i = 0; i < count; i++) {
            var old = single.paths().get(count + i);
            var tail = repaired.paths().get(i);
            if (old.subList(history.size(), old.size()).equals(tail)) continue;
            // The revealing move still belongs to the shared prefix. On the
            // longest burn the final impulse already proves the duration.
            int shared = Math.min(i + 1, count - 1);
            require(tail.subList(0, shared).equals(old.subList(history.size(), history.size() + shared)),
                    "changed action before observed burnout");
            require(tail.stream().allMatch(c -> c.actions().isEmpty()), "powered repair");
            changed++;
        }
        require(changed > 0 && changed < count, "expected a mix of repaired and retained glides");
        int budget = repaired.steps() - 1;
        var partial = KineticRecovery.repair(task, map, single, history, 2, position, velocity, budget);
        refused(partial, "STEP_LIMIT");
        require(partial.steps() <= budget, "repair exceeded shortened limit");
        refused(KineticRecovery.repair(task, longer.map(Block.UNKNOWN), single, history, 2, position, velocity, BUDGET),
                "UNKNOWN");
        var wall = longer.map(new Block(Shape.SOLID, ""));
        refused(KineticRecovery.repair(task, wall, single, history, 2, position, velocity, BUDGET), "BLOCKED");
    }
}
