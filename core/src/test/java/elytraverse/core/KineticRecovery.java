package elytraverse.core;

import elytraverse.core.KineticReplay.Policy;
import elytraverse.core.Replay.Frame;
import elytraverse.core.Scenario.*;

import java.util.*;

import static elytraverse.core.Guidance.*;
import static elytraverse.core.Scenario.Action.IGNITE;
import static java.lang.Math.*;

/** Offline revalidation after one small horizontal push during the first burn. */
final class KineticRecovery {
    private static final double MAX_PUSH = .025;
    private static final int LEAD = 8;

    record Result(String status, List<List<Control>> paths, Policy policy, int steps) {}

    private final Scenario task;
    private final Terrain map;
    private final List<List<Control>> paths;
    private final List<Control> history;
    private final int onset, budget, longest, stride;
    private final boolean repair;
    private int steps;
    private String failure;
    private Vec lead;

    // The caller must already have identified the first ignition delay from earlier
    // observations. The history includes the command on the disturbed tick. Never
    // use this to override damage, contact, a mode change or manual intervention.
    static Result verify(Scenario task, Terrain view, ActionSearch.Branches tree, List<Control> history,
                         int onset, Vec position, Vec velocity, int budget) {
        return check(task, view, tree, history, onset, position, velocity, budget, false);
    }

    // Same observed prefix and safety gates as verify. Only a failed final
    // glide may be replaced, after the last possible timing split.
    static Result repair(Scenario task, Terrain view, ActionSearch.Branches tree, List<Control> history,
                         int onset, Vec position, Vec velocity, int budget) {
        return check(task, view, tree, history, onset, position, velocity, budget, true);
    }

    private static Result check(Scenario task, Terrain view, ActionSearch.Branches tree, List<Control> history,
                                int onset, Vec position, Vec velocity, int budget, boolean repair) {
        int total = tree.paths().size();
        int span = switch (total) {
            case 24, 576 -> 12;
            case 26, 676 -> 13;
            default -> 0;
        };
        if (span == 0 || tree.slots() != (total <= 26 ? 1 : 2) || history.isEmpty()
                || onset < 1 || onset > Plan.DELAY
                || tree.status() != ActionSearch.Status.SUCCESS || task.start().mode() != Mode.GROUND)
            return new Result("NOT_APPLICABLE", List.of(), null, 0);
        task.requireStaticTask();
        int half = total / 2;
        var selected = tree.paths().subList((onset - 1) * half, onset * half);
        if (repair) selected = new ArrayList<>(selected);
        var check = new KineticRecovery(task, view, selected, history, onset, budget, span, repair);
        var root = new Policy();
        if (!check.verify(position, velocity, root))
            return new Result(check.failure, List.of(), null, check.steps);
        var tails = selected.stream().map(path -> path.subList(history.size(), path.size())).toList();
        return new Result("SUCCESS", tails, root, check.steps);
    }

    private KineticRecovery(Scenario task, Terrain view, List<List<Control>> paths, List<Control> history,
                            int onset, int budget, int span, boolean repair) {
        this.repair = repair;
        this.task = task;
        this.map = view.snapshot();
        this.paths = paths;
        this.history = history;
        this.onset = onset;
        this.budget = budget;
        longest = Plan.BURN + span - 1;
        stride = paths.size() / span;
    }

    private boolean reject(String reason) {
        failure = reason;
        return false;
    }

