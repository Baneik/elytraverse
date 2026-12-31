package elytraverse.core;

import elytraverse.core.Physics.Look;
import elytraverse.core.Scenario.*;
import elytraverse.core.Terrain.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import static elytraverse.core.Scenario.Action.*;
import static elytraverse.core.Scenario.Mode.*;

/** Execute a fixed control stream. A run owns its terrain and all mutable state. */
public final class Replay {
    public enum Result {
        RUNNING, SUCCESS, INPUT_END, TIME_LIMIT, CANCELLED,
        JUMP_REQUIRES_GROUND, DEPLOY_REQUIRES_AIR, IGNITE_REQUIRES_GLIDE,
        UNUSABLE_WINGS, NO_ROCKETS, ROCKET_LIMIT, ROCKET_BUSY,
        BLOCKED, UNKNOWN, DANGER, NO_SUPPORT,
        FAST_HORIZONTAL, FAST_DESCENT, WRONG_HEIGHT, WRONG_SURFACE, MISSED_TARGET, SLID_OUT, LIFTED
    }

    public record Frame(int tick, int version, Mode mode, Vec position, Vec velocity, Look look,
                        int requested, int available, boolean pending, boolean awaitingThrust,
                        int boostLeft, boolean thrust, int contactTick, Vec contact, Vec impact,
                        int stable, Cell cell, Result result, int slowFallingTicks) {
        Physics.Step glide(Vec v, Look aim, boolean powered) {
            return Physics.glide(v, aim, powered, slowFallingTicks > 0);
        }

        Start glideStart() {
            return new Start(Mode.GLIDE, position, velocity, look, Physics.DEFAULT_JUMP_POWER, slowFallingTicks);
        }

        public static final String HEADER = "tick,version,mode,x,y,z,vx,vy,vz,yaw,pitch,requested,available,"
                + "pending,awaitingThrust,boostLeft,thrust,contactTick,touchX,touchY,touchZ,"
                + "impactVx,impactVy,impactVz,stable,"
                + "cellX,cellY,cellZ,result";

        public String csv() {
            return tick + "," + version + "," + mode + "," + triple(position) + "," + triple(velocity)
                    + "," + look.yaw() + "," + look.pitch() + "," + requested + "," + available
                    + "," + pending + "," + awaitingThrust + "," + boostLeft + "," + thrust
                    + "," + contactTick + "," + triple(contact) + "," + triple(impact) + "," + stable + ","
                    + (cell == null ? ",," : cell.x() + "," + cell.y() + "," + cell.z()) + "," + result;
        }

        private static String triple(Vec v) {
            return v == null ? ",," : v.x() + "," + v.y() + "," + v.z();
        }
    }

    private final Scenario input;
    private final Terrain terrain;
    private final boolean prepared;
    private int tick, slowFallingTicks;
    private Mode mode;
    private Vec position, velocity;
    private Look look;
    private Physics.Attitude attitude;
    private int requested, boostLeft;
    private boolean pending, awaitingThrust, thrust;
    private int contactTick = -1, stable;
    private boolean glideLanding;
    private Vec contact, impact;
    private Cell cell;

    Replay(Scenario input) {
        this(input, false);
    }

    Replay(Scenario input, boolean indexed) {
        this(input, new Terrain(input.known(), indexed), false);
    }

    // Continuations are evaluated on the already populated static snapshot.
    Replay(Scenario input, Terrain snapshot) {
        this(input, snapshot, true);
    }

    private Replay(Scenario input, Terrain snapshot, boolean prepared) {
        this.input = input;
        terrain = snapshot;
        this.prepared = prepared;
        slowFallingTicks = input.start().slowFallingTicks();
        mode = input.start().mode();
        position = input.start().position();
        velocity = input.start().velocity();
        look = input.start().look();
        boostLeft = input.gear().boostTicks();
    }

    // Only the current motion and resource state continue into another tick.
    // A static world can be shared without copying its blocks into each branch.
    private Replay(Replay source, Terrain view) {
        input = source.input;
        prepared = source.prepared;
        terrain = view;
        tick = source.tick;
        slowFallingTicks = source.slowFallingTicks;
        mode = source.mode;
        position = source.position;
        velocity = source.velocity;
        look = source.look;
        requested = source.requested;
        pending = source.pending;
        awaitingThrust = source.awaitingThrust;
        boostLeft = source.boostLeft;
        contactTick = source.contactTick;
        stable = source.stable;
        glideLanding = source.glideLanding;
    }

