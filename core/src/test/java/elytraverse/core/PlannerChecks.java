package elytraverse.core;

import elytraverse.core.Planner.Report;
import elytraverse.core.Replay.Frame;
import elytraverse.core.Replay.Result;
import elytraverse.core.Scenario.*;
import elytraverse.core.Terrain.Box;
import elytraverse.core.Terrain.Cell;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static elytraverse.core.Planner.DEFAULT_STEPS;
import static elytraverse.core.Planner.Status.*;

public final class PlannerChecks {
    static final List<String> ROUTES = List.of("air", "climb", "detour", "exit", "glide");

    static String read(String name) throws IOException {
        return Files.readString(Path.of("testing/scenarios/tasks", name + ".task"));
    }

    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }

    private static Report verified(Scenario task) {
        Report report = Planner.solve(task, DEFAULT_STEPS, 0);
        check(report.status() == VERIFIED, "expected a verified plan, got " + report);
        Frame end = report.plan().execute();
        check(end.result() == Result.SUCCESS && end.stable() == 20, "incomplete landing");
        check(report.work().steps() <= DEFAULT_STEPS && report.work().verificationSteps() == end.tick(),
                "missing work accounting");
        return report;
    }

    // Rotate around the center of block (0,0), or reflect in the plane x=0.5.
    private static Box transform(Box b, boolean rotate) {
        var lo = b.min();
        var hi = b.max();
        return rotate
                ? new Box(new Cell(-hi.z(), lo.y(), lo.x()), new Cell(-lo.z(), hi.y(), hi.x()))
                : new Box(new Cell(-hi.x(), lo.y(), lo.z()), new Cell(-lo.x(), hi.y(), hi.z()));
    }

    private static Vec transform(Vec v, boolean rotate) {
        return rotate ? new Vec(1 - v.z(), v.y(), v.x()) : new Vec(1 - v.x(), v.y(), v.z());
    }

    static Scenario transform(Scenario t, boolean rotate) {
        var s = t.start();
        var v = s.velocity();
        var look = new Physics.Look(rotate ? s.look().yaw() + 90 : -s.look().yaw(), s.look().pitch());
        var start = new Start(s.mode(), transform(s.position(), rotate), rotate
                ? new Vec(-v.z(), v.y(), v.x()) : new Vec(-v.x(), v.y(), v.z()), look, s.jumpPower());
        var g = t.target();
        var target = new Target(g.surface(), transform(g.center(), rotate), g.radius(), g.tolerance());
        var edits = t.edits().get(0).stream().map(e -> new Edit(transform(e.box(), rotate), e.block())).toList();
        return new Scenario(transform(t.known(), rotate), start, t.gear(), target, t.limits(),
                t.glideTicks(), List.of(), Map.of(0, edits), Set.of(), Map.of(), Set.of());
    }

    private static void route(String name) throws IOException {
        String input = read(name);
        var task = Scenario.parseTask(input);
        var report = verified(task);
        var plan = report.plan();
        var trace = plan.trace();
        var copy = new ArrayList<Frame>();
        var flight = Scenario.parse(input + "\n" + plan.script());
        Replay.run(flight, copy::add);
        check(trace.equals(copy), name + " exported replay diverged");
        // A fixed trajectory still works when only the target center moves
        // within its margin. The surface and the controls remain unchanged.
        var target = task.target();
        double margin = plan.minMargin();
        check(margin >= 0 && margin <= target.radius(), "invalid target margin");
        var moved = new Target(target.surface(), target.center().add(new Vec(margin / 2, 0, 0)),
                target.radius(), target.tolerance());
        var shifted = new Scenario(task.known(), task.start(), task.gear(), moved, task.limits(), task.glideTicks(),
                flight.controls(), task.edits(), flight.confirmations(), flight.burns(), flight.cancellations());
        check(Replay.run(shifted, f -> {}).result() == Result.SUCCESS, "lost flight inside target margin");
        var again = Planner.solve(task, report.work().steps(), 0);
        check(again.work().equals(report.work()) && again.plan().script().equals(plan.script()), "nondeterminism");
        var shortfall = Planner.solve(task, report.work().steps() - 1, 0);
        check(shortfall.status() == STEP_LIMIT && shortfall.plan() == null, "unverified plan escaped");
        var controller = plan.new Controller();
        check(controller.next(trace.getFirst()).isPresent(), "refused valid observation");
        check(controller.next(trace.getFirst()).isEmpty(), "accepted stale observation");
        check(controller.next(trace.get(1)).isEmpty(), "resumed invalidated flight");
        switch (name) {
            case "glide" -> check(trace.getLast().requested() == 0 && trace.stream()
                    .anyMatch(f -> f.mode() == Mode.GLIDE), "expected unpowered glide");
            case "climb" -> check(trace.getLast().requested() == 1 && trace.stream().anyMatch(Frame::thrust),
                    "expected powered climb");
            case "exit" -> check(trace.stream().anyMatch(f -> f.position().z() <= -3.3), "missed rear exit");
            case "detour" -> check(trace.stream().anyMatch(f -> f.position().z() >= 13 && f.position().z() <= 17
                    && Math.abs(f.position().x() - 0.5) >= 4.8), "missed wall detour");
        }
        verified(transform(task, true));
        verified(transform(task, false));
        System.out.println(name + " ticks=" + trace.getLast().tick() + " " + report.work());
    }

    private static void precision() throws IOException {
        String air = read("air").replace("1.25 0", "0.1 0");
        Report report = verified(Scenario.parseTask(air));
        check(report.work().fitTrials() > 0 && report.work().fitSteps() > 0, "missing fit cost");
        var end = Replay.run(Scenario.parse(air + "\n" + report.plan().script()), frame -> {});
        check(end.equals(report.plan().trace().getLast()), "fitted route failed replay");

        // Preserve a proof of reachability for the tight climb even if the reference budget runs out.
        String climb = read("climb").replace("1.25 0", "0.1 0");
        var proof = Planner.solve(Scenario.parseTask(climb), 600_000, 0);
        check(proof.status() == VERIFIED, "lost narrow climb witness");
        check(Replay.run(Scenario.parse(climb + "\n" + proof.plan().script()), f -> {}).result() == Result.SUCCESS,
                "narrow climb failed replay");
    }

    public static void main(String... args) throws IOException {
        for (String name : ROUTES) route(name);
        precision();
        var blocked = Planner.solve(Scenario.parseTask(read("blocked")), DEFAULT_STEPS, 0);
        check(blocked.status() == REJECTED && blocked.reason() == Result.BLOCKED
                && blocked.plan() == null, "takeoff under a low ceiling");
        var unknown = Planner.solve(Scenario.parseTask(read("glide") + "\nfill 0 UNKNOWN 0 10 0"), DEFAULT_STEPS, 0);
        check(unknown.status() == REJECTED && unknown.reason() == Result.UNKNOWN
                && unknown.plan() == null, "unknown start");
        var limited = Planner.solve(Scenario.parseTask(read("climb")), 2, 0);
        check(limited.status() == STEP_LIMIT && limited.work().steps() == 2 && limited.plan() == null,
                "tick budget overshoot");
        for (String invalid : List.of("control 1 0 0", "fill 1 SOLID 0 0 0", "boost 5 20", "cancel 4")) {
            try {
                Scenario.parseTask(read("air") + "\n" + invalid);
                throw new AssertionError("accepted " + invalid);
            } catch (IllegalArgumentException expected) {
                check(expected.getMessage().contains("static task"), "wrong diagnostic");
            }
        }
        System.out.println("Planner checks passed");
    }
}