    private boolean verify(Vec position, Vec velocity, Policy root) {
        int elapsed = history.size();
        if (elapsed > budget) return reject("STEP_LIMIT");
        for (var path : paths)
            if (path.size() <= elapsed || !path.subList(0, elapsed).equals(history)) return reject("PREFIX");
        var world = new Replay(task, map);
        Frame f = world.initial();
        if (f.result() != Replay.Result.RUNNING) return reject(f.result().name());
        int ignition = -1;
        Vec coast = null;
        for (var command : history) {
            if (steps >= budget) return reject("STEP_LIMIT");
            if (command.ticks() != 1) return reject("PREFIX");
            boolean fire = command.actions().contains(IGNITE);
            if (fire) {
                if (ignition >= 0 || Cruise.mayLeaveOwner(f.velocity().scale(Plan.DELAY))) return reject("PREFIX");
                ignition = f.tick() + 1;
            }
            int age = f.tick() + 1 - ignition;
            if (f.tick() + 1 == elapsed) coast = Physics.glide(f.velocity(), command.look(), false).velocity();
            steps++;
            var result = world.step(command.look(), command.actions(), f.pending(),
                    ignition >= 0 && age == onset ? longest : 0);
            if (result != Replay.Result.RUNNING) return reject(result.name());
            if (lead != null) {
                var probe = Physics.glide(lead, command.look(), true);
                var hit = world.checkLateral(f, probe.move());
                if (hit != Replay.Result.RUNNING) return reject(hit.name());
                lead = age < onset + LEAD ? probe.velocity() : null;
            } else if (fire) {
                lead = Physics.glide(f.velocity(), command.look(), true).velocity();
            }
            f = world.frame(result);
        }
        int impulses = elapsed - ignition - onset + 1;
        if (impulses < 2 || impulses > Plan.BURN || f.mode() != Mode.GLIDE || !f.thrust()
                || f.pending() || f.awaitingThrust() || f.requested() != 1) return reject("NOT_APPLICABLE");
        var delta = diff(velocity, f.velocity());
        if (dist(position, f.position()) > EPS || abs(delta.y()) > 1e-6 || delta.horizontal() > MAX_PUSH)
            return reject("OUT_OF_RANGE");
        if (delta.horizontal() <= NOISE) return reject("NOT_APPLICABLE");
        // Without the impulse, an entity push can retain up to .05 on each
        // horizontal axis. Only a clearly powered observation is recoverable.
        var off = diff(velocity, coast);
        if (abs(off.y()) <= NOISE && abs(off.x()) <= .05f + NOISE && abs(off.z()) <= .05f + NOISE)
            return reject("AMBIGUOUS");

        // Re-anchor in glide without refuelling, resetting the deadline or
        // peeking at the lifetime. Shorter burns fork at their first coast.
        var limits = task.limits();
        var gear = task.gear();
        var rest = new Scenario(task.known(), new Start(Mode.GLIDE, position, velocity, f.look()),
                new Gear(gear.durability(), gear.rockets() - 1, longest - impulses), task.target(),
                new Limits(limits.ticks() - elapsed, limits.rockets() - 1, limits.horizontal(), limits.descent()),
                task.glideTicks(), List.of(), Map.of(), Set.of(), Map.of(), Set.of());
        var active = new Replay(rest, map);
        var initial = active.initial();
        if (initial.result() != Replay.Result.RUNNING) return reject(initial.result().name());
        return walk(active, initial, root, 0, paths.size(), 0, lead, lead == null ? null : lead.add(delta));
    }

    // Each range has the same observation history. Split at the next possible
    // ignition or burnout, and apply the same control on both sides of the split.
    private boolean walk(Replay world, Frame f, Policy cursor, int lo, int hi, int delay, Vec early, Vec pushed) {
        while (true) {
            if (steps >= budget) return reject("STEP_LIMIT");
            int tick = history.size() + f.tick();
            var path = paths.get(lo);
            if (path.size() <= tick) return reject("INCOMPLETE");
            var c = path.get(tick);
            if (c.ticks() != 1) return reject("INCOMPLETE");
            for (int i = lo + 1; i < hi; i++) {
                var other = paths.get(i);
                if (other.size() <= tick || !other.get(tick).equals(c)) return reject("DIFFERENT_CONTROLS");
            }

            boolean fire = c.actions().contains(IGNITE);
            if (fire) {
                if (f.requested() != 0 || f.pending() || f.awaitingThrust() || f.boostLeft() > 0
                        || stride == 1 || hi - lo != stride || Cruise.mayLeaveOwner(f.velocity().scale(Plan.DELAY)))
                    return reject("IGNITION");
                delay = 0;
            }
            boolean start = f.pending() && delay == 0;
            boolean expire = f.boostLeft() > 0 && f.boostLeft() <= longest - Plan.BURN;
            if (start || expire) {
                var attitude = Physics.prepare(c.look());
                var coast = Physics.glide(f.velocity(), attitude, false).velocity();
                if (dist(coast, Physics.impulse(coast, attitude)) <= 2 * NOISE) return reject("AMBIGUOUS");
            }
            if (start) {
                int mid = lo + stride / 2;
                if (!walk(world.fork(), f, cursor, lo, mid, 1, early, pushed)) return false;
                lo = mid;
                delay = Plan.DELAY;
            } else if (expire) {
                // One first-burn row still spans every possible second timing.
                int mid = lo + (f.requested() == 0 ? stride : 1);
                if (mid >= hi) return reject("INCOMPLETE");
                var off = world.coast();
                if (!walk(off, off.frame(Replay.Result.RUNNING), cursor, lo, mid, delay, early, pushed)) return false;
                lo = mid;
            }

            if (steps >= budget) return reject("STEP_LIMIT");
            int burn = f.awaitingThrust() && (!f.pending() || delay == 1) ? longest : 0;
            steps++;
            var result = world.step(c.look(), c.actions(), f.pending(), burn);
            if (result != Replay.Result.RUNNING && result != Replay.Result.SUCCESS) return reject(result.name());
            if (early != null) {
                var probe = Physics.glide(early, c.look(), true);
                var hit = world.checkLateral(f, probe.move());
                if (hit != Replay.Result.RUNNING) return reject(hit.name());
                boolean keep = f.awaitingThrust() || f.boostLeft() > longest - LEAD;
                early = keep ? probe.velocity() : null;
                // A push may affect the earlier server impulse as well. Preserve
                // both lateral checks until this ignition's original deadline.
                if (pushed != null) {
                    probe = Physics.glide(pushed, c.look(), true);
                    hit = world.checkLateral(f, probe.move());
                    if (hit != Replay.Result.RUNNING) return reject(hit.name());
                    pushed = keep ? probe.velocity() : null;
                }
            } else if (fire) {
                early = Physics.glide(f.velocity(), c.look(), true).velocity();
            }
            f = world.frame(result);
            if (f.impact() != null && f.impact().horizontal() >= Physics.MIN_SPEED) return reject("IMPACT");
            cursor = cursor.accept(c, f.position(), f.velocity());
            if (cursor == null) return reject("AMBIGUOUS");
            if (result == Replay.Result.SUCCESS) {
                for (int i = lo; i < hi; i++) if (paths.get(i).size() != tick + 1) return reject("INCOMPLETE");
                return true;
            }
            // The command which revealed the last burn duration must stay
            // common to both observations. Only its successor may change.
            if (repair && early == null && f.mode() == Mode.GLIDE && f.boostLeft() == 0
                    && !f.pending() && !f.awaitingThrust() && hi - lo == (f.requested() == 0 ? stride : 1)) {
                // A split may have advanced lo. A first-burn row with no
                // second ignition represents the same glide in every column.
                path = paths.get(lo);
                if (path.subList(tick + 1, path.size()).stream().anyMatch(a -> !a.actions().isEmpty())) continue;
                for (int i = lo + 1; i < hi; i++)
                    if (!paths.get(i).equals(path)) return reject("DIFFERENT_CONTROLS");
                return glide(world, f, cursor, lo, hi, tick + 1);
            }
        }
    }

