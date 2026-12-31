package elytraverse.core;

import static elytraverse.core.Guidance.dist;
import static elytraverse.core.Guidance.dot;
import static elytraverse.core.Scenario.*;
import static java.lang.Math.*;

import java.util.Arrays;

/** A single flight's recent ignition approaches. Only executed moves enter the history. */
final class FlightLoops {
    private static final int APPROACH = 16, MAX_AGE = 240;
    private final Vec[] trail = new Vec[APPROACH];
    private final Burn[] burns = new Burn[4];
    private int tick, next;

    private static final class Burn {
        final int tick;
        final Vec position, velocity, approach, aim, sight;
        boolean left;

        Burn(Replay.Frame frame, Vec approach, Vec aim, Physics.Look look) {
            tick = frame.tick();
            position = frame.position();
            velocity = frame.velocity();
            this.approach = approach;
            this.aim = aim;
            sight = Physics.prepare(look).sight();
        }
    }

    void observe(Replay.Frame before, Replay.Frame after, Vec aim) {
        if (before.tick() != tick || after.tick() != before.tick() + 1) {
            Arrays.fill(trail, null);
            Arrays.fill(burns, null);
        }
        tick = after.tick();
        for (var burn : burns)
            if (burn != null && !burn.left && dist(burn.position, after.position()) >= 16) burn.left = true;
        // The request moves the player. Match the next attempt against the
        // pre-move position and the look actually issued on that move.
        int slot = before.tick() % APPROACH;
        if (before.mode() == Mode.GLIDE && after.requested() > before.requested() && trail[slot] != null) {
            burns[next] = new Burn(before, trail[slot], aim, after.look());
            next = (next + 1) % burns.length;
        }
        trail[slot] = before.position();
    }

    // Two recent ignitions stayed over the pad without gaining a block of descent.
    boolean stalledAbove(Replay.Frame frame, Target target) {
        var p = frame.position();
        if (frame.tick() != tick || p.y() <= target.center().y() + 2 || target.distance(p) > 6) return false;
        for (int i = 1; i <= 2; i++) {
            var burn = burns[(next + burns.length - i) % burns.length];
            if (burn == null || burn.left || tick - burn.tick > MAX_AGE
                    || target.distance(burn.position) > 6 || burn.position.y() - p.y() >= 1) return false;
        }
        return true;
    }

    private static boolean similar(Vec a, Vec b) {
        double u = dot(a, a), v = dot(b, b);
        return min(u, v) >= .01 && max(u, v) <= 2.25 * min(u, v) && dot(a, b) >= .9 * sqrt(u * v);
    }

    // A return past a junction may be deliberate. Require the same incoming
    // track, momentum, guide and intended impulse before trying another way.
    boolean repeated(Replay.Frame frame, Vec goal, Vec aim, Control command) {
        if (frame.tick() != tick || frame.mode() != Mode.GLIDE || frame.boostLeft() > 0
                || frame.pending() || frame.awaitingThrust() || command == null
                || !command.actions().contains(Action.IGNITE) || dist(frame.position(), goal) < 32) return false;
        for (var burn : burns) {
            if (burn == null || !burn.left || tick - burn.tick < 40 || tick - burn.tick > MAX_AGE) continue;
            var p = frame.position();
            if (abs(p.y() - burn.position.y()) > 2 || dist(p, burn.position) > 4
                    || dist(trail[tick % APPROACH], burn.approach) > 6 || !similar(frame.velocity(), burn.velocity))
                continue;
            if ((aim == null) != (burn.aim == null) || aim != null && dist(aim, burn.aim) > 6) continue;
            if (dot(burn.sight, Physics.prepare(command.look()).sight()) >= .94) return true;
        }
        return false;
    }
}