    void slowFalling(int remaining) {
        if (remaining < 0) throw new IllegalArgumentException("negative slow falling duration");
        slowFallingTicks = remaining;
    }

    Replay fork() {
        return fork(terrain);
    }

    Replay fork(Terrain view) {
        if (!input.edits().isEmpty() && (input.edits().size() > 1 || !input.edits().containsKey(0))) {
            throw new IllegalStateException("cannot share changing terrain");
        }
        return new Replay(this, view);
    }

    Terrain snapshot() { return terrain; }

    // A server-side impulse can halve the upward velocity before the client
    // sees the rocket. Sweep the whole height interval on the horizontal
    // substep, anchored to the last client position at each tick.
    Result checkLateral(Frame before, Vec move) {
        if (move.horizontal() <= .3) return Result.RUNNING;
        var from = before.position();
        double serverY = from.y() + move.y();
        double otherY = position.y();
        // Until thrust arrives the near-stationary coast is already checked
        // by advance(). Pair the fast motion with heights from the earliest
        // and latest possible impulses, not with a stationary player's feet.
        if (before.awaitingThrust() && before.velocity().horizontal() <= .3) {
            var recent = Physics.impulse(before.velocity(), Physics.prepare(before.look()));
            otherY = from.y() + Physics.glide(recent, attitude, false, before.slowFallingTicks() > 0).move().y();
        }
        double low = Math.min(serverY, otherY);
        double height = Terrain.GLIDING + Math.abs(otherY - serverY);
        Hit hit = terrain.motion(from.withY(low), move.withY(0), height, null);
        return hit.kind() == Kind.CLEAR ? Result.RUNNING : violation(hit);
    }

    Replay coast() {
        if (mode != Mode.GLIDE || pending || awaitingThrust || boostLeft < 1) throw new IllegalStateException();
        Replay coast = fork();
        coast.boostLeft = 0;
        return coast;
    }

    // Preserve the original replay until the corrected continuation has
    // passed every branch. A normal fork clears the last tick's impulse flag.
    Replay reanchor(Vec observed, Vec motion) {
        var next = fork();
        next.thrust = thrust;
        return next.applyPush(observed, motion) ? next : null;
    }

    // A recorded impulse changes momentum after this tick's displacement.
    // Apply it in place so an offline replay retains its future world edits.
    boolean applyPush(Vec observed, Vec motion) {
        if (mode != GLIDE || !thrust || pending || awaitingThrust || requested != 1
                || Guidance.dist(observed, position) > Guidance.EPS) return false;
        var delta = Guidance.diff(motion, velocity);
        if (Math.abs(delta.y()) > 1e-6 || delta.horizontal() <= Guidance.NOISE || delta.horizontal() > .025
                || terrain.sweep(observed, Vec.ZERO, Terrain.GLIDING, null).kind() != Kind.CLEAR) return false;
        position = observed;
        velocity = motion;
        return true;
    }

    Replay possibleImpulse() {
        if (mode != Mode.GLIDE || !thrust || boostLeft != 0) throw new IllegalStateException();
        var next = fork();
        next.thrust = true;
        next.boostLeft = 1;
        return next;
    }

    long queries() {
        return terrain.queries();
    }

    long emptySweeps() {
        return terrain.emptySweeps();
    }

    Frame initial() {
        return frame(inspect());
    }

    boolean landed() {
        return mode == LANDING;
    }

    public static Frame run(Scenario input, Consumer<Frame> output) {
        return new Replay(input).execute(output);
    }

    Frame execute(Consumer<Frame> output) {
        Frame frame = initial();
        output.accept(frame);
        if (frame.result() != Result.RUNNING) return frame;
        var controls = input.controls().iterator();
        while (controls.hasNext()) {
            Control control = controls.next();
            for (int offset = 0; offset < control.ticks(); offset++) {
                Result result = step(control.look(), offset == 0 ? control.actions() : Set.of());
                if (result == Result.RUNNING && offset == control.ticks() - 1 && !controls.hasNext()) {
                    result = Result.INPUT_END;
                }
                frame = frame(result);
                output.accept(frame);
                if (result != Result.RUNNING) return frame;
            }
        }
        throw new IllegalArgumentException("empty control sequence");
    }