    // Buffer the terminal observations. Never attach an invalid trajectory to
    // the policy, or modify another successfully validated timing.
    private boolean glide(Replay world, Frame entry, Policy cursor, int lo, int hi, int start) {
        var path = paths.get(lo);
        var frames = new ArrayList<Frame>();
        var reason = follow(world.fork(), path, start, frames);
        if (reason != null) {
            if (reason.equals("UNKNOWN") || reason.equals("STEP_LIMIT") || reason.equals("INCOMPLETE"))
                return reject(reason);
            var replacement = reconnect(path, start, entry, frames);
            if (replacement == null) return reject(steps >= budget ? "STEP_LIMIT" : reason);
            // The landing solver proposes an unpowered suffix. Recheck it
            // from the original replay with all resource limits intact.
            frames.clear();
            reason = follow(world, replacement, start, frames);
            if (reason != null) return reject(reason);
            path = replacement;
            Collections.fill(paths.subList(lo, hi), path);
        }
        for (var frame : frames) {
            cursor = cursor.accept(path.get(start++), frame.position(), frame.velocity());
            if (cursor == null) return reject("AMBIGUOUS");
        }
        return true;
    }

    private String follow(Replay world, List<Control> path, int start, List<Frame> frames) {
        for (int i = start; i < path.size(); i++) {
            if (steps >= budget) return "STEP_LIMIT";
            var command = path.get(i);
            if (command.ticks() != 1 || !command.actions().isEmpty()) return "INCOMPLETE";
            steps++;
            var result = world.step(command.look(), command.actions(), false, 0);
            if (result != Replay.Result.RUNNING && result != Replay.Result.SUCCESS) return result.name();
            var f = world.frame(result);
            if (f.impact() != null && f.impact().horizontal() >= Physics.MIN_SPEED) return "IMPACT";
            frames.add(f);
            if (result == Replay.Result.SUCCESS) return i + 1 == path.size() ? null : "INCOMPLETE";
        }
        return "INCOMPLETE";
    }

    private List<Control> reconnect(List<Control> path, int start, Frame entry, List<Frame> frames) {
        // Start just before the failure, then leave progressively more room
        // to brake. The last fallback is the first distinguishable state.
        for (int back : new int[]{3, 6, 12, 24, 32, frames.size() + 1}) {
            int keep = max(0, frames.size() + 1 - back);
            var f = keep == 0 ? entry : frames.get(keep - 1);
            if (f.mode() != Mode.GLIDE) continue;
            var limits = task.limits();
            int ticks = min(256, limits.ticks() - start - keep);
            if (ticks <= 0) continue;
            var local = new Scenario(task.known(), new Start(Mode.GLIDE, f.position(), f.velocity(), f.look()),
                    new Gear(task.gear().durability(), 0, 0), task.target(),
                    new Limits(ticks, 0, limits.horizontal(), limits.descent()), task.glideTicks(),
                    List.of(), Map.of(), Set.of(), Map.of(), Set.of());
            for (int i = 0; i < 2 && steps < budget; i++) {
                var approach = i == 0 ? Reachability.smooth(local, min(budget - steps, 1500), map)
                        : Reachability.close(local, min(budget - steps, 1900), map, true);
                steps += approach.cost();
                if (approach.path() == null) continue;
                var patched = new ArrayList<>(path.subList(0, start + keep));
                patched.addAll(Plan.expand(approach.path()));
                return List.copyOf(patched);
            }
            if (keep == 0 || steps >= budget) break;
        }
        return null;
    }
}
