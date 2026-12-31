package elytraverse.core;

import elytraverse.core.Replay.Frame;
import elytraverse.core.Replay.Result;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static elytraverse.core.PhysicsChecks.report;
import static elytraverse.core.Replay.Result.*;

public final class Checks {
    private static String example(String name) throws IOException {
        return Files.readString(Path.of("testing/scenarios/examples", name + ".flight"));
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static List<Frame> expect(String text, Result result, int tick) {
        Scenario input = Scenario.parse(text);
        var frames = new ArrayList<Frame>();
        Frame last = Replay.run(input, frames::add);
        check(last.tick() == tick && last.result() == result,
                "expected " + result + " at " + tick + " actual " + last);
        check(frames.size() == tick + 1 && last.equals(frames.getLast()), "extra or missing frame");
        var repeated = new ArrayList<Frame>();
        Replay.run(input, repeated::add);
        check(frames.equals(repeated), "different states when replaying the same input");
        return frames;
    }

    private static void invalid(String text) {
        try {
            Replay.run(Scenario.parse(text), frame -> {});
            throw new AssertionError("accepted invalid input");
        } catch (IllegalArgumentException expected) {
            check(!expected.getMessage().isBlank(), "missing diagnostic");
        }
    }

    private static void flight(String turn) {
        var path = expect(turn, SUCCESS, 94);
        // Fork before every tick, including the pending request and landing transition.
        Scenario input = Scenario.parse(turn);
        Replay cursor = new Replay(input);
        check(cursor.initial().equals(path.getFirst()), "initial frame");
        int tick = 0;
        outer: for (var control : input.controls()) {
            for (int i = 0; i < control.ticks(); i++) {
                Replay branch = cursor.fork();
                Result result = branch.step(control.look(), i == 0 ? control.actions() : Set.of());
                check(branch.frame(result).equals(path.get(++tick)), "forked state at " + tick);
                check(cursor.frame(RUNNING).tick() == tick - 1, "mutated parent");
                cursor = branch;
                if (result == SUCCESS) break outer;
            }
        }
        check(tick == 94 && cursor.queries() > tick, "branch accounting");
        report("takeoff.y", 0.41999998688697815, path.get(1).position().y());
        String start = "start GROUND 0 0 0 0 0 0 0 0";
        for (int level : new int[]{1, 2}) {
            float power = .42f + .1f * level;
            String boosted = turn.replace(start, start + " " + power);
            var jump = expect(boosted + "\ncancel 2", CANCELLED, 2).get(1);
            PhysicsChecks.near("boosted jump", power, jump.position().y());
            PhysicsChecks.near("boosted velocity", (power - .08) * .98f, jump.velocity().y());
        }
        for (String invalidPower : List.of("NaN", "Infinity", "-1", "0", "129"))
            invalid(turn.replace(start, start + " " + invalidPower));
        invalid(turn.replace(start, "start GLIDE 0 0 0 0 0 0 0 0 0.52"));
        check(path.get(3).pending() && path.get(3).available() == 0, "request must reserve a rocket");
        check(!path.get(4).pending() && path.get(4).awaitingThrust(), "confirmation before impulse");
        boolean rounded = Physics.MODEL == Physics.Model.ROUNDED;
        report("delayed boost.z", 0, path.get(5).position().z());
        report("delayed boost.vz", rounded ? 0.8370929032564163 : 0.8370787173509597, path.get(5).velocity().z());
        report("following tick.z", rounded ? 0.8235426158318266 : 0.8235286595581058, path.get(6).position().z());
        check(path.stream().filter(Frame::thrust).count() == 10 && !path.get(15).thrust(), "burn duration");
        report("turn.vz", rounded ? 1.0959723558605277 : 1.0959545136722353, path.get(33).velocity().z());
        report("contact.vy", rounded ? -0.14938002256458285 : -0.1493800284860689, path.get(70).impact().y());
        report("stopped.z", rounded ? 38.19027817366073 : 38.189523358036126, path.getLast().position().z());
        check(path.get(93).stable() == 19 && path.get(94).stable() == 20, "stability window");
        int width = Frame.HEADER.split(",").length;
        check(path.stream().allMatch(f -> f.csv().split(",").length == width), "CSV columns");

        expect(turn.replace("GROUND 0 0 0", "GROUND 0 0 4"), NO_SUPPORT, 0);
        expect(turn + "\nfill 0 SOLID 0 1 0", BLOCKED, 0);
        expect(turn + "\nfill 0 SOLID 0 2 0", BLOCKED, 1);
        expect(turn + "\ncancel 3", CANCELLED, 3);
        expect(turn.replace("JUMP", "DEPLOY"), DEPLOY_REQUIRES_AIR, 1);
        expect(turn.replace("DEPLOY", "JUMP"), JUMP_REQUIRES_GROUND, 2);
        expect(turn.replace("DEPLOY", "IGNITE"), IGNITE_REQUIRES_GLIDE, 2);
        expect(turn.replace("gear 100", "gear 1"), UNUSABLE_WINGS, 2);
        expect(turn.replace("120 1", "120 0"), ROCKET_LIMIT, 3);
        expect(turn.replace("gear 100 1", "gear 100 0"), NO_ROCKETS, 3);
        String repeat = turn.replace("14 0 -10 IGNITE", "1 0 -10 IGNITE\ncontrol 13 0 -10 IGNITE");
        expect(repeat, ROCKET_BUSY, 4);
        expect(repeat.replace("confirm 4", "confirm 3"), ROCKET_BUSY, 4);
        var late = expect(turn.replace("confirm 4", "confirm 8"), SUCCESS, 94);
        check(late.get(5).pending() && late.get(5).thrust(), "impulse before confirmation");
        expect(turn.replace("limits 120", "limits 93"), TIME_LIMIT, 93);
        expect(turn.replace("limits 120", "limits 94"), SUCCESS, 94);
        expect(turn.replace("control 88", "control 61"), INPUT_END, 93);
        invalid(turn.replace("boost 5", "boost 2"));
        invalid(turn.replace("confirm 4", "confirm 2"));
        recordedPush(turn, path.get(7));
    }

    private static void recordedPush(String turn, Frame clean) {
        var p = clean.position();
        var v = clean.velocity().add(new Vec(.012, 0, 0));
        String event = "\npush 7 " + p.x() + " " + p.y() + " " + p.z() + " " + v.x() + " " + v.y() + " " + v.z();
        var input = Scenario.parse(turn + event + "\ncancel 8");
        var pushed = expect(turn + event + "\ncancel 8", CANCELLED, 8).get(7);
        check(pushed.position().equals(p) && pushed.velocity().equals(v)
                && pushed.boostLeft() == clean.boostLeft() && pushed.requested() == clean.requested(),
                "recorded push must preserve displacement and rocket state");
        check(new Plan(input, List.of()).script().contains(event), "missing push in replay script");
        invalid(turn + event + event);
        invalid(turn + event.replace("push 7", "push 2"));
        invalid(turn + event.replace("push 7", "push 121"));
        invalid(turn + "\npush 7 " + p.x() + " " + p.y() + " " + p.z() + " 1 2 3");
    }

    private static void landing(String slab) {
        var path = expect(slab, SUCCESS, 24);
        report("slab.y", 0.5, path.get(1).position().y());
        report("first contact.z", 0.5 + 0.1 * 0.17087400164604186 / 0.12348000240325928,
                path.get(1).contact().z());
        report("contact and slide.z", 0.6708740016460418, path.get(1).position().z());
        report("first upright.vz", 0.09337681743685529, path.get(4).velocity().z());
        check(path.get(4).stable() == 0 && path.get(5).stable() == 1, "pose transition");
        var delayed = expect(slab.replace("1 0.6 0", "1 1.2 0") + "\ntransition 4", SUCCESS, 26);
        check(delayed.get(6).stable() == 0 && delayed.get(7).stable() == 1, "delayed ground flag");
        expect(slab + "\ntransition 4", SLID_OUT, 7);
        expect(slab.replace("SLAB:pad", "SLAB:other"), WRONG_SURFACE, 1);
        expect(slab.replace("pad 0.5 0.5", "pad 0.5 0"), WRONG_HEIGHT, 1);
        expect(slab.replace("0.2 0.15", "0.17 0.15"), FAST_HORIZONTAL, 1);
        expect(slab.replace("0.2 0.15", "0.2 0.12"), FAST_DESCENT, 1);
        // The tick ends inside this disk, but the first contact is still outside.
        expect(slab.replace("1 0.6 0", "0.7 0.04 0"), MISSED_TARGET, 1);
        expect(slab.replace("1 0.6 0", "0.6 0.05 0"), SLID_OUT, 1);
        expect(slab.replace("1 0.6 0", "1 0.4 0"), SLID_OUT, 7);
        expect(slab + "\nfill 0 SOLID 0 2 1", BLOCKED, 4);
        expect(slab + "\nfill 23 UNKNOWN 0 0 1", UNKNOWN, 23);
        expect(slab + "\nfill 24 DANGER 0 0 1", DANGER, 24);
        var rotated = slab.replace("0 0 0 0 0 2", "-3 0 0 -1 0 0")
                .replace("0.5 0.6 0.5 0 -0.12 0.16", "-0.5 0.6 0.5 -0.16 -0.12 0")
                .replace("pad 0.5 0.5 1", "pad -1 0.5 0.5").replace("control 40 0", "control 40 90");
        var other = expect(rotated, SUCCESS, 24);
        PhysicsChecks.near("rotated landing", -path.getLast().position().z(), other.getLast().position().x());
    }

    private static void slowFalling() {
        String input = """
                flight 1
                known -10 0 -10 10 25 20
                start GLIDE 0 12 0 0 0 0 0 0
                gear 100 0 0
                target pad 0 1 10 1 0
                limits 80 0 0.35 0.2
                control 4 0 0
                """;
        var path = expect(input + "slow_falling 2\nslow_update 4 10", INPUT_END, 4);
        check(path.get(1).slowFallingTicks() == 1 && path.get(2).slowFallingTicks() == 0
                && path.get(4).slowFallingTicks() == 9, "slow falling clock");
        PhysicsChecks.near("last slow tick", -.00225 * .98f, path.get(2).velocity().y());
        PhysicsChecks.near("expiry", -.018 * .98f, path.get(3).velocity().y());
        var early = expect(input + "slow_falling 100\nslow_update 3 0", INPUT_END, 4);
        check(early.get(3).equals(path.get(3)), "early effect removal");
        var infinite = expect(input + "slow_falling 2147483647", INPUT_END, 4);
        check(infinite.getLast().slowFallingTicks() == Integer.MAX_VALUE, "infinite effect expired");
        for (String bad : List.of("slow_falling -1", "slow_falling 1\nslow_falling 2",
                "slow_update 0 1", "slow_update 1 -1", "slow_update 1 5\nslow_update 1 8", "slow_update 5 0"))
            invalid(input + bad);
    }

    public static void main(String... args) throws IOException {
        PhysicsChecks.main();
        TerrainChecks.main();
        flight(example("turn"));
        slowFalling();
        String slab = example("slab");
        landing(slab);
        var gap = expect(example("lost-support"), NO_SUPPORT, 12);
        check(gap.get(11).version() == 0 && gap.get(12).version() == 12, "snapshot version");
        String unknown = example("unknown");
        var blocked = expect(unknown, UNKNOWN, 1);
        report("unknown boundary.z", 1.7, blocked.getLast().position().z());
        expect(unknown.replace("UNKNOWN", "SOLID"), BLOCKED, 1);
        expect(unknown.replace("UNKNOWN", "DANGER"), DANGER, 1);
        expect(unknown + "\nfill 1 AIR 0 2 2\ncancel 2", CANCELLED, 2);
        var active = expect(unknown.replace("gear 100 0 0", "gear 100 0 1")
                + "\nfill 1 AIR 0 2 2\ncancel 2", CANCELLED, 2);
        check(active.get(1).thrust() && active.get(1).boostLeft() == 0, "initial thrust");
        invalid(slab.replace("flight 1", "flight 9"));
        invalid(slab.replace("0.16", "NaN"));
        invalid(slab.replace("40 0 0", "0 0 0"));
        invalid(slab + "\nlimits 40 0 1 1");
        invalid(slab + "\nfill 1 SOLID 100 0 0");
        invalid(slab + "\ncontrol 1 0 95");
        invalid(slab + "\ncontrol 1 0 0 IGNITE IGNITE");
        invalid(slab + "\nunknown");
        System.out.println("Replay checks passed");
        PlannerChecks.main();
        KineticChecks.check();
        EntryFlightChecks.check();
        EntryStudyChecks.check();
        ReachabilityChecks.main();
        LaunchChecks.main();
        FlightPolicyChecks.main();
        CruiseChecks.main();
        PushRecoveryChecks.check();
        NextIgnitionChecks.check();
        DiversionCostChecks.check();
        MazeContinuationChecks.check();
        EnduranceChecks.main();
    }
}