    Frame frame(Result result) {
        return new Frame(tick, terrain.version(), mode, position, velocity, look, requested,
                input.gear().rockets() - requested, pending, awaitingThrust, boostLeft, thrust,
                contactTick, contact, impact, stable, cell, result, slowFallingTicks);
    }

    private double height() {
        return mode == GLIDE || (glideLanding && tick - contactTick <= input.glideTicks())
                ? Terrain.GLIDING : Terrain.STANDING;
    }

    private Result inspect() {
        List<Edit> edits = input.edits().get(tick);
        if (edits != null && !prepared) {
            for (Edit edit : edits) terrain.fill(tick, edit.box(), edit.block());
        }
        if (input.cancellations().contains(tick)) return Result.CANCELLED;
        if (tick != 0 && edits == null) return Result.RUNNING;
        String support = switch (mode) {
            case GROUND -> "";
            case LANDING -> input.target().surface();
            default -> null;
        };
        Hit hit = terrain.sweep(position, Vec.ZERO, height(), support);
        if (hit.kind() != Kind.CLEAR) return violation(hit);
        if (mode == GLIDE && input.gear().durability() < 2) return Result.UNUSABLE_WINGS;
        return Result.RUNNING;
    }

    Result step(Look nextLook, Set<Action> actions) {
        return step(nextLook, actions, input.confirmations().contains(tick + 1),
                input.burns().getOrDefault(tick + 1, 0));
    }

    Result step(Look nextLook, Set<Action> actions, boolean confirm, int burn) {
        tick++;
        if (!input.slowFallingUpdates().isEmpty()) {
            var update = input.slowFallingUpdates().get(tick);
            if (update != null) slowFalling(update);
        }
        Result result = advance(nextLook, actions, confirm, burn);
        if (slowFallingTicks > 0 && slowFallingTicks != Integer.MAX_VALUE) slowFallingTicks--;
        var push = input.push();
        if (push != null && push.tick() == tick && result == Result.RUNNING
                && !applyPush(push.position(), push.velocity()))
            throw new IllegalArgumentException("invalid recorded push at tick " + tick);
        return result == Result.RUNNING && tick >= input.limits().ticks() ? Result.TIME_LIMIT : result;
    }

    private Result advance(Look nextLook, Set<Action> actions, boolean confirm, int burn) {
        cell = null;
        contact = null;
        impact = null;
        thrust = false;
        Result check = inspect();
        if (check != Result.RUNNING) return check;
        // Every tick in a control segment shares the same immutable Look instance.
        if (look != nextLook) attitude = null;
        look = nextLook;
        boolean jump = actions.contains(JUMP);
        if (jump && mode != GROUND) return Result.JUMP_REQUIRES_GROUND;
        if (actions.contains(DEPLOY)) {
            if (mode != AIR) return Result.DEPLOY_REQUIRES_AIR;
            if (input.gear().durability() < 2) return Result.UNUSABLE_WINGS;
            mode = GLIDE;
        }
        if (actions.contains(IGNITE)) {
            if (mode != GLIDE) return Result.IGNITE_REQUIRES_GLIDE;
            if (pending || awaitingThrust || boostLeft != 0) return Result.ROCKET_BUSY;
            if (requested >= input.gear().rockets()) return Result.NO_ROCKETS;
            if (requested >= input.limits().rockets()) return Result.ROCKET_LIMIT;
            requested++;
            pending = awaitingThrust = true;
        }
        if (confirm) {
            if (!pending) throw new IllegalArgumentException("unmatched confirmation at tick " + tick);
            pending = false;
        }
        if (burn > 0) {
            if (!awaitingThrust) throw new IllegalArgumentException("unmatched boost at tick " + tick);
            awaitingThrust = false;
            if (mode == GLIDE) boostLeft = burn;
        }
        boolean slowFalling = slowFallingTicks > 0;
        if (mode == LANDING) return slide(slowFalling);
        if (mode == GLIDE && attitude == null) attitude = Physics.prepare(look);
        var step = mode == GLIDE ? Physics.glide(velocity, attitude, boostLeft > 0, slowFalling)
                : Physics.travel(velocity, mode == GROUND, jump, input.start().jumpPower(), slowFalling);
        if (mode == GROUND && !jump) return horizontal(step.move(), step.velocity(), "");
        if (jump) mode = AIR;
        Hit hit = terrain.motion(position, step.move(), height(), null);
        position = position.add(step.move().scale(hit.fraction()));
        if (hit.kind() == Kind.TOUCH) return touch(hit, step);
        if (hit.kind() != Kind.CLEAR) {
            velocity = step.move();
            return violation(hit);
        }
        velocity = step.velocity();
        if (boostLeft > 0) {
            boostLeft--;
            thrust = true;
        }
        return Result.RUNNING;
    }

    private Result touch(Hit hit, Physics.Step step) {
        cell = hit.cell();
        contactTick = tick;
        glideLanding = mode == GLIDE;
        mode = LANDING;
        boostLeft = 0;
        position = position.withY(hit.top());
        contact = position;
        impact = step.move();
        velocity = impact;
        if (impact.horizontal() > input.limits().horizontal()) return Result.FAST_HORIZONTAL;
        if (-impact.y() > input.limits().descent()) return Result.FAST_DESCENT;
        Target target = terrain.resolve(input.target());
        if (target.drop() != 0) return Result.WRONG_SURFACE;
        if (Math.abs(position.y() - target.center().y()) > target.tolerance()) return Result.WRONG_HEIGHT;
        if (target.outside(position)) return Result.MISSED_TARGET;
        // A touchdown clips only Y. Validate the rest of the same tick on the surface.
        Vec rest = impact.withY(0).scale(1 - hit.fraction());
        Vec next = (glideLanding ? impact : step.velocity()).withY(0);
        velocity = impact.withY(0);
        return horizontal(rest, next, target.surface());
    }

    private Result slide(boolean slowFalling) {
        int age = tick - contactTick;
        var step = glideLanding ? Physics.slide(velocity, look, age, input.glideTicks(), slowFalling)
                : Physics.travel(velocity, true, false);
        velocity = step.move();
        if (velocity.y() > 0) return Result.LIFTED;
        velocity = velocity.withY(0);
        Result result = horizontal(velocity, step.velocity().withY(0), input.target().surface());
        if (result != Result.RUNNING) return result;
        boolean upright = !glideLanding || age - input.glideTicks() > 1;
        stable = upright && velocity.horizontal() < 0.1 ? stable + 1 : 0;
        return stable == 20 ? Result.SUCCESS : Result.RUNNING;
    }

    private Result horizontal(Vec move, Vec next, String surface) {
        Hit hit = terrain.motion(position, move, height(), surface);
        position = position.add(move.scale(hit.fraction()));
        // The target disk is convex. Checking up to the first hit also orders failures.
        if (mode == LANDING && input.target().outside(position)) return Result.SLID_OUT;
        if (hit.kind() != Kind.CLEAR) {
            if (hit.kind() == Kind.UNSUPPORTED && impact != null && hit.fraction() == 0) {
                return Result.WRONG_SURFACE;
            }
            return violation(hit);
        }
        velocity = next;
        return Result.RUNNING;
    }

    private Result violation(Hit hit) {
        cell = hit.cell();
        return switch (hit.kind()) {
            case BLOCKED -> Result.BLOCKED;
            case DANGER -> Result.DANGER;
            case UNKNOWN -> Result.UNKNOWN;
            case UNSUPPORTED -> Result.NO_SUPPORT;
            default -> throw new IllegalStateException("unexpected " + hit);
        };
    }

    public static void main(String... args) {
        if (args.length != 1) {
            System.err.println("usage: elytraverse.core.Replay FILE.flight");
            System.exit(2);
        }
        try {
            var input = Scenario.parse(Files.readString(Path.of(args[0])));
            System.out.println(Frame.HEADER);
            Frame end = run(input, frame -> System.out.println(frame.csv()));
            if (end.result() != Result.SUCCESS) System.exit(1);
        } catch (IOException | IllegalArgumentException e) {
            System.err.println("INVALID_INPUT " + e.getMessage());
            System.exit(2);
        }
    }
}
