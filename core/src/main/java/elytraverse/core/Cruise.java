package elytraverse.core;

import static elytraverse.core.Corridor.Tracking.*;
import static elytraverse.core.GlidePath.*;
import static elytraverse.core.Scenario.*;
import static elytraverse.core.Scenario.Action.*;

import static java.lang.Math.*;

import java.util.*;

/** Receding horizon guidance. Only the first checked action survives a decision. */
public final class Cruise {
    private Scenario task;
    private final Terrain map;
    private final String levels;
    private final Integer cycleFloor;
    private final Endurance endurance;
    private final double startDistance;
    private Next current;
    private Replay.Frame frame;
    private int ignitionHoldUntil;
    private int slowCoast;
    private String boostProbe;
    private int lateTicks;
    private boolean recovering;
    private static final int MAX_ONSET_DELAY = 10;
    private Relief ridge = Relief.CLEAR;
    private double ceiling = Double.POSITIVE_INFINITY;
    private Launch.Exit exit;
    private boolean lowPass, lowDeparture, mazeLaunched;
    private Corridor corridor;
    private MazeRoute maze;
    private EntryFlight entry;
    private boolean triedEntry;
    private boolean mazeFrontier;
    private Exploration exploration;
    private List<Passage> hints = List.of();
    private int nextHint;
    private boolean triedSuggestion;
    private boolean triedVisibleExit, canTryVisibleHint;
    private int visibleLimit;
    private Estimate visibleEstimate;
    private Corridor suggestedLeg;
    private boolean extending, ascending, lateral;
    private boolean layered, passageRetried;
    private int passageDeadline, lastAdvance;
    private double bestRemaining = Double.POSITIVE_INFINITY;
    private int nextExtension;
    private Estimate trialEstimate;
    private boolean trial, smooth, correcting;
    private boolean anticipate, release;
    private static final double POWER_LEAD = 2;
    private static final double GLIDE_LEAD = 3;
    private static final double TURN_COST = 12;
    private static final double STEER = 20;
    private static final int TRIAL_TICKS = 330;
    private static final int TRIAL_LIMIT = 90_000;
    private static final int VISIBLE_LIMIT = 18_000;
    private static final int MAZE_LIMIT = 48_000;
    private static final int ENTRY_LIMIT = 70_000;
    private static final int EXTENSION_INTERVAL = 12;
    private static final int FORECAST_LIMIT = 24_000;
    private int forecastWork, checkedBurn = -1, nextForecast;
    private FlightLoops loops;
    private int retryAfter;
    private int settleUntil;
    private int nextBrake;
    private int coastPitchReversals;
    private boolean predicting, contactAhead, brakeEarly, seekAlternate;

    // During a static trial consecutive forecasts overlap. Each replay state
    // can have one nominal and one alternative impulse for the same command.
    // Keep only that transition, dropping it on a different command.
    private static final class Next {
        final Replay world;
        final Replay.Frame frame;
        final Vec lead;
        Vec pushedLead;
        Control command;
        Next usual, branch;

        Next(Replay world, Replay.Frame frame, Vec lead) {
            this.world = world;
            this.frame = frame;
            this.lead = lead;
        }
    }

    private int reused;
    private Next nominal, alternative;
    private int steps;
    private int refusalLimit;
    private double checkedProgress;
    private BurnGuide burnGuide;
    private Replay.Frame fault;
    private boolean seen, deferred, extended, turnRoom, wideTurn;
    private Proximity proximity;
    private Vec lastExtension;
    private List<Control> arrival = List.of();
    private int arrivalTick;
    private int nextApproach, nextCurve;
    private static final int BURN_SPREAD = 11;
    private static final int HORIZON = 18;
    private static final int FINAL_BUDGET = 1600;
    private static final double LEVEL_SINK = .14;
    private static final double DESCENT_RESERVE = 10;
    static final double CEILING_MARGIN = 14;
    private static final double CRUISE_DISTANCE = 45;
    private static final double BOOST_DEFICIT = 22;
    private static final double BOOST_SPEED = .9;
    private static final int SEARCH_LIMIT = 1800;
    private static final int CLEARANCE_LIMIT = SEARCH_LIMIT / 10;
    private static final int CLEARANCE_TICKS = 8;
    private static final double MARGIN = .25;
    private static final double MANEUVER_PITCH = 55;
    private static final int PITCH_TRIALS = 4;
    private static final int GLIDE_PITCH_TRIALS = 6;
    private static final int RECOVERY_PITCH_TRIALS = 3;
    private static final double APPROACH_RADIUS = 12;
    private static final double ARC_STEER = toRadians(42);

    // In eighth-turns. Try level flight before a vertical maneuver, and full
    // reversal before the two oblique retreats can consume the remaining budget.
    private static final int[] CLIMB_TURNS = {0, 1, -1, 2, -2, 3, -3, 4};
    private static final int[] LEVEL_TURNS = {1, -1, 2, -2, 4, 3, -3};
    private static final int LEVEL = CLIMB_TURNS.length + 1;
    private static final int VERTICAL = LEVEL + 1;
    private static final int BRAKE = VERTICAL + 1;
    private static final int GLIDE_BRAKE = BRAKE + 1 + LEVEL_TURNS.length;
    private static final int DIRECTIONS = GLIDE_BRAKE + 1;
    private static final int REFINE = -1;
    private static final int RECOVER = -2;
    private static final int ENDURANCE = -3;
    private static final int HOLD = -4;
    private static final int EXIT = -5;
    private static final int POWERED_ARC = -6;
    // Four short deviations relative to the moving corridor bearing.
    private static final int ADJUST = -7;
    private static final int ADJUSTMENTS = 4;
    private static final int VERTICAL_LEAD = 4;
    static final double BRAKING_TICKS = 4.1;

    /** A failing check or the first rejected branch, never a claim about all possible paths. */
    public record Evidence(String cause, int tick, Terrain.Cell cell, int attempts) {}

    public record Decision(
            String status,
            Control command,
            List<Replay.Frame> preview,
            int work,
            boolean targetKnown,
            boolean ignitionDeferred,
            Evidence evidence) {}

    public Cruise(Scenario task, Terrain terrain, int level) {
        this(task, terrain, Integer.toString(level), 1, null);
    }

    /** One digit per authorized ignition, in consumption order. */
    public Cruise(Scenario task, Terrain terrain, String levels) {
        this(task, terrain, levels, null);
    }

    public Cruise(Scenario task, Terrain terrain, String levels, Integer floor) {
        this(task, terrain, levels, min(task.gear().rockets(), task.limits().rockets()), floor);
    }

    private Cruise(Scenario task, Terrain terrain, String levels, int count, Integer floor) {
        task.requireStaticTask();
        if (levels.length() != count) throw new IllegalArgumentException("rocket count");
        for (int i = 0; i < count; i++)
            if (levels.charAt(i) < '1' || levels.charAt(i) > '3')
                throw new IllegalArgumentException("rocket level");
        // A zero-stock ground preview still checks the usual unpowered horizon.
        this.levels = levels.isEmpty() ? "1" : levels;
        this.task = task;
        cycleFloor = floor;
        endurance = floor == null ? null : new Endurance(task, floor);
        startDistance = task.target().distance(task.start().position());
        map = terrain;
        var world = new Replay(task, map);
        frame = world.initial();
        current = new Next(world, frame, null);
    }

    // Continue from the observed, unpowered state. Neither replay caches nor
    // progress along the guide may leak back from a hypothetical future.
    private Cruise(Cruise source, Terrain view) {
        task = source.task;
        levels = source.levels;
        map = view;
        cycleFloor = null;
        endurance = null;
        startDistance = source.startDistance;
        frame = source.frame;
        recovering = source.recovering;
        ignitionHoldUntil = source.ignitionHoldUntil;
        settleUntil = source.settleUntil;
        current = new Next(source.current.world.fork(view), frame, null);
        if (source.corridor != null) corridor = source.corridor.copy();
        if (source.maze != null) maze = source.maze.copy();
        mazeFrontier = source.mazeFrontier;
        extending = source.extending && !source.exploring();
        lateral = source.lateral;
        nextExtension = source.nextExtension;
        lastExtension = source.lastExtension;
        nextApproach = source.nextApproach;
        nextCurve = source.nextCurve;
        ridge = source.ridge;
        ceiling = source.ceiling;
        smooth = source.smooth;
        anticipate = source.anticipate;
        correcting = source.correcting;
        ascending = source.ascending;
        lowDeparture = source.lowDeparture;
        layered = source.layered;
        brakeEarly = source.brakeEarly;
        predicting = true;
    }

    public Endurance.Phase phase() {
        return endurance == null ? null : endurance.phase();
    }

    // Before ignition requested is the next index. After the request, both
    // possible onset ticks belong to the previous index, even on a fork.
    private int minimumBurn(int index) {
        int level = levels.charAt(levels.length() == 1 ? 0 : index) - '0';
        return 10 * (level + 1);
    }

    public Target target() {
        return task.target();
    }

    public Replay.Frame frame() {
        return frame;
    }

    // Effect packets can arrive before or after the predicted expiry. Retain the
    // motion and rocket clock, but never reuse a landing or a forecast across it.
    public boolean updateSlowFalling(int remaining) {
        if (frame.slowFallingTicks() == remaining) return true;
        if (frame.mode() != Mode.GLIDE && frame.mode() != Mode.AIR
                || entry != null || phase() == Endurance.Phase.CYCLE || recovering) return false;
        current.world.slowFalling(remaining);
        frame = current.world.frame(frame.result());
        var next = new Next(current.world, frame, current.lead);
        next.pushedLead = current.pushedLead;
        current = next;
        nominal = alternative = null;
        arrival = List.of();
        burnGuide = null;
        nextCurve = nextApproach = nextForecast = 0;
        return true;
    }

    public int ignitionHoldUntil() {
        return ignitionHoldUntil;
    }

    public int lateTicks() {
        return lateTicks;
    }

    public Double ridgeY() {
        return Double.isFinite(ridge.height()) ? ridge.height() : null;
    }

    public Double ceilingY() {
        return Double.isFinite(ceiling) ? ceiling : null;
    }

    public Double climbY() {
        return Double.isFinite(ridge.climbY()) ? ridge.climbY() : null;
    }

    public Vec via() {
        return ridge.via();
    }

    private boolean following(Vec p, double distance) {
        // Crossing the destination's X/Z projection on another floor
        // must not release the guide before the actual entrance.
        return corridor != null && (distance > 9 || ascending && p.y() < task.target().center().y()
                || entering(p))
                && corridor.active(p);
    }

    private boolean exploring() {
        return exploration != null && exploration.active();
    }

    public String explorationPhase() {
        return exploring() ? exploration.phase() : null;
    }

    public int mazeLeg() {
        return maze == null ? 0 : maze.leg();
    }

    public static final int MAX_PASSAGES = Exploration.MAX_RETURNS;

    /** A directional suggestion only. Never substitute it for a block observation. */
    public record Passage(Vec from, Vec to) {}

    public void suggest(List<Passage> passages) {
        if (frame.tick() != 0 || passages.size() > MAX_PASSAGES)
            throw new IllegalArgumentException("invalid departure hints");
        hints = List.copyOf(passages);
    }

    public List<Passage> suggestions() {
        return hints;
    }

    // Hints are queued for a normal corridor refresh. An asynchronous result
    // never interrupts an escape, a committed return or a visible approach.
    public boolean acceptsPassages() {
        return extending && !recovering && !exploring() && frame.mode() == Mode.GLIDE
                && corridor != null && corridor.frontier() && arrival.isEmpty()
                && task.target().distance(frame.position()) > Corridor.RANGE && remainingRockets(frame) >= 3;
    }

    public void offerPassages(List<Passage> passages) {
        if (!acceptsPassages() || passages.isEmpty() || passages.size() > MAX_PASSAGES)
            throw new IllegalArgumentException("invalid rolling hints");
        hints = List.copyOf(passages);
        nextHint = 0;
    }

    private String passageStatus;

    public String passageStatus() {
        return passageStatus;
    }

    public String boostProbe() {
        return boostProbe;
    }

    public boolean triedSuggestion() {
        return triedSuggestion;
    }

    public boolean triedVisibleExit() {
        return triedVisibleExit;
    }

    public boolean canTryVisibleHint() {
        return canTryVisibleHint;
    }

    public List<Passage> learned() {
        if (frame.result() != Replay.Result.SUCCESS) return List.of();
        return exploration == null ? List.of() : exploration.learned();
    }

    private boolean startReturn(Vec goal, boolean early) {
        // The next branch may still be hidden around a verified bend when
        // the rolling search refreshes. A confirmed wall can still force an
        // early reversal, and normal flight checks run every tick.
        var p = frame.position();
        if (!early && corridor != null && corridor == suggestedLeg && corridor.active(p)
                && !corridor.nearFrontier(p, 18)) return false;
        return exploration.begin(map, frame, goal, remainingRockets(frame), explorationTicks(), early);
    }

    private int explorationTicks() {
        return (int) min(task.limits().ticks(), (task.gear().durability() - 3L) * 20) - frame.tick();
    }

    private boolean entering(Vec p) {
        if (maze != null && !maze.last()) return true;
        return layered && corridor != null && (corridor.approachingEntrance(p)
                || p.y() - task.target().center().y() > 15 && corridor.remaining(p) > 9);
    }

    public Vec corridorAim() {
        return following(frame.position(), task.target().distance(frame.position()))
                ? corridor.aim(frame.position(), frame.velocity()) : null;
    }

    public boolean hasLandingWithin(int ticks) {
        if (entry != null && entry.next() != null && frame.requested() > 0 && !awaitingCoast())
            return entry.ticks() - frame.tick() <= ticks;
        return !arrival.isEmpty() && arrivalTick + arrival.size() - frame.tick() <= ticks;
    }

    // Only for Diversion's private, unpowered pilot on a single snapshot.
    // Once guide() is locked to the landing, consecutive horizons repeat
    // the same commands. Reuse their checked moves, never a live decision.
    Decision proveGlideStep() {
        if (arrival.isEmpty()) return decide(false, true);
        predicting = true;
        try {
            var d = decide(false, true);
            return new Decision(d.status(), d.command(), d.preview(), d.work() - reused,
                    d.targetKnown(), d.ignitionDeferred(), d.evidence());
        } finally {
            reused = 0;
            predicting = false;
        }
    }

    public record Estimate(int ticks, int rockets, String status) {
        public boolean enough() {
            return status.equals("PREFIX");
        }
    }

    // Resource estimate only: integrate the bearing and altitude commands over
    // unobstructed space at the shortest burn. Never use this map for clearance.
    public Estimate estimate() {
        if (frame.tick() != 0) throw new IllegalStateException("estimate before launch");
        if (trialEstimate != null) return trialEstimate;
        if (visibleEstimate != null) return visibleEstimate;
        if (!arrival.isEmpty()) return new Estimate(arrival.size(), 0, "PREFIX");
        var sky = new Terrain(task.known());
        // Only grounded starts need a floor. A synthetic floor below a descending
        // glider would turn the first fraction of a block into a false collision.
        if (task.start().mode() == Mode.GROUND) {
            var start = task.start().position();
            var foot = new Terrain.Cell(
                    (int) floor(start.x()), (int) floor(start.y()) - 1, (int) floor(start.z()));
            double fraction = start.y() - floor(start.y());
            if (fraction == 0) {
                sky.fill(0, new Terrain.Box(foot, foot), new Terrain.Block(Terrain.Shape.SOLID, ""));
            } else {
                var slab = new Terrain.Cell(foot.x(), foot.y() + 1, foot.z());
                sky.fill(0, new Terrain.Box(slab, slab), new Terrain.Block(Terrain.Shape.PARTIAL, "",
                        List.of(new Terrain.Part(0, 0, 0, 1, fraction, 1))));
            }
        }
        var sim = new Replay(task, sky);
        var route = cycleFloor == null ? null : new Endurance(task, cycleFloor);
        // An unobserved destination still needs an open-air estimate. Advance
        // the known bends on a copy or the first waypoint will keep pulling
        // the estimate back long after it should have left the tunnel.
        var estimator = maze == null ? this : new Cruise(this, sky);
        // Charge the outbound leg even when it initially points away from the goal.
        var launch = exit == null ? null : exit.withBurn(minimumBurn(0));
        var f = sim.initial();
        int ignition = -1000;
        while (f.result() == Replay.Result.RUNNING) {
            double distance = task.target().distance(f.position());
            if (estimator.maze != null) {
                estimator.frame = f;
                if (estimator.atMazeExit() || !estimator.advanceMaze()) {
                    estimator.maze = null;
                    estimator.corridor = null;
                    estimator.ceiling = Double.POSITIVE_INFINITY;
                } else estimator.corridor.ahead(f.position(), true);
            }
            if (estimator.maze == null && distance < 1
                    && f.position().y() > task.target().center().y() + 1) {
                int ticks =
                        f.tick()
                                + (int) ceil((f.position().y() - task.target().center().y()) / LEVEL_SINK)
                                + 24;
                return new Estimate(
                        ticks,
                        f.requested(),
                        ticks <= task.limits().ticks() ? "PREFIX" : "ESTIMATE_TIME");
            }
            if (route != null && !route.prepare(f))
                return new Estimate(f.tick(), f.requested(), "ENDURANCE_HEIGHT");
            Control c;
            if (route != null && route.phase() != Endurance.Phase.APPROACH) {
                boolean ignite = route.needsRocket(f) && !mayLeaveOwner(f.velocity().scale(Plan.DELAY));
                if (ignite && !stock(f)) return new Estimate(f.tick(), f.requested(), "ESTIMATE_SPENT");
                c = route.command(f, ignite);
            } else if (launch != null && launch.active(f)) c = launch.command(f);
            else {
                // A fast redirect can defer ignition until the approach.
                // Once the climb falls short, charge for another impulse:
                // the open-air estimate has no landing guide to request it.
                boolean climb = f.mode() == Mode.GLIDE && distance <= APPROACH_RADIUS
                        && f.position().y() < task.target().center().y() && f.velocity().y() <= 0
                        && canIgnite(f);
                c = estimator.guide(f, climb ? Power.BOOST : Power.AUTO, 0, MANEUVER_PITCH, Relief.CLEAR);
            }
            if (c.actions().contains(IGNITE)) ignition = f.tick() + 1;
            int age = f.tick() + 1 - ignition;
            f =
                    sim.frame(
                            sim.step(
                                    c.look(),
                                    c.actions(),
                                    age == Plan.ACK,
                                    age == Plan.DELAY ? minimumBurn(f.requested() - 1) : 0));
        }
        String reason =
                f.result() == Replay.Result.TIME_LIMIT
                        ? "ESTIMATE_TIME"
                        : f.available() == 0 ? "ESTIMATE_SPENT" : "ESTIMATE_ROUTE";
        return new Estimate(f.tick(), f.requested(), reason);
    }

    // The 26.2 projectile tests its launch box before attaching to the hand.
    // It starts with +0.05 Y speed and a small random lateral component
    // (conservatively zero).
    // Losing overlap enables self-collision, but does not imply a hit.
    static boolean mayLeaveOwner(Vec displacement) {
        double side = 1 + .25 / 2 + Terrain.HALF_WIDTH;
        return abs(displacement.x()) >= side
                || abs(displacement.z()) >= side
                || displacement.y() >= 1 + .25 + .05
                || displacement.y() <= -(1 + Terrain.GLIDING);
    }

    private enum Power {
        AUTO,
        BOOST,
        COAST
    }

    private boolean stock(Replay.Frame f) {
        return remainingRockets(f) > 0;
    }

    private int remainingRockets(Replay.Frame f) {
        // Once a forced coast is committed, preserve the actual inventory and
        // request count for the observer, but authorize no further ignition.
        if (recovering) return 0;
        return min(f.available(), task.limits().rockets() - f.requested());
    }

    private boolean hasReserve(Replay.Frame f) {
        // The long-haul approach must work after spending only the climb budget.
        return endurance == null && stock(f);
    }

    private boolean canIgnite(Replay.Frame f) {
        return !f.awaitingThrust()
                && f.boostLeft() == 0
                && f.tick() + 1 >= ignitionHoldUntil
                && hasReserve(f);
    }

    static double glideHeight(Vec goal, double distance) {
        return goal.y() + min(64, 14 + .13 * distance);
    }

    // Early braking can cost a rocket even if a later bypass becomes visible.
    // Price the climb and remaining glide at roughly one block per thrust tick,
    // keeping one rocket in reserve. This only gates discretionary preparation.
    private double earlyLift(Replay.Frame f, Relief profile, double projected, double distance) {
        double rise = profile.climbY() - projected;
        if (rise <= 0 || distance <= CRUISE_DISTANCE || !hasReserve(f)) return 0;
        int remaining = remainingRockets(f);
        double cost = profile.height() - projected + Relief.SINK * distance;
        return (remaining - 1) * minimumBurn(f.requested()) >= cost ? rise : 0;
    }

    private static double bend(double heading, double aim) {
        return heading + clamp(IEEEremainder(aim - heading, 2 * PI), -ARC_STEER, ARC_STEER);
    }

    private Physics.Look poweredArc(Replay.Frame f, Vec delta) {
        var v = f.velocity();
        double turn = delta.x() * v.z() - delta.z() * v.x();
        if (Double.isFinite(ceiling)) {
            // Aiming at the projected stopping point can swap sides when it
            // crosses the pad. Use the braking distance to size a lateral
            // offset instead, so the turn starts before an early burnout.
            double offset = atan2(BRAKING_TICKS * v.horizontal(), delta.horizontal());
            double yaw = bend(bearing(v), bearing(delta) - copySign(offset, turn));
            double change = IEEEremainder(-toDegrees(yaw) - f.look().yaw(), 360);
            double lift = ceiling - f.position().y() - VERTICAL_LEAD * v.y();
            return new Physics.Look(f.look().yaw() + clamp(change, -30, 30), -clamp(lift * 4, 0, 40));
        }
        double reach = min(f.boostLeft() + 8, 2 * APPROACH_RADIUS);
        double arc = PI * .85 * max(0, 1 - delta.horizontal() / reach);
        double yaw = bearing(delta) - copySign(arc, turn);
        // boostLeft is an upper bound. Ease the height reference down during
        // the uncertain tail, retaining a glide reserve even on late burnout.
        double height = DESCENT_RESERVE + .5 * min(BURN_SPREAD, f.boostLeft());
        double pitch = clamp(10 * (-delta.y() + POWER_LEAD * v.y() - height), -60, 60);
        return steer(f.look(), look(yaw, pitch));
    }

    private Control guide(Replay.Frame f, Power power, int alternative, double climbPitch,
            Relief profile) {
        int correction = ADJUST - alternative;
        if (correction >= 0) alternative = 0;
        if (alternative == EXIT) {
            if (exit.active(f)) return exit.command(f);
            alternative = 0;
        }
        if (alternative == ENDURANCE)
            return endurance.command(f, f.mode() == Mode.AIR && !mayLeaveOwner(f.velocity().scale(Plan.DELAY)));
        if (!arrival.isEmpty()) return arrival.get(f.tick() - arrivalTick);
        var p = f.position();
        var v = f.velocity();
        var g = task.target().center();
        var delta = g.add(p.scale(-1));
        if (alternative == POWERED_ARC) {
            if (f.boostLeft() > 0 && f.mode() == Mode.GLIDE)
                return new Control(1, poweredArc(f, delta), Set.of());
            alternative = 0;
        }
        double d = delta.horizontal(), h = -delta.y(), s = v.horizontal();
        // Reversing the heading leaves about 0.792 of horizontal momentum
        // each tick. Aim from the approximate braking endpoint, not the feet.
        boolean covered = Double.isFinite(ceiling);
        // Reverse thrust brakes much sooner than coasting. Under a low roof
        // stopping short can leave too little height to glide to the pad.
        double lead = covered && !turnRoom && f.boostLeft() > 0 ? 2 : BRAKING_TICKS;
        double yaw = bearing(delta.add(v.scale(-lead)));
        // A braking aim can flip across the velocity on each successive impulse.
        // Bend the velocity toward the goal while there is room to overshoot.
        // This only changes the preferred command, never the emergency maneuvers.
        if (alternative == 0 && turnRoom && f.boostLeft() > 0 && d <= APPROACH_RADIUS) {
            double heading = bearing(v);
            if (wideTurn) {
                // Under a low deck start bending at the projected stopping point.
                // Waiting until we pass the pad can cost another burn to return.
                yaw = bend(heading, layered ? yaw : bearing(delta));
            } else if (delta.x() * v.x() + delta.z() * v.z() < BRAKING_TICKS * s * s) {
                yaw = heading + copySign(PI / 2, delta.x() * v.z() - delta.z() * v.x());
            }
        }
        if (f.mode() == Mode.GROUND) return new Control(1, look(yaw, 0), Set.of(JUMP));
        if (f.mode() == Mode.LANDING) return new Control(1, new Physics.Look(0, -90), Set.of());

        // Aim for enough altitude to coast into the target column, bounded by the
        // local flight ceiling. Reserve some clearance over the launch terrain.
        double height = glideHeight(g, d);
        if (task.start().mode() == Mode.GROUND) {
            // Spend excess starting height along the route. A fixed launch
            // reference would call for a late climb even on a long descent.
            double y = task.start().position().y();
            double remaining = startDistance > d ? d / startDistance : 1;
            double base = y - max(0, y - g.y()) * (1 - remaining);
            height = max(height, base + min(32, d * .24));
        }
        // On open, level or uphill departures a long reduced-gravity glide needs
        // less extra height. Keep terrain guidance and all clearance tests intact.
        if (!covered && maze == null && profile == Relief.CLEAR && f.slowFallingTicks() > d + 60
                && task.start().mode() == Mode.GROUND && task.start().position().y() <= g.y() + 8)
            height = max(g.y() + 8, height - DESCENT_RESERVE);
        height = min(ceiling, min(task.known().max().y() - CEILING_MARGIN, height));
        boolean deploy = f.mode() == Mode.AIR;
        boolean busy = f.awaitingThrust() || f.boostLeft() > 0;
        double projected = p.y() + v.y() * VERTICAL_LEAD;
        double lift = height - projected;
        double early = alternative == 0 ? earlyLift(f, profile, projected, d) : 0;
        // A launch preview must still model the request made when the wings open.
        // In glide we never assume a future request to make a candidate pass.
        // Under cover the usual descent reserve may be above the roof. Spend
        // speed first rather than requesting another burn solely for that deficit.
        boolean slow = s < BOOST_SPEED && (!covered || h < Relief.SINK * d + 5);
        boolean boost = d > CRUISE_DISTANCE && (slow || max(lift, early) > BOOST_DEFICIT)
                || d > 15 && h < min(16, .12 * d + 5) && (!covered || slow);
        // With thrust each tick retains about half of the previous momentum.
        // Project the guide from the sum of that drift (1 + 1/2 + ...).
        // Coasting uses the longer damping interval of the glide controller.
        double leadTime = busy || deploy ? POWER_LEAD : GLIDE_LEAD;
        Vec origin = anticipate ? p.add(v.scale(leadTime)) : p;
        Vec offset = following(p, d) ? corridor.aim(origin, v).add(p.scale(-1)) : null;
        boolean trackThrust = offset != null && corridor.thrustTracking();
        // On a short descending launch, follow the passage height instead of
        // climbing towards cruise altitude. Hand back to ordinary descent
        // two impulses into the burnout window, or sooner on observed expiry.
        boolean launch = lowDeparture && maze != null && !mazeFrontier && !extending && !recovering
                && trackThrust && corridor.tracking == DIVE && f.requested() <= 1
                && (f.requested() == 0 || f.awaitingThrust() || f.boostLeft() > BURN_SPREAD - 2);
        // A short approach to a shaft still needs the full drift correction
        // under thrust. Follow its local height instead of pitching for the pad.
        boolean climbingTurn = maze != null && ascending && (busy || deploy);
        // First clear the takeoff area, then brake for the lip. Start from
        // the observed impulse count so a late attachment shifts both phases.
        boolean brake = launch && f.boostLeft() > 0
                && f.boostLeft() <= minimumBurn(0) + BURN_SPREAD - CLEARANCE_TICKS;
        double drift = brake ? 2.5 : trackThrust && !climbingTurn && corridor.tracking == DIVE ? 1 : POWER_LEAD;
        if (offset != null) {
            // Gliding turns more slowly than a powered turn. Lead the
            // position further to damp the lateral velocity on entry.
            double damping = anticipate ? leadTime : f.boostLeft() > 0 ? 1 : GLIDE_LEAD;
            if (trackThrust && (busy || deploy)) damping = drift;
            if (corridor.tracking == DAMPED && !busy && !deploy) damping += .5;
            yaw = bearing(offset.add(v.scale(-damping)));
            boost = (d > 15 || ascending && h < 0 || entering(p))
                    && (s < BOOST_SPEED && offset.y() > -3 || offset.y() - v.y() * 4 > 2.5);
        }
        // A full impulse can run past the pad. If the estimated glide outlasts
        // the remaining distance, test coasting first. Keep the powered retry.
        boolean finalLeg = maze != null && !mazeFrontier && maze.last();
        if ((smooth || finalLeg) && boost && canIgnite(f)
                && s * Guidance.energy(p, v, g) > LEVEL_SINK * d) {
            // On the last bend the glider can cross the braking threshold
            // while waiting for thrust. Compare both positions before firing.
            int burn = minimumBurn(f.requested());
            if (d <= burn || finalLeg && task.target().distance(p.add(v.scale(Plan.DELAY))) <= burn)
                boost = false;
        }
        boolean ignite = canIgnite(f) && (deploy || power == Power.BOOST || power == Power.AUTO && boost);
        // Estimate separation over the use-to-thrust delay. Client and server
        // ticks can straddle the spawn, so a single move understates the risk.
        boolean mustWait = ignite && mayLeaveOwner(v.scale(Plan.DELAY));
        if (mustWait) {
            ignite = false;
            if (f == frame) deferred = true;
        }
        double pitch = 0;
        if (offset != null && alternative == 0) {
            if ((anticipate || trackThrust) && (busy || ignite)) {
                // Steer all three axes from one predicted displacement.
                // Forcing horizontal thrust on a vertical leg flips the
                // heading each time the player crosses the guide.
                var toward = offset.add(v.scale(-drift));
                // On a descent, bias the pitch one degree per block of
                // predicted height error, bounded so the guide still leads.
                double bias = launch || climbingTurn ? 0 : corridor.tracking == DIVE ? clamp(lift, -30, 30) : 2;
                pitch = -clamp(toDegrees(atan2(toward.y(), toward.horizontal())) + bias, -90, 90);
                yaw = bearing(toward);
                // A partial climb can strand the glider under the lip, too
                // high to light another rocket safely. Brake the uncertain
                // tail of a short burn while the shaft still has headroom.
                if (climbingTurn && maze.last() && f.boostLeft() > 0 && f.boostLeft() <= BURN_SPREAD
                        && v.y() > .3 && -h > max(8, f.boostLeft())) pitch = 90;
            } else if (busy || ignite)
                pitch = -clamp(toDegrees(atan2(offset.y() - v.y() * 1.2,
                        max(2, offset.horizontal() - 1.6))) + 2, -65, 65);
            else pitch = -clamp((offset.y() - v.y() * 6) * 10 + 9, -55, corridor.tracking == COAST ? 5 : 38);
        } else if (busy || ignite) {
            pitch = -clamp(lift * 4, 0, covered ? 40 : 60);
        } else if (covered && alternative == 0 && s > task.limits().horizontal()) {
            // Without thrust a shallow pull-up offsets sink while speed lasts.
            pitch = -clamp(lift * 8, 0, 18);
        } else if (alternative == 0
                && !deploy
                && d > CRUISE_DISTANCE
                && hasReserve(f)
                // Preserve the original escape on unobserved burnout branches.
                && (power == Power.AUTO
                        || frame.mode() == Mode.GLIDE
                                && canIgnite(frame)
                                && frame.requested() == f.requested())) {
            // Use the same projected altitude for both edges. A high start can
            // put the thrust threshold above the usual descent line. An empty
            // band would alternate a dive with braking for a rejected ignition.
            double low = height - BOOST_DEFICIT;
            double high = max(low, g.y() + DESCENT_RESERVE + .17 * d);
            pitch = clamp(4 * (projected - clamp(projected, low, high)), -9, 45);
            // A level glide can maintain excessive horizontal speed indefinitely.
            // Trade some speed for lift until the low-speed ignition is safe.
            if (s < BOOST_SPEED && mayLeaveOwner(v.scale(Plan.DELAY))) pitch = -9;
        } else if (mustWait && alternative == 0) {
            pitch = -60;
        } else if (d > 14 && s > 1 && h < 10 + .13 * d) {
            pitch = -9;
        } else if (h > 10 + .17 * d && d > 10) {
            pitch = 45;
        } else if (f.slowFallingTicks() > 0 && s < Physics.MIN_SPEED && h > 5 && d <= APPROACH_RADIUS) {
            // At level pitch, reduced gravity never clears the velocity trim from rest.
            // Build descent speed before asking the landing solver to steer again.
            pitch = 90;
        } else if (d < .16 && s < .025 && h > 18 && Guidance.energy(p, v, g) > DESCENT_RESERVE) {
            // Reserve height for the excess sink that persists after leveling off.
            pitch = 90;
        }
        // Steer an existing burn toward the distant crest even on a tight
        // budget. While waiting for safe rocket attachment, trade speed for lift.
        if (profile != Relief.CLEAR && alternative == 0 && d > CRUISE_DISTANCE) {
            if (profile.approaching(p, g)) {
                yaw = bearing(profile.via().add(p.scale(-1)).add(v.scale(-BRAKING_TICKS)));
            } else {
                if (busy || ignite) pitch = -clamp(max(lift, profile.height() - projected) * 4, 0, 60);
                else if (early > 0) pitch = -min(30, 2 * early);
                else if (pitch > 0) pitch = min(pitch, max(0, 4 * (projected - profile.height())));
            }
        }
        // Join the unpowered descent from the last pull-up at the same slew
        // as the orbit. This is a proposal inside the replay, never a filter
        // on issued commands. Escape maneuvers retain full authority.
        if (endurance != null && alternative == 0 && d > CRUISE_DISTANCE)
            pitch = Endurance.slew(f.look().pitch(), pitch);
        // While the first impulse is overdue a steep climb can cost more lift
        // than the remaining speed supplies. Compare both unpowered moves.
        // The chosen look must still pass the normal powered clearance checks.
        if (lateTicks > 0 && f == frame && alternative == 0 && pitch != 0
                && f.glide(v, look(yaw, 0), false).move().y()
                        > f.glide(v, look(yaw, pitch), false).move().y()) pitch = 0;
        if (alternative == RECOVER) {
            // Lift for one tick, then level under thrust. A missing impulse
            // is visible only on the following tick, even on the first move.
            if (f == frame) pitch = -climbPitch;
            else pitch = f.boostLeft() > 0 ? 0 : -recoveryPitch(v);
        } else if (alternative == BRAKE) {
            // Point down to oppose upward momentum. Model a powered dive over
            // the full horizon. On an unpowered arc, level at the apex.
            pitch = frame.boostLeft() > 0 || v.y() > 0 ? 90 : 0;
        } else if (alternative == GLIDE_BRAKE) {
            // Preserve more height than a vertical dive while shedding the climb.
            pitch = v.y() > 0 ? MANEUVER_PITCH : 0;
        } else if (alternative == VERTICAL) {
            pitch = -90;
        } else if (alternative >= LEVEL) {
            pitch = 0;
            if (alternative != LEVEL) yaw += PI / 4 * LEVEL_TURNS[alternative - BRAKE - 1];
        } else if (alternative > 0) {
            pitch = -climbPitch;
            yaw += PI / 4 * CLIMB_TURNS[alternative - 1];
        }
        if (correction >= 0) {
            double change = correction % 2 == 0 ? -STEER : STEER;
            if (correction < 2) pitch = clamp(pitch + change, -90, 90);
            else yaw += toRadians(change);
        }
        var aim = look(yaw, pitch);
        // Apply steering to each simulated command, including burnout branches.
        // Deployment and the final braking arc retain their own control laws.
        boolean steering = f.mode() == Mode.GLIDE && !f.awaitingThrust() && d > APPROACH_RADIUS;
        if (steering && anticipate && !release) {
            aim = steer(f.look(), aim);
        } else if (steering && smooth) {
            var prev = f.look();
            double turn = IEEEremainder(aim.yaw() - prev.yaw(), 360);
            aim = new Physics.Look(prev.yaw() + clamp(turn, -STEER, STEER),
                    prev.pitch() + clamp(pitch - prev.pitch(), -STEER, STEER));
        }
        var a =
                deploy
                        ? (ignite ? Set.of(DEPLOY, IGNITE) : Set.of(DEPLOY))
                        : (ignite ? Set.of(IGNITE) : Set.<Action>of());
        return new Control(1, aim, a);
    }

    private static final double COS_STEER = cos(toRadians(STEER));
    private static final double SIN_STEER = sin(toRadians(STEER));

    // Rotate along the shorter great-circle arc. Game trigonometry is
    // quantized, so use the actual vector lengths for the angular test.
    static Physics.Look steer(Physics.Look previous, Physics.Look aim) {
        var a = Physics.prepare(previous).sight();
        var b = Physics.prepare(aim).sight();
        double length = hypot(a.horizontal(), a.y());
        a = a.scale(1 / length);
        double dot = a.x() * b.x() + a.y() * b.y() + a.z() * b.z();
        if (dot >= COS_STEER * hypot(b.horizontal(), b.y())) return aim;
        var tangent = b.add(a.scale(-dot));
        double norm = hypot(tangent.horizontal(), tangent.y());
        // Opposite directions admit infinitely many arcs. Choose a stable
        // perpendicular even if the starting direction is vertical.
        if (norm < 1e-6) {
            tangent = a.horizontal() > 1e-6 ? new Vec(-a.z(), 0, a.x()) : new Vec(0, 0, 1);
            norm = tangent.horizontal();
        }
        var u = a.scale(COS_STEER).add(tangent.scale(SIN_STEER / norm));
        return look(bearing(u), -toDegrees(atan2(u.y(), u.horizontal())));
    }

    private enum Burn {
        START,
        CONTINUE,
        END
    }

    private Next advance(Next state, Control c, Burn burn) {
        steps++;
        if (!trial && !predicting) return step(state, c, burn);
        // A pending request can start now or next tick. Once powered, the
        // alternative is burnout. Each state admits at most one of the two.
        boolean branch = burn == Burn.END || burn == Burn.START && state.frame.pending();
        if (c.equals(state.command)) {
            var saved = branch ? state.branch : state.usual;
            if (saved != null) {
                reused++;
                return saved;
            }
        } else {
            state.command = c;
            state.usual = state.branch = null;
        }
        var next = step(state, c, burn);
        if (branch) state.branch = next;
        else state.usual = next;
        return next;
    }

    private Next step(Next state, Control c, Burn burn) {
        var sim = burn == Burn.END ? state.world.coast() : state.world.fork();
        int ticks = burn == Burn.START ? minimumBurn(state.frame.requested() - 1) + BURN_SPREAD : 0;
        var result = sim.step(c.look(), c.actions(), state.frame.pending(), ticks);
        // Track one additional momentum vector per branch. Each impulse
        // halves its contribution, so only keep it near ignition.
        Vec lead = null;
        Vec pushed = null;
        if (result == Replay.Result.RUNNING && !sim.landed()) {
            if (state.lead != null) {
                var probe = state.frame.glide(state.lead, c.look(), true);
                result = sim.checkLateral(state.frame, probe.move());
                if (state.frame.awaitingThrust() || state.frame.boostLeft() >
                        minimumBurn(state.frame.requested() - 1) + BURN_SPREAD - CLEARANCE_TICKS)
                    lead = probe.velocity();
                if (result == Replay.Result.RUNNING && state.pushedLead != null) {
                    // The push may also have reached the server before the client impulse.
                    var shifted = state.frame.glide(state.pushedLead, c.look(), true);
                    result = sim.checkLateral(state.frame, shifted.move());
                    if (lead != null) pushed = shifted.velocity();
                }
            } else if (c.actions().contains(IGNITE)) {
                lead = state.frame.glide(state.frame.velocity(), c.look(), true).velocity();
            }
        }
        var next = new Next(sim, sim.frame(result), lead);
        next.pushedLead = pushed;
        return next;
    }

    private Scenario approachTask(Replay.Frame from) {
        return remainingTask(from, 0, 256);
    }

    private Scenario remainingTask(Replay.Frame from, int rockets, int ticks) {
        var l = task.limits();
        return new Scenario(
                task.known(),
                from.glideStart(),
                new Gear(task.gear().durability(), rockets, 0),
                task.target(),
                new Limits(min(ticks, l.ticks() - from.tick()), rockets, l.horizontal(), l.descent()),
                task.glideTicks(),
                List.of(),
                Map.of(),
                Set.of(),
                Map.of(),
                Set.of());
    }

    // Once near the goal, prefer a verified approach ending at rest. This
    // avoids depending on how many ticks the server keeps the gliding pose.
    private void connect(boolean wholeRoute) {
        var p = frame.position();
        double h = p.y() - task.target().center().y();
        double d = task.target().distance(p);
        // The wider search is optional. Keep the short final connection available every tick.
        boolean early = d > 1 || h > 5;
        if (!seen
                || !arrival.isEmpty()
                || frame.mode() != Mode.GLIDE
                || frame.awaitingThrust()
                || frame.boostLeft() > 0
                || early && (frame.tick() < nextApproach || d > CRUISE_DISTANCE)
                || h <= 0) return;
        // Keep the original covered-target budget for lateral entry. The
        // moving approach and any fallback share the open-air budget.
        boolean roof = false;
        if (early) {
            var goal = task.target().center();
            for (int y = (int) floor(goal.y()) + 2; y <= p.y(); y++) {
                var shape = map.at((int) floor(goal.x()), y, (int) floor(goal.z())).shape();
                if (shape != Terrain.Shape.AIR && shape != Terrain.Shape.UNKNOWN) {
                    roof = true;
                    break;
                }
            }
        }
        boolean close = !early || h <= 20 && d <= (roof ? APPROACH_RADIUS : 8);
        boolean curve = early && !roof && frame.tick() >= nextCurve;
        if (!close && !curve) return;
        var local = approachTask(frame);
        int budget = !early ? FINAL_BUDGET : roof ? 5632 : 3072;
        // Slow Falling caps an unpowered vertical dive near .49 blocks/tick.
        // Space out optional fits with five blocks to spare. Still check each issued move.
        int interval = frame.slowFallingTicks() >= 60 && !roof && h > 5 && frame.velocity().y() >= -.5 ? 9 : 3;
        boolean around = roof && close && frame.slowFallingTicks() > 0
                && frame.velocity().horizontal() < Physics.MIN_SPEED;
        if (curve || around) {
            // A vertical dive tends to 3.92 blocks/tick. Space out failed
            // fits over excess height, keeping the close approach available.
            nextCurve = frame.tick() + (wholeRoute ? max(interval, (int) ((h - 20) / 4)) : interval);
            var result =
                    around ? Reachability.covered(local, budget - FINAL_BUDGET, map)
                            : Reachability.smooth(local, close ? budget - FINAL_BUDGET : budget, map);
            steps += result.cost();
            if (result.path() != null) {
                arrival = Plan.expand(result.path());
                arrivalTick = frame.tick();
                return;
            }
        }
        if (!close) return;
        if (early) nextApproach = frame.tick() + interval;
        var r = Reachability.close(local, budget - steps, map, early);
        steps += r.cost();
        if (r.path() != null) {
            arrival = Plan.expand(r.path());
            arrivalTick = frame.tick();
        }
    }

    private enum Proximity {
        CLEAR,
        ABOVE,
        OTHER
    }

    // Check once per decision. A wider turn can strand a glider against a
    // wall after burnout. Prefer it only if a two-block turn around the goal
    // has room at the estimated level-glide height one horizon later.
    private boolean hasTurnRoom(Vec goal, int radius) {
        var p = frame.position();
        double y = p.y() - HORIZON * LEVEL_SINK;
        return frame.boostLeft() > 0
                && task.target().distance(p) <= APPROACH_RADIUS
                && y > goal.y()
                && nearObstacle(
                                new Vec(goal.x() - radius, y, goal.z() - radius),
                                new Vec(goal.x() + radius, y, goal.z() + radius),
                                false)
                        == Proximity.CLEAR;
    }

    // Keep the whole box for turn room and alternate maneuvers. On a
    // checked forward burn, a box corner can trigger a full reversal on
    // a descent even when the expanded sweep clears it.
    private Proximity nearObstacle(Vec a, Vec b, boolean sweep) {
        double width = Terrain.HALF_WIDTH + MARGIN;
        int x0 = (int) floor(min(a.x(), b.x()) - width);
        int z0 = (int) floor(min(a.z(), b.z()) - width);
        int y0 = (int) floor(min(a.y(), b.y()) - MARGIN);
        double x1 = max(a.x(), b.x()) + width;
        double z1 = max(a.z(), b.z()) + width;
        double y1 = max(a.y(), b.y()) + Terrain.GLIDING + MARGIN;
        for (int x = x0; x < x1; x++)
            for (int z = z0; z < z1; z++)
                for (int y = y0; y < y1; y++)
                    if ((!sweep || sweepsMargin(a, b, x, y, z))
                            && map.at(x, y, z).shape() != Terrain.Shape.AIR)
                        return y >= max(a.y(), b.y()) + Terrain.GLIDING
                                ? Proximity.ABOVE
                                : Proximity.OTHER;
        return Proximity.CLEAR;
    }

    static boolean sweepsMargin(Vec a, Vec b, int x, int y, int z) {
        double r = Terrain.HALF_WIDTH + MARGIN;
        var xs = Terrain.Span.inside(a.x(), b.x() - a.x(), x - r, x + 1 + r);
        var ys = Terrain.Span.inside(a.y(), b.y() - a.y(), y - Terrain.GLIDING - MARGIN, y + 1 + MARGIN);
        var zs = Terrain.Span.inside(a.z(), b.z() - a.z(), z - r, z + 1 + r);
        if (!xs.crossesTick() || !ys.crossesTick() || !zs.crossesTick()) return false;
        if (xs.intersect(ys).intersect(zs).crossesTick()) return true;

        // Match Terrain.motion: Y first, then the larger horizontal displacement.
        // Each moving axis spans the cell. Test the other axes at their fixed
        // start (t=0) or end (t=1) coordinates for each substep.
        if (xs.start() < 0 && zs.start() < 0) return true;
        if (ys.end() <= 1) return false;
        return abs(b.x() - a.x()) >= abs(b.z() - a.z())
                ? zs.start() < 0 || xs.end() > 1
                : xs.start() < 0 || zs.end() > 1;
    }

    // The same command must work with the first impulse either on the
    // acknowledgement tick or one tick later. Each resulting branch counts
    // down its own remaining burn, independently of the request timestamp.
    private boolean check(
            Next state,
            int horizon,
            int alt,
            int duration,
            double climbPitch,
            Control first,
            List<Replay.Frame> preview) {
        if (state == current) checkedProgress = Double.POSITIVE_INFINITY;
        // After an observed delay restart the full powered horizon from the
        // actual coasting state. Never assume part of the burn has elapsed.
        if (lateTicks > 0 && state == current)
            horizon = max(horizon, minimumBurn(frame.requested() - 1) + BURN_SPREAD + CLEARANCE_TICKS);
        // A short correction rejoins the guide. A truncated vertical escape
        // must level off or guidance may climb into the same obstruction.
        int follow = duration < HORIZON && alt == VERTICAL ? LEVEL : 0;
        for (int i = state.frame.tick() - frame.tick(); i < horizon; i++) {
            var f = state.frame;
            if (f.result() == Replay.Result.SUCCESS) return true;
            // Expiry is only observed after the move. Both branches must still share
            // this command, then the coasting branch can turn back toward the goal.
            boolean maneuver = i < duration || extended && f.boostLeft() > 0;
            var c = i == 0 ? first : alt == HOLD ? bridge.at(f)
                    : guide(f, Power.COAST, maneuver ? alt : follow, climbPitch, ridge);
            // Live states never reuse a simulated transition. Keep only the next
            // steering suggestion on the observed branch of a sharp powered turn.
            // The original check must already cover the latest possible burnout.
            if (i == 1 && !trial && !predicting && horizon >= HORIZON
                    && f.boostLeft() > 0 && f.boostLeft() < HORIZON && canContinueDeparture() && c.actions().isEmpty()
                    && Guidance.dot(Physics.prepare(frame.look()).sight(), Physics.prepare(f.look()).sight()) < -.5)
                state.command = c;
            if (alt == EXIT && c.actions().contains(IGNITE)
                    && (!canIgnite(f) || mayLeaveOwner(f.velocity().scale(Plan.DELAY)))) {
                fault = f;
                return false;
            }
            boolean earlyStart = f.pending() && f.awaitingThrust();
            boolean canExpire = f.boostLeft() > 0 && f.boostLeft() <= BURN_SPREAD;
            if (earlyStart || canExpire) {
                var branch = advance(state, c, earlyStart ? Burn.START : Burn.END);
                if (i == 0) alternative = branch;
                if (!valid(branch.frame, alt)
                        || !check(branch, horizon, alt, duration, climbPitch, first, null))
                    return false;
            } else if (i == 0 && f.boostLeft() > 0) {
                // A missing impulse changes only end velocity. Keep this one-step
                // observation hypothesis even before normal expiry. Any follow-up
                // will need its own full clearance check on the next tick.
                alternative = advance(state, c, Burn.END);
            }
            boolean due = f.awaitingThrust() && !f.pending();
            state = advance(state, c, due ? Burn.START : Burn.CONTINUE);
            if (i == 0) nominal = state;
            if (!valid(state.frame, alt)) return false;
            if (proximity == Proximity.CLEAR
                    && i < CLEARANCE_TICKS
                    && frame.mode() == Mode.GLIDE
                    && arrival.isEmpty()
                    && !first.actions().contains(IGNITE)
                    && task.target().distance(f.position()) > APPROACH_RADIUS)
                proximity = nearObstacle(f.position(), state.frame.position(),
                        extending && alt == 0 && burnGuide != null);
            // A delayed removal can add another impulse to this turn.
            // Check nearby clearance on that branch without committing it
            // to the same maneuver for the entire nominal horizon.
            if (i == 0 && (!trial && !predicting || trial && lowDeparture) && canExtendBurn(state.frame)
                    && !check(possibleImpulse(state), CLEARANCE_TICKS, alt, duration, climbPitch, first, null))
                return false;
            if (preview != null) preview.add(state.frame);
        }
        // Measure the least advance across all onset and burnout branches,
        // excluding the shorter, one-extra-impulse clearance probe.
        if (!trial && !predicting && horizon >= HORIZON) {
            var target = task.target();
            checkedProgress = min(checkedProgress,
                    target.distance(frame.position()) - target.distance(state.frame.position()));
        }
        return true;
    }

    private boolean valid(Replay.Frame f, int alt) {
        if (f.result() == Replay.Result.RUNNING && f.impact() != null
                && f.impact().horizontal() >= Physics.MIN_SPEED) {
            contactAhead = true;
            if (brakeEarly) {
                fault = f;
                return false;
            }
        }
        if ((f.result() == Replay.Result.RUNNING || f.result() == Replay.Result.SUCCESS)
                && (alt != HOLD || f.mode() == Mode.GLIDE)
                && (alt != EXIT || f.mode() != Mode.LANDING)) return true;
        fault = f;
        return false;
    }

    private Decision failed(String reason, Evidence evidence) {
        nominal = alternative = null;
        return new Decision(reason, null, List.of(), steps, seen, false, evidence);
    }

    private Decision rejected(String reason, Replay.Frame sample, int attempts) {
        return failed(
                reason,
                new Evidence(sample.result().name(), sample.tick(), sample.cell(), attempts));
    }

    private Decision targetFailure(String reason, Terrain.Block block, int x, int y, int z) {
        return failed(
                reason,
                new Evidence(block.shape().name(), frame.tick(), new Terrain.Cell(x, y, z), 0));
    }

    public boolean awaitingCoast() {
        return frame.awaitingThrust() || frame.boostLeft() > 0 || frame.tick() < ignitionHoldUntil;
    }

    public boolean recovering() {
        return recovering;
    }

    // Both the client and the audit use this entry point after a failed route
    // has committed to a verified coast. If the turn closes, a fully checked
    // continuation of the original glide is still preferable to a handoff.
    public Decision decideLive(boolean preview, boolean wholeRoute) {
        if (!recovering) return decide(preview, wholeRoute);
        int coastWork = 0;
        if (awaitingCoast() && frame.mode() == Mode.GLIDE) {
            var hold = waitForCoast();
            if (hold.command() != null || !hold.status().equals("COAST_BLOCKED")) return hold;
            coastWork = hold.work();
        }
        var d = decide(preview, wholeRoute);
        if (d.command() != null && d.command().actions().contains(IGNITE)) d = failed("COAST_BLOCKED", null);
        return new Decision(d.status(), d.command(), d.preview(), d.work() + coastWork,
                d.targetKnown(), d.ignitionDeferred(), d.evidence());
    }

    private interface CoastGuide {
        Control at(Replay.Frame f);
    }

    private record Bridge(Control first, int pivot, Control second) implements CoastGuide {
        @Override
        public Control at(Replay.Frame f) {
            return f.tick() < pivot ? first : second;
        }
    }

    private CoastGuide bridge;

    private Decision tryBridge(CoastGuide candidate, int horizon) {
        bridge = candidate;
        nominal = alternative = null;
        var command = bridge.at(frame);
        if (!check(current, horizon, HOLD, horizon, 0, command, null)) {
            bridge = null;
            return null;
        }
        recovering = true;
        return new Decision("COAST_WAIT", command, List.of(), steps, seen, false, null);
    }

    // After losing a goal, bridge only the outstanding rocket window. A
    // landing proof must start from the actual unpowered successor, not a
    // guessed burnout. Never authorize another rocket or a touchdown here.
    public Decision waitForCoast() {
        if (thrustTimedOut()) return failed("THRUST_TIMEOUT", null);
        if (!awaitingCoast() || frame.mode() != Mode.GLIDE || frame.result() != Replay.Result.RUNNING)
            throw new IllegalStateException("no outstanding impulse");
        int left = frame.awaitingThrust()
                ? Plan.DELAY + minimumBurn(frame.requested() - 1) + BURN_SPREAD
                : max(frame.boostLeft(), ignitionHoldUntil - frame.tick());
        int horizon = max(HORIZON, left + CLEARANCE_TICKS);
        double heading = frame.velocity().horizontal() < Physics.MIN_SPEED
                ? -toRadians(frame.look().yaw()) : bearing(frame.velocity());
        steps = 0;
        extended = false;
        arrival = List.of();
        // Preserve the original turn time across observations. Computing a
        // fresh reverse bearing each tick would repeatedly undo the brake.
        if (bridge != null) {
            var next = tryBridge(bridge, horizon);
            if (next != null) return next;
        }
        if (frame.boostLeft() > 1 && frame.velocity().horizontal() > BOOST_SPEED) {
            // A straight burn may hit either end of a short chamber. Use
            // the space behind us before turning back into the cleared lane.
            var brake = new Control(1, look(heading + PI, 0), Set.of());
            var release = new Control(1, look(heading, 0), Set.of());
            int pivot = frame.tick() + min(CLEARANCE_TICKS, frame.boostLeft() / 2);
            var next = tryBridge(new Bridge(brake, pivot, release), horizon);
            if (next != null) return next;
        }
        for (int turn : CLIMB_TURNS) {
            for (int pitch : new int[] {0, -25, 25}) {
                var c = new Control(1, look(heading + turn * PI / 4, pitch), Set.of());
                var next = tryBridge(new Bridge(c, frame.tick(), c), horizon);
                if (next != null) return next;
                if (steps >= SEARCH_LIMIT) return failed("COAST_BLOCKED", null);
            }
        }
        // A straight hold can run into the outside wall of a bend. Turn
        // halfway across the remaining burn, allowing for a coast on any
        // earlier tick. Reserve the full branch cost before each extra try.
        if (frame.boostLeft() > 1) {
            int pivot = frame.tick() + min(CLEARANCE_TICKS, (frame.boostLeft() + 1) / 2);
            // Try both forward entries first. An outlet behind the glider
            // may require braking diagonally before turning into it.
            for (int turn : new int[] {1, -1, 3, -3}) {
                if (steps + horizon * (BURN_SPREAD + 2) > SEARCH_LIMIT) break;
                var entry = new Control(1, look(heading + turn * PI / 4, 0), Set.of());
                var exit = new Control(1, look(heading + copySign(PI / 2, turn), 0), Set.of());
                var next = tryBridge(new Bridge(entry, pivot, exit), horizon);
                if (next != null) return next;
            }

            // An offset diagonal passage may require clearing its near
            // corner before turning. Keep the pivot fixed across ticks.
            int corner = frame.tick() + min(3, frame.boostLeft() / 2);
            var straight = new Control(1, look(heading, 0), Set.of());
            for (int turn : new int[] {1, -1}) {
                if (steps + horizon * (BURN_SPREAD + 2) > SEARCH_LIMIT) break;
                var exit = new Control(1, look(heading + turn * PI / 4, 0), Set.of());
                var next = tryBridge(new Bridge(straight, corner, exit), horizon);
                if (next != null) return next;
            }

            // A blocked reversal can still have a parallel return lane.
            // Shift sideways for one impulse, then follow the return bearing.
            var reverse = new Control(1, look(heading + PI, 0), Set.of());
            for (int side : new int[] {1, -1}) {
                if (steps + horizon * (BURN_SPREAD + 2) > SEARCH_LIMIT) break;
                var across = new Control(1, look(heading + side * PI / 2, 0), Set.of());
                var next = tryBridge(new Bridge(across, frame.tick() + 1, reverse), horizon);
                if (next != null) return next;
            }

            // Fixed headings can clear the near lip but miss the opening
            // beyond it. Rejoin the moving guide after a short diagonal dive.
            // Keep the pivot fixed across observations and verify every
            // possible burnout without another ignition or a landing.
            for (int turn : new int[] {2, 3}) {
                if (steps + horizon * (BURN_SPREAD + 2) > SEARCH_LIMIT) break;
                var next = tryBridge(f -> guide(f, Power.COAST, f.tick() < corner ? turn : 0, -25, ridge), horizon);
                if (next != null) return next;
            }
        }
        return failed("COAST_BLOCKED", null);
    }

    // Avoid spending successive rockets on the same blocked passage. Only the
    // extra search depends on progress since the last executed extension.
    private boolean progressed() {
        var p = frame.position();
        return lastExtension == null
                || p.y() >= lastExtension.y() + 1
                || task.target().distance(p) <= task.target().distance(lastExtension) - 1;
    }

    private boolean hitCeiling() {
        return fault.result() == Replay.Result.BLOCKED
                && fault.velocity().y() > 0
                && abs(fault.position().y() + Terrain.GLIDING - fault.cell().y()) < 1e-6;
    }

    // With u = sin(climb), the vertical increment before dive recovery and
    // drag is -.02 - .06*u*u + .128*horizontalSpeed*u. Use its peak to
    // concentrate unpowered trials. Thrust adds .85*u to the next velocity.
    private double climbRange() {
        double upper = sin(toRadians(MANEUVER_PITCH));
        if (frame.boostLeft() > 0 || frame.awaitingThrust()) return upper;
        return min(upper, (.128 / .12) * frame.velocity().horizontal());
    }

    // Cancel the first-order vertical drift with lift. The exact replay still
    // checks the quadratic lift loss, dive recovery and quantized steering.
    private static double recoveryPitch(Vec velocity) {
        double lift = (.02 - velocity.y()) / (.128 * max(Physics.MIN_SPEED, velocity.horizontal()));
        return toDegrees(asin(clamp(lift, 0, sin(toRadians(MANEUVER_PITCH)))));
    }

    private static boolean contact(Replay.Frame failure) {
        return failure.impact() != null
                || failure.result() == Replay.Result.BLOCKED
                || failure.result() == Replay.Result.NO_SUPPORT;
    }

    // A fallback must retain its own possible first-tick observations, even
    // when a later candidate fails with different thrust or a different heading.
    private record Candidate(
            Control command,
            List<Replay.Frame> preview,
            Next nominal,
            Next alternative,
            boolean deferred,
            boolean extended) {}

    // Try one connection from the first clear turn. Split the horizon evenly
    // between turning and checking the new approach. Both checks and the full
    // landing must fit the remaining budget, or the verified ignition wins.
    private Candidate glideApproach(Candidate powered, int limit, boolean preview) {
        int turn = HORIZON / 2;
        var path = new ArrayList<Replay.Frame>(HORIZON);
        for (int alt = 1; alt < DIRECTIONS && steps + 2 * HORIZON < limit; alt++) {
            if ((alt == BRAKE || alt == GLIDE_BRAKE) && frame.velocity().y() <= 0) continue;
            path.clear();
            alternative = null;
            var cmd = guide(frame, Power.COAST, alt, MANEUVER_PITCH, ridge);
            if (!check(current, HORIZON, alt, HORIZON, MANEUVER_PITCH, cmd, path))
                continue;
            if (path.size() < turn) break;
            var pivot = path.get(turn - 1);
            if (pivot.mode() != Mode.GLIDE) break;
            var tail = Reachability.close(approachTask(pivot), limit - steps - HORIZON, map, true);
            steps += tail.cost();
            if (tail.path() == null) break;
            var route = new ArrayList<Control>();
            for (int i = 0; i < turn; i++)
                route.add(new Control(1, path.get(i).look(), Set.of()));
            route.addAll(Plan.expand(tail.path()));
            arrival = List.copyOf(route);
            arrivalTick = frame.tick();
            path.clear();
            if (preview) path.add(frame);
            if (check(current, HORIZON, 0, HORIZON, 0, cmd, preview ? path : null))
                return new Candidate(cmd, List.copyOf(path), nominal, null, false, false);
            arrival = List.of();
            break;
        }
        return powered;
    }

    // A tight bend can make two opposite steering choices alternate every
    // tick. Keep the checked escape, but try carrying the current heading
    // for one more impulse before resuming level or lateral guidance.
    private Candidate softenReversal(Candidate escape, Candidate fallback, int limit, boolean preview) {
        // Restrict this to long rolling trips. Near a visible landing or
        // when validating a complete route, a reversal may set up its entry.
        if (startDistance <= Corridor.RANGE || frame.boostLeft() <= 0 || corridor == null
                || !corridor.frontier() || exploring() || !arrival.isEmpty() || trial || predicting
                || !following(frame.position(), task.target().distance(frame.position()))) return escape;
        var sight = Physics.prepare(frame.look()).sight();
        if (Guidance.dot(sight, Physics.prepare(escape.command.look()).sight()) > -.5) return escape;

        // A close pass has already passed every physical check. Do not
        // turn around solely to gain the extra clearance margin.
        if (fallback != null && Guidance.dot(sight, Physics.prepare(fallback.command.look()).sight()) >= .5)
            return fallback;
        var first = new Control(1, new Physics.Look(frame.look().yaw(), 0), Set.of());
        limit = min(limit, steps + CLEARANCE_LIMIT);
        for (int alt : new int[] {LEVEL, BRAKE + 3, BRAKE + 4}) {
            if (steps >= limit) break;
            nominal = alternative = null;
            proximity = Proximity.CLEAR;
            extended = false;
            var path = preview ? new ArrayList<Replay.Frame>() : null;
            if (preview) path.add(frame);
            if (check(current, HORIZON, alt, HORIZON, MANEUVER_PITCH, first, path)
                    && proximity == Proximity.CLEAR)
                return new Candidate(first, preview ? List.copyOf(path) : List.of(), nominal, alternative, false, false);
        }
        return escape;
    }

    // A late collision on the guide can make the first clear climb look
    // necessary. Compare equal horizons, then prove the level alternative
    // can rejoin guidance through the rest of this burn before switching.
    private Candidate levelBeforeClimb(Candidate climb, Replay.Frame blocked, int limit, boolean preview) {
        if (blocked == null || blocked.result() != Replay.Result.BLOCKED
                || blocked.tick() - frame.tick() <= HORIZON * 2 / 3
                || frame.boostLeft() <= HORIZON || !rollingBurn() || !corridor.frontier()
                || !Double.isFinite(checkedProgress)) return climb;
        int horizon = frame.boostLeft() + CLEARANCE_TICKS;
        if (steps + (HORIZON + horizon) * (BURN_SPREAD + 2) > limit) return climb;
        double progress = checkedProgress;
        var previousFault = fault;
        boolean contact = contactAhead;
        var cmd = guide(frame, Power.COAST, LEVEL, MANEUVER_PITCH, ridge);
        var path = preview ? new ArrayList<Replay.Frame>() : null;
        if (preview) path.add(frame);
        nominal = alternative = null;
        contactAhead = extended = false;
        if (check(current, HORIZON, LEVEL, HORIZON, MANEUVER_PITCH, cmd, null)
                && proximity == Proximity.CLEAR && !contactAhead && Double.isFinite(checkedProgress)
                && checkedProgress >= max(HORIZON * .5, progress + 4)
                && check(current, horizon, LEVEL, HORIZON, MANEUVER_PITCH, cmd, path)
                && proximity == Proximity.CLEAR && !contactAhead && nominal.frame.impact() == null
                && Double.isFinite(checkedProgress) && checkedProgress >= horizon * .5)
            return new Candidate(cmd, preview ? List.copyOf(path) : List.of(),
                    nominal, alternative, false, false);
        checkedProgress = progress;
        fault = previousFault;
        contactAhead = contact;
        return climb;
    }

    // Retain steering, never a collision verdict or a future request. The
    // corridor cursor otherwise advances past a bend on every observation.
    private record BurnGuide(Corridor route, int maneuver, int release, int expiry) {}

    private boolean rollingBurn() {
        return !trial && !predicting && !recovering && extending && corridor != null
                && !layered && !exploring() && endurance == null && arrival.isEmpty()
                && frame.mode() == Mode.GLIDE && lateTicks == 0
                && task.target().distance(frame.position()) > CRUISE_DISTANCE;
    }

    private boolean aboveShaft(double drop, double radius) {
        var p = frame.position();
        var offset = corridor.aim(p, frame.velocity()).add(p.scale(-1));
        return offset.y() < -drop && offset.horizontal() < radius;
    }

    private void rememberBurn(int alt, int horizon) {
        burnGuide = null;
        // A retreat may be the only safe ignition. Do not commit the next
        // impulse to a retreat or carry a one-off extended escape forward.
        if (!rollingBurn() || extended || alt == VERTICAL || !hasReserve(frame)
                || !Double.isFinite(checkedProgress) || checkedProgress < horizon * .5) return;
        int length = alt <= ADJUST ? HORIZON / 3 : HORIZON;
        burnGuide = new BurnGuide(corridor.copy(), alt, frame.tick() + length, frame.tick() + horizon);
    }

    private Candidate continueBurn(Candidate fresh, double progress, int limit, boolean preview) {
        var plan = burnGuide;
        if (plan == null) return fresh;
        burnGuide = null;
        if (!rollingBurn() || frame.tick() >= plan.expiry
                || !frame.awaitingThrust() && frame.boostLeft() == 0) return fresh;
        // Within one powered lookahead of the approach, gaining horizontal
        // range can strand us on the wrong floor. Prefer a fresh safe entry.
        if (seen && fresh != null && task.target().distance(frame.position())
                <= CRUISE_DISTANCE + HORIZON * BOOST_SPEED) return fresh;
        var route = corridor;
        try {
            corridor = plan.route;
            int left = plan.release - frame.tick();
            int alt = left > 0 ? plan.maneuver : 0;
            var cmd = guide(frame, Power.COAST, alt, MANEUVER_PITCH, ridge);
            if (fresh != null && cmd.equals(fresh.command)) {
                burnGuide = plan;
                return fresh;
            }
            // Both proposals use the same rolling horizon and the same
            // observations. Leave the normal search its full escape budget.
            if (steps + HORIZON * (BURN_SPREAD + 2) > limit) return fresh;
            nominal = alternative = null;
            extended = false;
            proximity = Proximity.CLEAR;
            var path = preview ? new ArrayList<Replay.Frame>() : null;
            if (preview) path.add(frame);
            if (!check(current, HORIZON, alt, left > 0 ? left : HORIZON, MANEUVER_PITCH, cmd, path)
                    || nominal.frame.impact() != null || !Double.isFinite(checkedProgress)
                    || checkedProgress < max(HORIZON * .5, progress + 2)) return fresh;
            burnGuide = plan;
            return new Candidate(cmd, preview ? List.copyOf(path) : List.of(),
                    nominal, alternative, false, false);
        } finally {
            corridor = route;
        }
    }

    // Keep a verified glide in hand. A sustained loss of speed justifies
    // checking a few forward starts before the glide itself becomes unsafe.
    private Candidate forwardBoost(Candidate glide, int limit, boolean preview, boolean triedDirect) {
        if (slowCoast < 12 || slowCoast % 6 != 0 || !rollingBurn() || !acceptsPassages()
                || !following(frame.position(), task.target().distance(frame.position()))) return glide;
        int horizon = minimumBurn(frame.requested()) + BURN_SPREAD + CLEARANCE_TICKS;
        boolean contact = contactAhead;
        var previousFault = fault;
        boostProbe = "COAST";
        for (int alt : new int[] {0, LEVEL, ADJUST - 1, ADJUST - 2, ADJUST - 3}) {
            if (alt == 0 && triedDirect) continue;
            if (steps >= limit) break;
            var cmd = guide(frame, Power.BOOST, alt, MANEUVER_PITCH, ridge);
            if (!cmd.actions().contains(IGNITE)) continue;
            nominal = alternative = null;
            extended = contactAhead = false;
            proximity = Proximity.CLEAR;
            var points = preview ? new ArrayList<Replay.Frame>() : null;
            if (preview) points.add(frame);
            int duration = alt <= ADJUST ? HORIZON / 3 : HORIZON;
            if (!check(current, horizon, alt, duration, MANEUVER_PITCH, cmd, points)
                    || steps > limit || contactAhead || nominal.frame.impact() != null
                    || !Double.isFinite(checkedProgress) || checkedProgress < .7 * horizon) continue;
            rememberBurn(alt, horizon);
            boostProbe = "FORWARD";
            return new Candidate(cmd, preview ? List.copyOf(points) : List.of(),
                    nominal, alternative, false, false);
        }
        fault = previousFault;
        contactAhead = contact;
        return glide;
    }

    // Only the initial impulse of a fully checked departure has a stable
    // guide. Rolling segments and later boosts can require a new entry angle.
    private boolean canContinueDeparture() {
        return frame.requested() == 1 && !smooth && seen && !extending && !exploring()
                && trialEstimate != null && corridor != null && corridor.landing();
    }

    // Before reversing a second time, try just one more tick of the previous
    // correction. Over the pad the braking point can cross the target instead,
    // so ease that turn without requiring horizontal progress during descent.
    private Candidate continueTurn(Candidate fresh, int limit, boolean preview) {
        if (trial || predicting || recovering || corridor == null || !arrival.isEmpty()
                || exit != null || endurance != null) return fresh;
        double distance = task.target().distance(frame.position());
        boolean cruise = distance > CRUISE_DISTANCE;
        // A slow powered reversal can occur before the nominal horizon
        // reaches the latest burnout. Recheck that tail and its first glide.
        int horizon = !cruise && maze == null ? max(HORIZON, frame.boostLeft() + CLEARANCE_TICKS) : HORIZON;
        if (steps + horizon * (BURN_SPREAD + 2) > limit) return fresh;
        var aim = fresh.command.look();
        Control cmd;
        if (frame.boostLeft() == 0) {
            // A pull-up or a sharp horizontal turn can be essential to
            // clear a wall. Ease only the dive after repeated pitch reversals.
            if (frame.look().pitch() != -MANEUVER_PITCH || aim.pitch() != MANEUVER_PITCH
                    || abs(IEEEremainder(aim.yaw() - frame.look().yaw(), 360)) >= 90
                    || frame.velocity().y() <= 0 || awaitingCoast() || !rollingBurn()
                    || !seen || corridor.frontier() || corridor.tracking != NORMAL
                    || trialEstimate != null || smooth || brakeEarly || contactAhead
                    || fresh.nominal.frame.impact() != null || !following(frame.position(), distance))
                return fresh;
            cmd = new Control(1, steer(frame.look(), aim), Set.of());
        } else if (cruise) {
            if (frame.boostLeft() >= HORIZON || current.command == null || !canContinueDeparture()) return fresh;
            var sight = Physics.prepare(frame.look()).sight();
            if (Guidance.dot(sight, Physics.prepare(aim).sight()) > -.5
                    || Guidance.dot(sight, Physics.prepare(current.command.look()).sight()) < .5) return fresh;
            cmd = current.command;
        } else {
            if (!seen || distance > APPROACH_RADIUS / 2) return fresh;
            if (maze != null) {
                if (!maze.last() || mazeFrontier || corridor.tracking != DIVE || frame.boostLeft() > BURN_SPREAD
                        || frame.position().y() - task.target().center().y() <= 2 * HORIZON * LEVEL_SINK) return fresh;
            } else {
                // In a covered approach, a slow powered brake can aim across the
                // pad on successive impulses. Leave rolling arcs alone. A turn
                // also needs enough glide height to return after burnout.
                if (extending || turnRoom || !Double.isFinite(ceiling) || following(frame.position(), distance)
                        || distance > 2 || frame.velocity().horizontal() > 1 || frame.boostLeft() < 3
                        || frame.position().y() + VERTICAL_LEAD * frame.velocity().y()
                                - task.target().center().y() <= 2 * HORIZON * LEVEL_SINK) return fresh;
            }
            double previous = toRadians(-frame.look().yaw());
            double change = IEEEremainder(toRadians(-aim.yaw()) - previous, 2 * PI);
            // At full cruise speed the last impulse may need a braking
            // component to keep the short glide approach within reach.
            boolean brake = frame.boostLeft() == 1 && frame.velocity().horizontal() > 1.5;
            double turn = brake ? 3 * PI / 4 : PI / 2;
            if (abs(change) <= turn || !turnRoom && !hasTurnRoom(task.target().center(), 2)) return fresh;
            cmd = new Control(1, look(previous + copySign(turn, change), aim.pitch()), Set.of());
        }

        // Repeat the complete check on the current terrain and remaining burn.
        // On failure accept() restores both original observation branches.
        var path = preview ? new ArrayList<Replay.Frame>() : null;
        if (preview) path.add(frame);
        var previousFault = fault;
        boolean contact = contactAhead;
        nominal = alternative = null;
        contactAhead = extended = false;
        proximity = Proximity.CLEAR;
        if (check(current, horizon, 0, horizon, MANEUVER_PITCH, cmd, path)
                && nominal.frame.impact() == null && proximity == Proximity.CLEAR && !contactAhead
                && (!cruise || Double.isFinite(checkedProgress) && checkedProgress >= 0))
            return new Candidate(cmd, preview ? List.copyOf(path) : List.of(),
                    nominal, alternative, false, false);
        fault = previousFault;
        contactAhead = contact;
        return fresh;
    }

    private Decision accept(Candidate c) {
        nominal = c.nominal;
        alternative = c.alternative;
        extended = c.extended;
        return new Decision("PREFIX", c.command, c.preview, steps, seen, c.deferred, null);
    }

    // Both forward maneuvers precede pitch refinement and lateral turns.
    private static int glideDirection(int index, boolean levelFirst) {
        if (index == 0) return 0;
        if (index == 1) return levelFirst ? LEVEL : 1;
        if (index == 2) return levelFirst ? 1 : LEVEL;
        if (index == 3) return REFINE;
        if (index <= LEVEL + 1) return index - 2;
        return index - 1;
    }

    private Decision sustain(boolean preview, boolean ground) {
        steps += endurance.predictionWork(frame.tick());
        boolean request = endurance.needsRocket(frame);
        if ((ground || request) && !stock(frame))
            return failed("ESTIMATE_SPENT", new Evidence("NO_ROCKETS", frame.tick(), null, 0));
        deferred = request && (frame.tick() + 1 < ignitionHoldUntil
                || mayLeaveOwner(frame.velocity().scale(Plan.DELAY)));
        boolean ignite = request && !deferred;
        var cmd = endurance.command(frame, ignite);
        int horizon = ground || ignite
                ? minimumBurn(frame.requested()) + BURN_SPREAD + 8 + (ground ? 1 : 0)
                : HORIZON;
        extended = false;
        proximity = Proximity.CLEAR;
        var points = preview ? new ArrayList<Replay.Frame>() : null;
        if (preview) points.add(frame);
        if (!check(current, horizon, ENDURANCE, horizon, 0, cmd, points)) {
            String reason = fault.result() == Replay.Result.UNKNOWN ? "UNKNOWN"
                    : ground && fault.tick() == 1 ? "JUMP_" + fault.result()
                    : phase() == Endurance.Phase.CLIMB ? "ENDURANCE_CLIMB" : "ENDURANCE_CYCLE";
            return rejected(reason, fault, 1);
        }
        return new Decision("PREFIX", cmd, preview ? List.copyOf(points) : List.of(),
                steps, seen, deferred, null);
    }

    private Decision checkExit(boolean preview) {
        nominal = alternative = null;
        extended = deferred = false;
        proximity = Proximity.CLEAR;
        var points = preview ? new ArrayList<Replay.Frame>() : null;
        if (preview) points.add(frame);
        var cmd = exit.command(frame);
        int horizon = max(HORIZON, exit.fire() - 1 + exit.burn() + CLEARANCE_TICKS - frame.tick());
        if (!check(current, horizon, EXIT, horizon, MANEUVER_PITCH, cmd, points))
            return null;
        return new Decision("PREFIX", cmd, preview ? List.copyOf(points) : List.of(),
                steps, seen, false, null);
    }

    private Decision findExit(boolean preview, int limit, int attempts,
            Replay.Frame first, Replay.Frame unknown) {
        int burn = minimumBurn(0) + BURN_SPREAD;
        var edges = new ArrayDeque<Launch.Exit>();
        for (int delay : new int[] {Launch.Exit.RISE, 0, Launch.Exit.DROP}) {
            var centers = new ArrayDeque<Launch.Exit>();
            int forward = 1;
            while (true) {
                while (centers.isEmpty() && forward <= Launch.Exit.MAX_FORWARD) {
                    var arc = new Launch.Exit(delay, forward++, HORIZON, burn, 0);
                    var scan = arc.scan(map, task.start());
                    steps += scan.steps();
                    if (steps > limit) return rejected("DEPARTURE_BUDGET", first, attempts);
                    if (scan.prefixBlocked()) {
                        forward = Launch.Exit.MAX_FORWARD + 1;
                        break;
                    }
                    for (var sector : scan.sectors()) {
                        centers.add(arc.aim(sector.center()));
                        // Axis-ordered substeps can clip a jamb. Prefer a centered
                        // opening elsewhere before trying either half sector.
                        edges.add(arc.aim(sector.center() - sector.halfWidth() / 2));
                        edges.add(arc.aim(sector.center() + sector.halfWidth() / 2));
                    }
                }
                // Give the lower approach a share of the same budget before
                // spending it on small corrections to an obstructed heading.
                if (centers.isEmpty() && (delay != Launch.Exit.DROP || edges.isEmpty())) break;
                attempts++;
                exit = centers.isEmpty() ? edges.remove() : centers.remove();
                var d = checkExit(preview);
                if (d != null) return d;
                exit = null;
                if (steps > limit) return rejected("DEPARTURE_BUDGET", first, attempts);
                if (fault.result() == Replay.Result.UNKNOWN && unknown == null) unknown = fault;
            }
        }
        // A low tunnel can continue past every pull-up point. Use its
        // initial bearing only for a rehearsed flight to a visible pad.
        if (frame.tick() == 0 && frame.mode() == Mode.GROUND && seen && (trial || trialEstimate != null)
                && maze == null && corridor != null && corridor.landing()) {
            exit = Launch.Exit.lowPass(corridor, frame.position(), HORIZON, burn);
            if (exit != null) {
                // Each onset has one long branch and at most one short
                // suffix for each of the uncertain final impulses.
                int horizon = exit.fire() - 1 + burn + CLEARANCE_TICKS;
                if (steps + 2 * (horizon + BURN_SPREAD * (BURN_SPREAD + CLEARANCE_TICKS)) <= limit) {
                    attempts++;
                    var d = checkExit(preview);
                    if (d != null) {
                        lowPass = true;
                        return d;
                    }
                    if (fault.result() == Replay.Result.UNKNOWN && unknown == null) unknown = fault;
                }
                exit = null;
            }
        }
        return unknown == null
                ? rejected("DEPARTURE_SEARCH", first, attempts)
                : rejected("UNKNOWN", unknown, attempts);
    }

    private record Trial(Estimate estimate, double turns, int coast, boolean lowPass) {
        boolean within(Estimate bound) {
            return estimate.ticks <= bound.ticks && estimate.rockets <= bound.rockets;
        }
    }

    // A slow-flight improvement must not displace the original verification
    // or the turn-smoothing pass. Only this last comparison gets extra work.
    private int trialLimit(Corridor plan) {
        if (visibleLimit != 0) return visibleLimit;
        if (anticipate) return completionLimit(plan);
        return trialEstimate != null && plan != null && plan.tracking == COAST && !anticipate
                ? TRIAL_LIMIT + TRIAL_LIMIT / 4 : TRIAL_LIMIT;
    }

    // Only finish an alternate controller's burn window after both extremes
    // passed. Keep the ordinary search and all airborne decisions on budget.
    private int completionLimit(Corridor plan) {
        return frame.mode() == Mode.GROUND && seen && plan != null && plan.tracking != NORMAL
                ? 2 * TRIAL_LIMIT : TRIAL_LIMIT;
    }

    // Reuse the two successor states already checked for each movement. A
    // trial selects possible observations, never the live player's burn time.
    private Trial simulate(Terrain view, Corridor route, boolean limitTurns, boolean early, int offset) {
        return simulate(view, route, limitTurns, early, offset, trialLimit(route));
    }

    private Trial simulate(Terrain view, Corridor route, boolean limitTurns, boolean early, int offset, int budget) {
        return simulate(view, route, limitTurns, early, offset, budget, false);
    }

    private Trial simulate(Terrain view, Corridor route, boolean limitTurns, boolean early, int offset,
            int budget, boolean mixedBurns) {
        int coast = 0;
        double turns = 0;
        // A passage can first become visible in flight. Keep the real command
        // clock, launch height and remaining inventory for this trial.
        Cruise pilot;
        boolean rolling = visibleLimit != 0 && route != null && route.frontier();
        if (maze != null || rolling || layered
                || route != null && (route.waypoint() || route.frontier() && frame.tick() > 0)) {
            pilot = new Cruise(this, view);
            if (layered) pilot.watchPassage(TRIAL_TICKS);
            else pilot.extending = rolling;
        } else {
            var input = frame.tick() == 0 ? task : remainingTask(frame, remainingRockets(frame), TRIAL_TICKS);
            String order = levels.length() == 1 ? levels : levels.substring(frame.requested());
            pilot = new Cruise(input, view, order, order.length(), null);
        }
        int startTick = pilot.frame.tick(), spent = pilot.frame.requested();
        pilot.trial = true;
        pilot.ascending = ascending;
        pilot.smooth = limitTurns;
        pilot.anticipate = anticipate;
        pilot.correcting = correcting;
        pilot.corridor = route == null ? null : route.copy();
        boolean finalCoast = false;
        Vec lastAim = null;
        boolean slow = false;
        while (pilot.frame.result() == Replay.Result.RUNNING && pilot.frame.tick() - startTick < TRIAL_TICKS
                && steps < budget) {
            var f = pilot.frame;
            if (layered && f.mode() == Mode.GLIDE && pilot.stalledPassage()) return null;
            if (pilot.atMazeExit()) {
                if (f.mode() != Mode.GLIDE || pilot.remainingRockets(f) <= 1) return null;
                return new Trial(new Estimate(f.tick() - startTick, f.requested() - spent, "PREFIX"), turns, coast, pilot.lowPass);
            }
            if (!rolling && maze == null && route != null && (route.reachedSky(view, f.position())
                    || f.tick() - startTick >= HORIZON && pilot.corridor != null
                    && pilot.corridor.nearFrontier(f.position(), 10))) {
                if (route.waypoint() && pilot.remainingRockets(f) <= 1) return null;
                return new Trial(new Estimate(f.tick() - startTick, f.requested() - spent, "PREFIX"), turns, coast, pilot.lowPass);
            }
            var decision = pilot.decide(false);
            // Per-decision limits must match live flight even on a cache hit.
            steps += decision.work() - pilot.reused;
            pilot.reused = 0;
            if (decision.command() == null) return null;
            if (maze != null && f.tick() == 0) mazeLaunched = true;
            // Reserve a quarter of the shared budget for new geometry when
            // repeated burns stall the first guide. Never shorten verification
            // of the alternative or accept an unfinished trial.
            if (stalledTrial && reserveDetour && steps >= TRIAL_LIMIT * 3 / 4) return null;
            if (route != null && f.mode() == Mode.GLIDE && decision.command().actions().contains(IGNITE)
                    && task.target().distance(f.position()) > CRUISE_DISTANCE) {
                var aim = pilot.corridorAim();
                boolean nearby = route.sameReach(lastAim, aim);
                if (slow && nearby) stalledTrial = true;
                slow = nearby;
                lastAim = aim;
            }
            // Squared chord length penalizes abrupt changes, including pitch,
            // without a wrap discontinuity at +/-180 or an inverse cosine.
            if (f.mode() == Mode.GLIDE && task.target().distance(f.position()) > APPROACH_RADIUS) {
                if (f.boostLeft() == 0 && f.velocity().horizontal() < BOOST_SPEED) coast++;
                var a = Physics.prepare(f.look()).sight();
                var b = Physics.prepare(decision.command().look()).sight();
                turns += 2 * (1 - a.x() * b.x() - a.y() * b.y() - a.z() * b.z());
            }
            // connect verified the entire unpowered suffix against this view.
            if (!pilot.arrival.isEmpty())
                return new Trial(new Estimate(pilot.arrivalTick - startTick + pilot.arrival.size(),
                        f.requested() - spent, "PREFIX"), turns, coast, pilot.lowPass);
            // After the last possible impulse the live observer still checks
            // one uncertain tick. The trial must then observe actual burnout.
            // Equal velocities cannot prove which successor was selected.
            if (finalCoast) {
                var burnout = pilot.alternative;
                if (burnout == null || pilot.observe(burnout.frame.velocity()) != burnout.frame) return null;
            } else if (mixedBurns && pilot.frame.requested() > 1) pilot.sample(!early, BURN_SPREAD - offset);
            else pilot.sample(early, offset);
            finalCoast = lowDeparture && canExtendBurn(pilot.frame);
            if (finalCoast) pilot.allowLastImpulse();
        }
        return pilot.frame.result() == Replay.Result.SUCCESS
                ? new Trial(new Estimate(pilot.frame.tick() - startTick, pilot.frame.requested() - spent,
                        "PREFIX"), turns, coast, pilot.lowPass) : null;
    }

    private void sample(boolean early, int offset) {
        boolean onset = early && frame.pending() && frame.awaitingThrust();
        boolean burnout = frame.boostLeft() > 0 && frame.boostLeft() == BURN_SPREAD - offset;
        var next = alternative != null && (onset || burnout)
                ? alternative : nominal;
        observe(next.frame.velocity());
    }

    private boolean toSky(Vec goal) {
        if (!Corridor.belowSurface(map, frame.position(), goal)) return false;
        var view = map.snapshot();
        var missed = new ArrayList<Corridor>();
        for (int stride = Corridor.COARSE; stride >= Corridor.FINE && steps < TRIAL_LIMIT; stride--) {
            var plan = Corridor.escape(view, frame.position(), goal, stride);
            if (plan == null) continue;
            if (flyOut(view, plan)) return true;
            missed.add(plan);
        }
        for (var plan : missed) {
            if (steps >= TRIAL_LIMIT) break;
            if (flyOut(view, plan.follow(CLOSE))) return true;
        }
        if (missed.isEmpty() || steps >= TRIAL_LIMIT) return false;
        var last = Corridor.escape(view, frame.position(), goal, Corridor.CORNER_STEP);
        return last != null && flyOut(view, last.follow(CLOSE));
    }

    private boolean flyOut(Terrain view, Corridor plan) {
        if (!verifiedExit(view, plan)) return false;
        // Tight turns are sensitive to one-tick shifts. Cross both onsets
        // with every duration, skipping the four pairs checked above.
        if (plan.closeTracking()) {
            for (int offset = 0; offset <= BURN_SPREAD; offset++) {
                if (offset != 2 && offset != 0 && simulate(view, plan, false, true, offset) == null) return false;
                if (offset != 9 && offset != BURN_SPREAD && simulate(view, plan, false, false, offset) == null) return false;
            }
        }
        corridor = plan;
        extending = false;
        return true;
    }

    private boolean verifiedExit(Terrain view, Corridor plan) {
        return simulate(view, plan, false, true, 2) != null
                && simulate(view, plan, false, false, 9) != null
                && simulate(view, plan, false, true, 0) != null
                && simulate(view, plan, false, false, BURN_SPREAD) != null;
    }

    // A reachable prefix alone is insufficient when both ends are known.
    // Rehearse the rolling handoff through touchdown on the same snapshot.
    // This estimate must not suppress the live check for a different floor.
    private boolean verifiedRolling(Terrain view, Corridor plan) {
        if (!verifiedExit(view, plan)) return false;
        var route = plan.asFrontier();
        return verifyContinuation(view, route);
    }

    private boolean verifyContinuation(Terrain view, Corridor route) {
        // Ordinary prefixes already passed verifiedExit. On a maze, carry
        // those same short and long burns through every bend to touchdown.
        int ticks = 0, rockets = 0, sampled = 0;
        int[] offsets = maze == null ? new int[] {3, 9, BURN_SPREAD}
                : new int[] {3, 9, BURN_SPREAD, BURN_SPREAD, 0, 4, 2};
        for (int i = 0; i < offsets.length; i++) {
            sampled |= 1 << offsets[i];
            var sample = simulate(view, route, false, i % 2 == 0, offsets[i]);
            if (sample == null || steps > visibleLimit) return false;
            ticks = max(ticks, sample.estimate.ticks);
            rockets = max(rockets, sample.estimate.rockets);
        }
        if (lowDeparture) {
            // The first burn can leave the next attachment inside a turn.
            // Cross opposite onset timings and reject repeated ignitions.
            if (rockets > 2) return false;
            int limit = min(steps + MAZE_LIMIT, 2 * TRIAL_LIMIT);
            // Cover the missing burn lengths and repeat both extremes
            // with the opposite duration and onset on the second rocket.
            for (int offset = 0; offset <= BURN_SPREAD; offset++) {
                if (offset > 0 && offset < BURN_SPREAD && (sampled & (1 << offset)) != 0) continue;
                boolean early = offset % 2 == 1;
                var sample = simulate(view, route, false, early, offset, limit, true);
                if (sample == null || steps > limit || sample.estimate.rockets > 2) return false;
                ticks = max(ticks, sample.estimate.ticks);
                rockets = max(rockets, sample.estimate.rockets);
            }
        }
        // Include a reserve in the launch estimate for an unsampled burn
        // that reaches the next turn with a different velocity.
        if (rockets >= remainingRockets(frame)) return false;
        visibleEstimate = new Estimate(ticks, rockets + 1, "PREFIX");
        return true;
    }

    private boolean visibleExit(Terrain view, Vec goal, Corridor reverse, Corridor route) {
        if (frame.tick() != 0 || frame.mode() != Mode.GROUND || triedVisibleExit
                || startDistance < SeedRoute.MIN_DISTANCE || startDistance > Corridor.RANGE
                || remainingRockets(frame) < 3
                || !Corridor.enclosed(view, frame.position(), goal, startDistance, true, true)) return false;
        triedVisibleExit = true;
        layered = ascending = false;
        // Let the departure settle before a visible target replaces the
        // verified prefix. Use the same handoff time in trials and in flight.
        nextExtension = 2 * EXTENSION_INTERVAL;
        visibleLimit = min(steps, TRIAL_LIMIT) + VISIBLE_LIMIT;
        try {
            Corridor previous = null;
            for (var guide : new Corridor[] {reverse, route}) {
                if (guide == null || steps >= visibleLimit) continue;
                var prefix = guide.prefix(view, goal);
                if (prefix == null || prefix.samePath(previous)) continue;
                if (verifiedRolling(view, prefix)) {
                    corridor = prefix.asFrontier();
                    break;
                }
                previous = prefix;
            }
            if (corridor == null && steps < visibleLimit) corridor = suggested(true);
            if (corridor == null) {
                canTryVisibleHint = steps < visibleLimit;
                return false;
            }
            extending = lateral = true;
            return true;
        } finally {
            visibleLimit = 0;
        }
    }

    private double bestTurns = Double.POSITIVE_INFINITY;
    private boolean stalledTrial, reserveDetour;
    private int slowTicks;

    private boolean acceptable(Trial sample) {
        // Each alternative timing must improve on the original pair's mean
        // turn cost without increasing either estimated resource maximum.
        return sample != null && (!anticipate || sample.within(trialEstimate) && sample.turns * 2 < bestTurns);
    }

    private boolean verify(Terrain view, Corridor plan, boolean limitTurns) {
        return verify(view, plan, limitTurns, correcting);
    }

    private boolean verify(Terrain view, Corridor plan, boolean limitTurns, boolean checkMiddle) {
        if (steps >= trialLimit(plan)) return false;
        // Include both endpoints of the burn window. Interior expiries and
        // subsequent rockets still need independent rolling checks.
        var a = simulate(view, plan, limitTurns, true, 0);
        if (!acceptable(a)) return false;
        var b = stock(frame) ? simulate(view, plan, limitTurns, false, BURN_SPREAD) : a;
        if (!acceptable(b)) return false;
        // On a steep return to a shaft, the braking aim can cross the
        // centerline repeatedly. Compare a half-tick more glide damping
        // before committing the remaining budget to all interior burns.
        if (trialEstimate == null && ascending && plan != null && plan.tracking == CLOSE
                && frame.mode() == Mode.GROUND && remainingRockets(frame) > 1
                && min(a.turns, b.turns) >= TURN_COST && min(a.coast, b.coast) >= 2 * HORIZON) {
            var damped = plan.follow(DAMPED);
            int limit = completionLimit(plan);
            var early = simulate(view, damped, limitTurns, true, 0, limit);
            if (early != null && early.within(a.estimate)) {
                var late = simulate(view, damped, limitTurns, false, BURN_SPREAD, limit);
                if (late != null && late.within(b.estimate)
                        && early.turns + late.turns + TURN_COST < a.turns + b.turns) {
                    plan = damped;
                    a = early;
                    b = late;
                }
            }
        }
        int ticks = max(a.estimate.ticks, b.estimate.ticks);
        int rockets = max(a.estimate.rockets, b.estimate.rockets);
        int slow = max(a.coast, b.coast);
        // A last-rocket climb cannot retry a missed opening. Cross both
        // onsets with every duration. Otherwise test the middle first and
        // cover the rest once for a route rescued by another controller.
        boolean lastClimb = ascending && remainingRockets(frame) == 1;
        // Releasing a low pass into a turn depends on the number of
        // remaining impulses. Check each duration on the same launch.
        if (a.lowPass != b.lowPass) return false;
        boolean retry = a.lowPass || trialEstimate == null && plan != null && plan.tracking != NORMAL;
        if ((checkMiddle || ascending || layered || retry) && stock(frame)) {
            int extra = lastClimb ? 2 * BURN_SPREAD : retry ? BURN_SPREAD + 1 : 2;
            for (int i = 0; i < extra; i++) {
                boolean early = i % 2 == 0;
                int offset;
                if (lastClimb) {
                    // Early/shortest and late/longest were already tested.
                    offset = i / 2 + (early ? 1 : 0);
                } else if (i < 2) offset = BURN_SPREAD / 2 + i;
                else {
                    offset = i - 1;
                    if (offset == BURN_SPREAD / 2 || offset == BURN_SPREAD / 2 + 1) continue;
                    early = offset % 2 == 0;
                }
                int limit = retry ? completionLimit(plan) : trialLimit(plan);
                var sample = simulate(view, plan, limitTurns, early, offset, limit);
                if (!acceptable(sample) || sample.lowPass != a.lowPass) return false;
                ticks = max(ticks, sample.estimate.ticks);
                rockets = max(rockets, sample.estimate.rockets);
                slow = max(slow, sample.coast);
            }
        }
        double cost = a.turns + b.turns;
        boolean faster = plan != null && plan.tracking == COAST && trialEstimate != null && !anticipate;
        boolean improve = faster
                ? ticks + HORIZON <= trialEstimate.ticks && rockets <= trialEstimate.rockets
                        && slow * 2 <= slowTicks && cost <= bestTurns
                : cost < bestTurns;
        if (improve) {
            slowTicks = slow;
            bestTurns = cost;
            trialEstimate = new Estimate(ticks, rockets, "PREFIX");
            corridor = plan;
            smooth = limitTurns;
        }
        // Stop early below the cost of six right-angle turns across both trials.
        return bestTurns < TURN_COST;
    }

    private void tryGentlerPath(Terrain view, Vec goal, Corridor route, Corridor reverse) {
        if (trialEstimate != null || steps >= TRIAL_LIMIT || route == null && reverse == null
                || route != null && route.straight()) return;
        var a = Corridor.search(view, frame, goal, false, true);
        if (a != null && !a.samePath(route) && !a.samePath(reverse)) verify(view, a, true, true);
        if (trialEstimate != null || steps >= TRIAL_LIMIT) return;
        var b = Corridor.search(view, frame, goal, true, true);
        if (b != null && !b.samePath(route) && !b.samePath(reverse) && !b.samePath(a)) {
            verify(view, b, true, true);
            if (trialEstimate == null) verify(view, b.follow(COAST), true, true);
        }
    }

    private boolean preflight(Vec goal) {
        var view = map.snapshot();
        refusalLimit = TRIAL_LIMIT;
        stalledTrial = false;
        if (layered) {
            var passage = Corridor.detour(view, frame, goal);
            if (passage != null) {
                verify(view, passage, true, true);
                if (trialEstimate == null) verify(view, passage, false, true);
                if (trialEstimate != null) return true;
                if (steps >= TRIAL_LIMIT) return recoverDeparture(view, goal, null, null);
            }
        }
        var route = Corridor.search(view, frame, goal, false, false);
        boolean direct = route != null && route.straight();
        if (direct && verify(view, null, false)) return true;
        reserveDetour = true;
        if (route != null && verify(view, route, true)) {
            reserveDetour = false;
            return true;
        }
        var reverse = steps >= TRIAL_LIMIT ? null : Corridor.search(view, frame, goal, true, false);
        if (reverse != null && !(direct && reverse.straight())) verify(view, reverse, true);
        // Only a failed preflight can trigger another search. At a stalled
        // bend try new geometry first, otherwise keep the usual retries first.
        reserveDetour = false;
        boolean detourFirst = stalledTrial;
        if (detourFirst) tryGentlerPath(view, goal, route, reverse);
        // A missed turn or a grid miss does not rule out the unrestricted controller.
        if (trialEstimate == null && route != null) verify(view, route, false);
        if (trialEstimate == null && !direct) verify(view, null, false);
        if (trialEstimate == null && reverse != null) verify(view, reverse, false);
        // Preserve a verified flight. Only spend leftover trial work on a
        // controller that can deviate briefly, then intercept the guide.
        if (trialEstimate == null && steps < TRIAL_LIMIT) {
            correcting = true;
            if (route != null) verify(view, route, true);
            if (trialEstimate == null && reverse != null && !direct) verify(view, reverse, true);
            correcting = trialEstimate != null;
        }
        if (!detourFirst) tryGentlerPath(view, goal, route, reverse);
        if (trialEstimate == null && steps < TRIAL_LIMIT) {
            if (route != null) verify(view, route.follow(CLOSE), false, true);
            if (trialEstimate == null && reverse != null && !direct) verify(view, reverse.follow(CLOSE), false, true);
        }
        // Spend only remaining work on improving a verified, high-turn route.
        // Failed trials leave the original guide and controller intact.
        if (trialEstimate != null && corridor != null && bestTurns >= TURN_COST && steps < completionLimit(corridor)) {
            double original = bestTurns;
            anticipate = true;
            verify(view, corridor, false, true);
            anticipate = bestTurns < original;
        }
        if (smooth && !anticipate && corridor != null && corridor.tracking == NORMAL
                && slowTicks >= 3 * HORIZON) {
            verify(view, corridor.follow(COAST), true, true);
        }
        return trialEstimate != null || recoverDeparture(view, goal, reverse, route);
    }

    // Rebuild the failed search on a common 3D lattice. Only geometry is
    // retained across legs. Controls are always derived from the current frame.
    private boolean recoverDeparture(Terrain view, Vec goal, Corridor reverse, Corridor route) {
        if (visibleExit(view, goal, reverse, route)) return true;
        if (frame.tick() != 0 || frame.mode() != Mode.GROUND || !seen
                || startDistance < 56 || startDistance > 2 * Corridor.RANGE || remainingRockets(frame) < 3
                || !Corridor.enclosed(view, frame.position(), goal, startDistance, true, true)) return false;
        return launchMaze(view, Corridor.mazeApproach(view, goal), false) || searchEntry(view);
    }

    // Reserve a live command check and charge both search and independent
    // branch replay. Longer trips can still try the ordinary rolling launch.
    private boolean searchEntry(Terrain view) {
        int limit = min(steps + ENTRY_LIMIT, 2 * TRIAL_LIMIT - SEARCH_LIMIT);
        if (triedEntry || trial || predicting || recovering || endurance != null
                || startDistance > Corridor.RANGE || !frame.velocity().equals(Vec.ZERO)
                || frame.boostLeft() != 0 || levels.charAt(0) != '1' || steps >= limit) return false;
        triedEntry = true;
        var search = EntrySearch.solve(task, view, limit - steps);
        // Keep cumulative work for accounting, but diagnose each phase against its own budget.
        if (steps < TRIAL_LIMIT) refusalLimit = search.exhausted() ? steps + search.steps() : limit;
        steps += search.steps();
        if (search.paths().isEmpty()) return false;
        var checked = EntryFlight.compile(task, view, search.paths(), limit - steps);
        steps += checked.steps();
        if (checked.flight() == null || checked.flight().ticks() > explorationTicks()) return false;
        entry = checked.flight();
        visibleEstimate = new Estimate(entry.ticks(), 1, "PREFIX");
        extending = layered = ascending = false;
        corridor = null;
        return true;
    }

    private Next liveState(EntryFlight.State state) {
        return new Next(state.world().fork(map), state.frame(), state.lead());
    }

    private Decision flyEntry(boolean preview) {
        var cmd = entry.next();
        if (!seen || cmd == null || cmd.actions().contains(IGNITE) && !canIgnite(frame))
            return failed("ROUTE_SEARCH", null);
        // On both launch ticks cover the entire burn, including delayed
        // attachment, the possible removal impulse, and the clearance tail.
        int horizon = frame.requested() == 0 ? 2 + Plan.DELAY + EntrySearch.LONGEST + CLEARANCE_TICKS
                : HORIZON;
        var check = entry.check(map, horizon, preview);
        steps += check.steps();
        if (!check.accepted()) return failed("ROUTE_SEARCH", null);
        nominal = liveState(entry.usual());
        if (entry.other() != null) alternative = liveState(entry.other());
        // An unexpected early loss is an observation hypothesis only.
        // It has no verified continuation in this tree.
        else if (frame.boostLeft() > 0) alternative = advance(current, cmd, Burn.END);
        return new Decision("PREFIX", cmd, check.preview(), steps, true, false, null);
    }

    private boolean launchMaze(Terrain view, Vec aim, boolean frontier) {
        if (steps >= 2 * TRIAL_LIMIT) return false;
        var start = frame.position().withY(frame.position().y() + 2.5);
        var points = Maze.find(view, start, aim, !frontier);
        if (points.isEmpty()) return false;
        mazeFrontier = frontier;
        lowDeparture = mazeLaunched = false;
        layered = ascending = false;
        visibleLimit = min(steps + MAZE_LIMIT, TRIAL_LIMIT * 2);
        try {
            var powered = aim.y() < start.y() ? DIVE : THRUST;
            var modes = frontier ? List.of(NORMAL, CLOSE) : List.of(NORMAL, CLOSE, powered);
            if (tryMaze(view, points, modes)) return true;
            // A flyable bend may need more room than the swept centerline.
            // Spend only the remaining trial work, with the same landing proof.
            if (!frontier && steps < visibleLimit) {
                var geometry = Maze.smoother(view);
                var previous = List.<Vec>of();
                var climb = List.<Vec>of();
                for (var scale : Maze.Scale.values()) {
                    if (steps >= visibleLimit) break;
                    var centered = geometry.smooth(points, scale);
                    if (centered.isEmpty() || centered.equals(previous)) continue;
                    if (tryMaze(view, centered, List.of(powered))) return true;
                    if (scale == Maze.Scale.BROAD && steps < visibleLimit) {
                        if (powered == DIVE && verifyLowDeparture(view, centered)) return true;
                        if (task.target().center().y() > start.y() + 8 && !maze.last()) climb = centered;
                    }
                    previous = centered;
                }
                if (powered == THRUST && steps < visibleLimit) {
                    var gates = Maze.gates(view, points);
                    if (!gates.isEmpty() && tryMaze(view, gates, List.of(THRUST))) return true;
                }
                if (!climb.isEmpty() && steps < visibleLimit) {
                    // Track the entrance closely, then take a longer lead up
                    // the shaft from the actual handoff state.
                    ascending = true;
                    if (tryMaze(view, climb, List.of(DIVE))) return true;
                    ascending = false;
                }
            }
            maze = null;
            mazeFrontier = false;
            return false;
        } finally {
            visibleLimit = 0;
        }
    }

    // Reuse the whole-flight proof, including its remaining work allowance.
    // A short flight to an unobserved frontier cannot authorize this launch.
    private boolean verifyLowDeparture(Terrain view, List<Vec> points) {
        // Changing the launch cannot safely fix a later lost approach.
        if (mazeLaunched || recovering || frame.tick() != 0 || frame.mode() != Mode.GROUND || !seen || mazeFrontier
                || task.target().center().y() >= frame.position().y()) return false;
        lowDeparture = true;
        if (tryMaze(view, points, List.of(DIVE))) return true;
        lowDeparture = false;
        return false;
    }

    private boolean tryMaze(Terrain view, List<Vec> points, List<Corridor.Tracking> modes) {
        maze = new MazeRoute(points);
        var path = maze.next(view, points.getFirst());
        for (var tracking : modes) {
            if (path.isEmpty() || steps >= visibleLimit) break;
            var leg = Corridor.trail(path, maze.last() && !mazeFrontier).follow(tracking);
            // Only an unobserved destination may use a local exit as its proof.
            if (mazeFrontier ? verifiedExit(view, leg) : verifyContinuation(view, leg)) {
                corridor = leg;
                extending = false;
                return true;
            }
        }
        return false;
    }

    private boolean atMazeExit() {
        return maze != null && mazeFrontier && maze.last() && corridor.nearFrontier(frame.position(), 10);
    }

    private boolean advanceMaze() {
        // Never treat the departure snapshot as authority to cross an
        // edited or unloaded bend. The motion horizon also runs every tick.
        if (frame.tick() % 6 == 0 && !corridor.clearAhead(map, frame.position())) return false;
        if (maze.last() || !corridor.nearFrontier(frame.position(), HORIZON)) return true;
        var path = maze.next(map, frame.position());
        if (path.isEmpty()) return false;
        corridor = Corridor.trail(path, maze.last() && !mazeFrontier).follow(ascending ? THRUST : corridor.tracking);
        return true;
    }

    private boolean thrustTimedOut() {
        return lateTicks > 0 && lateTicks + Plan.DELAY - 1 >= MAX_ONSET_DELAY;
    }

    private void watchPassage(int ticks) {
        bestRemaining = Double.POSITIVE_INFINITY;
        lastAdvance = frame.tick();
        passageDeadline = min(task.limits().ticks(), frame.tick() + ticks + 2 * HORIZON);
    }

    // After early loss of thrust, the next command can ignite on the
    // last tick of the hold. Recheck the passage before that command.
    private boolean passageReady() {
        return !awaitingCoast() || canIgnite(frame);
    }

    // Follow progress through the entrance, not the bearing to the pad: the
    // first leg of a switchback often points away from the destination.
    private boolean stalledPassage() {
        if (frame.tick() > passageDeadline) return passageReady();
        if (corridor == null) return false;
        double left = corridor.remaining(frame.position());
        if (left <= bestRemaining - 1) {
            bestRemaining = left;
            lastAdvance = frame.tick();
        }
        // Climbing out through an offset opening can require a full burn
        // to turn and gain altitude before advancing along the guide.
        int window = (ascending ? 3 : 2) * HORIZON;
        return left > APPROACH_RADIUS && frame.tick() - lastAdvance >= window && passageReady();
    }

    private Decision checkPassage(Vec goal) {
        if (layered) {
            boolean stalled = stalledPassage();
            if (!stalled && (!passageReady() || corridor == null || !corridor.blocked(map, frame.position())))
                return null;
            // A new obstruction or an unsampled burn can invalidate the
            // selected entrance. Allow one new proof, never a loop of retries.
            if (passageRetried) return failed("CORRIDOR_VERTICAL_STALLED", null);
            passageRetried = true;
            trialEstimate = null;
            bestTurns = Double.POSITIVE_INFINITY;
            smooth = correcting = anticipate = false;
        }
        layered = true;
        ascending = goal.y() > frame.position().y();
        extending = false;
        corridor = null;
        ceiling = Double.POSITIVE_INFINITY;
        if (!preflight(goal)) {
            layered = false;
            if (passageRetried) return failed("CORRIDOR_VERTICAL_STALLED", null);
            return failed(steps >= refusalLimit ? "CORRIDOR_VERTICAL_BUDGET" : "CORRIDOR_VERTICAL_SEARCH", null);
        }
        if (layered) watchPassage(trialEstimate.ticks());
        return null;
    }

    public Decision decide(boolean preview) {
        return decide(preview, false);
    }

    public boolean seekAlternate() {
        return seekAlternate;
    }

    private enum Outlook { LANDING, BLOCKED, SLIDING, BUDGET, UNCERTAIN }

    private void rejoin(Corridor route) {
        maze = null;
        lowDeparture = false;
        if (layered) {
            // A replacement forecast and an obstruction share one retry.
            // Repeated changes of guide must never renew the clock.
            passageRetried = true;
            watchPassage(TRIAL_TICKS);
        }
        corridor = route;
        extending = anticipate = correcting = false;
        smooth = true;
        ascending = frame.position().y() < task.target().center().y();
    }

    // An unpowered forecast ends at the next request.
    private Outlook forecast(Terrain view, Corridor route, Control expected, boolean powered,
            boolean early, int offset) {
        int limit = !powered ? FORECAST_LIMIT / 2 : route == null ? FORECAST_LIMIT * 2 : FORECAST_LIMIT;
        return forecast(view, route, expected, powered, early, offset, limit, powered ? TRIAL_TICKS : 3 * HORIZON);
    }

    private Outlook forecast(Terrain view, Corridor route, Control expected, boolean powered,
            boolean early, int offset, int limit, int horizon) {
        var pilot = new Cruise(this, view);
        if (route != null) pilot.rejoin(route.copy());
        while (pilot.frame.tick() - frame.tick() < horizon && forecastWork < limit) {
            if (layered && route != null && pilot.stalledPassage()) return Outlook.BLOCKED;
            var d = pilot.select(false, false);
            forecastWork += d.work() - pilot.reused;
            pilot.reused = 0;
            if (pilot.frame == frame && expected != null && !expected.equals(d.command()))
                return Outlook.UNCERTAIN;
            if (d.command() == null)
                return switch (d.status()) {
                    case "ROUTE_SEARCH" -> Outlook.BLOCKED;
                    case "SLIDE" -> Outlook.SLIDING;
                    default -> Outlook.UNCERTAIN;
                };
            if (!pilot.arrival.isEmpty()) return Outlook.LANDING;
            if (!powered && d.command().actions().contains(IGNITE)) break;
            pilot.sample(early, offset);
            if (pilot.frame.result() == Replay.Result.SUCCESS) return Outlook.LANDING;
        }
        return forecastWork >= limit ? Outlook.BUDGET : Outlook.UNCERTAIN;
    }

    // Before a retreat from a provisional exit, check the newly visible
    // floor and its connections while an unpowered diversion is still possible.
    private boolean strandedAtExit(Control command) {
        if (!mazeFrontier) return false;
        // After handoff the last leg is gone, but its replacement may still be missing.
        if (maze != null ? !maze.last() : !extending || corridor != null) return false;
        var p = frame.position();
        var goal = task.target().center();
        var frontier = maze == null ? p : corridor.endpoint();
        var heading = Physics.prepare(command.look()).sight();
        if (Guidance.dot(heading, goal.add(p.scale(-1))) >= 0
                || maze != null && Guidance.dot(heading, frontier.add(p.scale(-1))) >= 0
                || !Corridor.separated(map, p, goal)) return false;
        var view = map.snapshot();
        return Corridor.search(view, frame, goal, false, false) == null
                && Corridor.search(view, frame, goal, true, false) == null
                && Corridor.detour(view, frame, goal) == null
                && Maze.find(view, frontier, Corridor.mazeApproach(view, goal), false).isEmpty();
    }

    // Leave room for the final forecast step and for checking the new
    // live command. Never renew the allowance between thrust timings.
    private boolean landingTrials(Terrain view, Corridor route, Control expected, int... offsets) {
        int limit = FORECAST_LIMIT - 3 * SEARCH_LIMIT / 2;
        for (int i = 0; i < offsets.length; i++) {
            if (forecast(view, route, expected, true, i % 2 == 0, offsets[i], limit, TRIAL_TICKS) != Outlook.LANDING
                    || forecastWork > limit) return false;
        }
        return true;
    }

    // The same safe ignition can return to the same bend after burnout.
    // Search from the observed position, keeping the old command and both
    // successors intact until a different first move proves a full landing.
    private Decision retryLoop(Decision d, boolean preview) {
        retryAfter = frame.tick() + 3 * HORIZON;
        var view = map.snapshot();
        var route = Corridor.search(view, frame, task.target().center(), false, false);
        if (route == null || route.samePath(corridor)) return d;
        var pilot = new Cruise(this, view);
        pilot.rejoin(route.copy());
        var proposal = pilot.select(false, false);
        forecastWork = proposal.work() - pilot.reused;
        var expected = proposal.command();
        if (expected != null && !expected.equals(d.command())
                && landingTrials(view, route, expected, 0, BURN_SPREAD, BURN_SPREAD / 2)) {
            rejoin(route);
            forecastWork += d.work();
            d = select(preview, false);
        }
        return new Decision(d.status(), d.command(), d.preview(), d.work() + forecastWork,
                d.targetKnown(), d.ignitionDeferred(), d.evidence());
    }

    // A safe open-loop burn can still be overturned by the next observation.
    // The first response is shared by both possible ignition delays.
    private boolean reversesAfterRequest(Terrain view, Control command) {
        var pilot = new Cruise(this, view);
        var start = pilot.select(false, false);
        forecastWork += start.work() - pilot.reused;
        pilot.reused = 0;
        if (!command.equals(start.command())) return false;
        pilot.sample(false, 0);
        var next = pilot.select(false, false);
        forecastWork += next.work() - pilot.reused;
        if (next.command() == null) return false;
        var requested = Physics.prepare(command.look()).sight();
        var response = Physics.prepare(next.command().look()).sight();
        return Guidance.dot(requested, response) < -.5;
    }

    // Try coasting past the bend before spending the impulse. Select on
    // a fork of the live map so that a failed experiment leaves the checked
    // command intact and the accepted successor observes later terrain edits.
    private Decision settleClimb(Decision d, boolean preview) {
        var view = map.snapshot();
        forecastWork = 0;
        if (reversesAfterRequest(view, d.command())) {
            int previous = settleUntil;
            settleUntil = frame.tick() + Plan.DELAY + 1;
            var pilot = new Cruise(this, map);
            var glide = pilot.select(preview, false);
            forecastWork += glide.work() - pilot.reused;
            var expected = glide.command();
            if (expected != null && expected.actions().isEmpty() && pilot.nominal.frame.impact() == null
                    && landingTrials(view, null, expected, 0, BURN_SPREAD, BURN_SPREAD / 2, BURN_SPREAD / 2 + 1)) {
                nominal = pilot.nominal;
                alternative = pilot.alternative;
                extended = pilot.extended;
                return new Decision(glide.status(), expected, glide.preview(), d.work() + forecastWork,
                        glide.targetKnown(), glide.ignitionDeferred(), glide.evidence());
            }
            settleUntil = previous;
        }
        return new Decision(d.status(), d.command(), d.preview(), d.work() + forecastWork,
                d.targetKnown(), d.ignitionDeferred(), d.evidence());
    }

    // When the projected position just crosses a short descending
    // guide, its near-zero horizontal remainder can reverse yaw by 180
    // degrees. Finish one tick of braking, then let guidance turn again.
    private Decision coastThroughBend(Decision d, boolean preview) {
        if (maze == null || mazeFrontier || corridor == null || corridor.tracking != DIVE
                || trial || predicting || recovering || frame.tick() < nextBrake || remainingRockets(frame) <= 1
                || !d.command().actions().isEmpty() || d.work() + HORIZON > SEARCH_LIMIT
                || task.target().distance(frame.position()) <= APPROACH_RADIUS) return d;
        var v = frame.velocity();
        var before = frame.look();
        var after = d.command().look();
        if (before.pitch() < 0 || after.pitch() < 0 || v.horizontal() >= BOOST_SPEED
                || v.horizontal() <= .55 || Guidance.dot(Physics.prepare(before).sight(), v.withY(0)) >= 0
                || Guidance.dot(Physics.prepare(before).sight(), Physics.prepare(after).sight()) > -.5) return d;
        var aim = corridorAim();
        if (aim == null || aim.add(frame.position().scale(-1)).add(v.scale(-GLIDE_LEAD)).horizontal() > MARGIN)
            return d;
        var pilot = new Cruise(this, map);
        pilot.predicting = false;
        pilot.proximity = Proximity.CLEAR;
        var cmd = new Control(1, new Physics.Look(before.yaw(), after.pitch()), Set.of());
        var path = preview ? new ArrayList<Replay.Frame>() : null;
        if (preview) path.add(frame);
        if (pilot.check(pilot.current, HORIZON, 0, HORIZON, MANEUVER_PITCH, cmd, path)
                && pilot.proximity == Proximity.CLEAR && !pilot.contactAhead
                && pilot.nominal.frame.impact() == null && pilot.checkedProgress > 0) {
            nominal = pilot.nominal;
            alternative = pilot.alternative;
            extended = false;
            nextBrake = frame.tick() + HORIZON;
            return new Decision("PREFIX", cmd, preview ? List.copyOf(path) : List.of(),
                    d.work() + pilot.steps, seen, d.ignitionDeferred(), null);
        }
        return new Decision(d.status(), d.command(), d.preview(), d.work() + pilot.steps,
                d.targetKnown(), d.ignitionDeferred(), d.evidence());
    }

    // A clear open-loop burn may leave no executable next turn. Before
    // the earliest burnout all durations share one prefix per onset.
    private Decision checkIgnition(Decision d, boolean preview) {
        // Forecasts do not carry a live rolling burn guide. Never veto
        // such a guided entrance on the evidence of an unguided turn.
        if (frame.requested() == 0 || task.start().mode() != Mode.GROUND || trial || predicting || recovering
                || burnGuide != null || maze != null || layered || exploring() || trialEstimate != null
                || d.work() >= FORECAST_LIMIT / 2 || Corridor.roof(map, frame.position()) == 0) return d;
        var view = map.snapshot();
        forecastWork = d.work();
        for (int lag = 1; lag <= Plan.DELAY; lag++) {
            int horizon = 1 + lag + minimumBurn(frame.requested());
            var result = forecast(view, null, d.command(), true, lag == 1, 0, FORECAST_LIMIT / 2, horizon);
            if (result != Outlook.BLOCKED || forecastWork >= FORECAST_LIMIT / 2)
                return new Decision(d.status(), d.command(), d.preview(), forecastWork,
                        d.targetKnown(), d.ignitionDeferred(), d.evidence());
        }

        // Try the original pad first. Install only an entire verified glide
        // and recheck its first command against the live terrain.
        if (seen && frame.position().y() > task.target().center().y()) {
            var local = approachTask(frame);
            var proof = Reachability.smooth(local, (FORECAST_LIMIT - forecastWork) / 2, view);
            forecastWork += proof.cost();
            if (proof.path() == null) {
                proof = Reachability.close(local, FORECAST_LIMIT - forecastWork - HORIZON, view, true);
                forecastWork += proof.cost();
            }
            if (proof.path() != null) {
                var pilot = new Cruise(this, map);
                pilot.arrival = Plan.expand(proof.path());
                pilot.arrivalTick = frame.tick();
                var glide = pilot.select(preview, false);
                forecastWork += glide.work();
                if (glide.command() != null && glide.command().actions().isEmpty()) {
                    arrival = pilot.arrival;
                    arrivalTick = pilot.arrivalTick;
                    nominal = pilot.nominal;
                    alternative = pilot.alternative;
                    extended = false;
                    return new Decision(glide.status(), glide.command(), glide.preview(), forecastWork,
                            seen, false, null);
                }
            }
        }
        // A failed diversion must leave the checked command and both
        // successors intact. An unverified coast is not a safe substitute.
        seekAlternate = true;
        return new Decision(d.status(), d.command(), d.preview(), forecastWork,
                d.targetKnown(), d.ignitionDeferred(), d.evidence());
    }

    private Decision monitor(Decision d, boolean preview) {
        if (d.command() == null || frame.mode() != Mode.GLIDE || awaitingCoast()
                || !arrival.isEmpty() || exit != null || endurance != null || !stock(frame)) return d;
        if (!seen) return d.command().actions().contains(IGNITE) ? checkIgnition(d, preview) : d;
        d = coastThroughBend(d, preview);
        boolean ignite = d.command().actions().contains(IGNITE);
        boolean covered = corridor != null || extending || trialEstimate != null || Double.isFinite(ceiling);
        // A previously verified passage can close. Check the glide while
        // there is still room to land, even before the last ignition is due.
        boolean reserve = covered && remainingRockets(frame) == 1;
        boolean last = ignite && reserve;
        // Keep the verified escape command if no alternate can be proven.
        if (ignite && frame.slowFallingTicks() > 0 && loops != null
                && loops.stalledAbove(frame, task.target()) && Corridor.roof(map, task.target().center()) > 0) {
            // Try a verified alternate before spending another rocket above the same obstruction.
            seekAlternate = true;
            return d;
        }
        if (ignite && !last && strandedAtExit(d.command())) seekAlternate = true;
        if (ignite && !reserve && !seekAlternate && !extending && !layered && maze == null
                && corridor != null && corridor.landing() && frame.tick() >= retryAfter && loops != null
                && task.target().distance(frame.position()) > CRUISE_DISTANCE
                && loops.repeated(frame, task.target().center(), corridorAim(), d.command()))
            return retryLoop(d, preview);
        if (ignite && !last && !seekAlternate && !trial && !predicting && !recovering
                && (settleUntil == 0 || frame.tick() >= settleUntil + HORIZON)
                && smooth && !anticipate && maze == null && !extending && !layered && !exploring()
                && corridor != null && corridor.landing() && task.target().distance(frame.position()) > CRUISE_DISTANCE
                && frame.velocity().y() > 0 && d.command().look().pitch() < 0
                && Guidance.dot(Physics.prepare(d.command().look()).sight(),
                        task.target().center().add(frame.position().scale(-1))) > 0)
            return settleClimb(d, preview);
        if (ignite && !last && !seekAlternate) return checkIgnition(d, preview);
        boolean rolling = (extending || reserve)
                && (checkedBurn != frame.requested() || frame.tick() >= nextForecast);
        if (!last && (ignite || !rolling && (!contactAhead || brakeEarly))) return d;

        checkedBurn = frame.requested();
        nextForecast = frame.tick() + 2 * HORIZON;
        forecastWork = 0;
        var view = map.snapshot();
        // A newly loaded route can turn back out of sight of the destination.
        // While it is still visible, check whether the last rocket can finish
        // that detour. Keep the local command if no safe diversion exists.
        boolean retreat = reserve && extending && corridor != null && (rolling || last)
                && corridor.retreats(frame.position(), task.target().center());
        var ahead = forecast(view, null, d.command(), last || retreat, true, 0);
        if (retreat && ahead != Outlook.LANDING) {
            ahead = forecast(view, null, d.command(), true, false, BURN_SPREAD);
            seekAlternate = ahead != Outlook.LANDING;
        } else if (!ignite && ahead == Outlook.SLIDING && !brakeEarly) {
            // Only demand earlier braking if the closed-loop glide also fails.
            brakeEarly = true;
            forecastWork += d.work();
            d = select(preview, false);
            last = reserve && d.command() != null
                    && d.command().actions().contains(IGNITE);
            if (last) ahead = forecast(view, null, d.command(), true, true, 0);
        }
        if (!seekAlternate && (last || rolling) && ahead == Outlook.BLOCKED) {
            d = reconsider(d, preview, view, last);
        }
        return new Decision(d.status(), d.command(), d.preview(), d.work() + forecastWork,
                d.targetKnown(), d.ignitionDeferred(), d.evidence());
    }

    private Decision reconsider(Decision d, boolean preview, Terrain view, boolean last) {
        // Require agreement on both extremes before withholding the final
        // rocket. When a passage exists also test the two middle timings.
        // A missing observation or exhausted forecast never vetoes a command.
        if (last && forecast(view, null, d.command(), true, false, BURN_SPREAD) != Outlook.BLOCKED)
            return d;
        var guide = Corridor.search(view, frame, task.target().center(), false, false);
        if (guide != null) {
            if (last) {
                var middle = forecast(view, null, d.command(), true, true, BURN_SPREAD / 2);
                if (middle == Outlook.BLOCKED)
                    middle = forecast(view, null, d.command(), true, false, BURN_SPREAD / 2 + 1);
                if (middle != Outlook.BLOCKED) {
                    // Both extremes failed. If the shared budget runs out,
                    // prefer a proven diversion, keeping the checked local
                    // command available if no such landing exists.
                    seekAlternate = middle == Outlook.BUDGET;
                    return d;
                }
            }
            if (layered && passageRetried) return failed("CORRIDOR_VERTICAL_STALLED", null);
            int spent = forecastWork;
            forecastWork = 0;
            boolean verified = forecast(view, guide, null, true, true, 0) == Outlook.LANDING
                    && forecast(view, guide, null, true, false, BURN_SPREAD) == Outlook.LANDING;
            forecastWork += spent;
            if (verified) {
                rejoin(guide);
                forecastWork += d.work();
                return select(preview, false);
            }
        }
        if (last) return failed("ROCKET_RESERVE", null);
        if (frame.tick() == 0) return failed("CORRIDOR_SEARCH", null);
        // Keep the local continuation unless the live client can verify a
        // complete diversion now. There is no pending ignition on this path.
        seekAlternate = true;
        return d;
    }

    public Decision decide(boolean preview, boolean wholeRoute) {
        livePush = null;
        passageStatus = null;
        boostProbe = null;
        seekAlternate = contactAhead = false;
        var d = select(preview, wholeRoute);
        if (entry != null) {
            if (d.command() == null) {
                entry = null;
                visibleEstimate = null;
            }
            return d;
        }
        return trial || wholeRoute ? d : monitor(d, preview);
    }

    // A whole-route proof shares its computation budget across all remaining ticks.
    private Decision select(boolean preview, boolean wholeRoute) {
        if (thrustTimedOut()) return failed("THRUST_TIMEOUT", null);
        var choice = decideOnce(preview, wholeRoute, false);
        if (entry != null || choice.command() != null || frame.mode() != Mode.GLIDE
                || !choice.status().startsWith("ROUTE_")) return choice;
        // A burn outside the trial samples can require full steering authority.
        int spent = 0;
        if (anticipate || smooth) {
            spent = steps;
            // With a projected guide, lift the angular limit only for this
            // checked escape. Resume normal steering on the next observation.
            release = anticipate;
            smooth = false;
            choice = decideOnce(preview, wholeRoute, false);
            release = false;
        }
        // An unsampled timing may defeat both controllers. Keep the extra
        // four commands for live recovery; trials must pass without that help.
        if (!trial && !correcting && corridor != null && !corridor.closeTracking() && choice.status().equals("ROUTE_SEARCH")
                && hasReserve(frame) && canCorrect()) {
            spent += steps;
            correcting = true;
            choice = decideOnce(preview, wholeRoute, true);
        }
        if (!trial && !predicting && !wholeRoute && !recovering && choice.status().equals("ROUTE_SEARCH")
                && frame.boostLeft() == 1 && frame.velocity().y() > 0 && arrival.isEmpty()
                && spent + steps + 2 * (HORIZON + CLEARANCE_TICKS) <= SEARCH_LIMIT)
            choice = brakeLastImpulse(preview, choice);
        if (spent == 0) return choice;
        steps += spent;
        return new Decision(choice.status(), choice.command(), choice.preview(), steps,
                choice.targetKnown(), choice.ignitionDeferred(), choice.evidence());
    }

    // Holding a dive after burnout can cost the glide. Brake for one tick
    // only, then rejoin the guide on both the powered and coasting branches.
    private Decision brakeLastImpulse(boolean preview, Decision refusal) {
        nominal = alternative = null;
        extended = deferred = false;
        proximity = Proximity.CLEAR;
        var points = preview ? new ArrayList<Replay.Frame>() : null;
        if (preview) points.add(frame);
        var cmd = guide(frame, Power.COAST, GLIDE_BRAKE, MANEUVER_PITCH, ridge);
        if (!check(current, HORIZON, GLIDE_BRAKE, 1, MANEUVER_PITCH, cmd, points)
                || proximity != Proximity.CLEAR || nominal.frame.impact() != null)
            return failed(refusal.status(), refusal.evidence());
        return new Decision("PREFIX", cmd, preview ? List.copyOf(points) : List.of(),
                steps, seen, false, null);
    }

    private boolean canCorrect() {
        return arrival.isEmpty() && task.target().distance(frame.position()) > APPROACH_RADIUS;
    }

    private Corridor suggested(boolean ground) {
        var p = frame.position();
        for (int i = nextHint; i < hints.size(); i++) {
            var hint = hints.get(i);
            if (Guidance.dist(p, hint.from()) > 24) continue;
            nextHint = i + 1;
            double distance = hint.to().add(p.scale(-1)).horizontal();
            if (distance < 48 || distance > 192) {
                passageStatus = "RANGE";
                continue;
            }
            var view = map.snapshot();
            var start = ground ? p.withY(p.y() + 2.5) : p;
            var route = Corridor.waypoint(view, start, hint.to());
            if (route == null || visibleLimit != 0 && !route.openExit(view)) {
                passageStatus = "GEOMETRY";
                continue;
            }
            // Only a flight trial consumes the work budget that the ordinary
            // plan might need. Invalid geometry alone warrants no retry.
            triedSuggestion = true;
            boolean verified = visibleLimit != 0 ? verifiedRolling(view, route) : verifiedExit(view, route);
            if (!verified) {
                boolean exhausted = steps >= trialLimit(route);
                passageStatus = exhausted ? "BUDGET" : "FLIGHT";
                if (exhausted) return null;
                continue;
            }
            passageStatus = "ACCEPTED";
            // Resume normal rolling refresh and release at the end of this
            // prefix, including when estimating the rest of a departure.
            return route.asFrontier();
        }
        return null;
    }

    private void discover(Vec from, Vec goal, Corridor leg) {
        if (remainingRockets(frame) < 3) return;
        if (exploration == null) exploration = new Exploration();
        exploration.discover(map, from, goal, leg);
    }

    // A burn can carry us past a provisional endpoint before the next
    // refresh. Keep the tested exit unless a new, swept prefix is available.
    // Only guidance changes here. The normal movement checks still run below.
    private void extendMaze(Vec goal) {
        var p = frame.position();
        if (frame.tick() < nextExtension || !corridor.nearFrontier(p, HORIZON)) return;
        nextExtension = frame.tick() + EXTENSION_INTERVAL;
        var view = map.snapshot();
        var leg = Corridor.extend(view, p, goal, false, false, Corridor.Frontier.CENTER);
        if (leg == null || !leg.clearAhead(view, p)) return;
        maze = null;
        corridor = leg;
        extending = true;
        discover(p, goal, leg);
    }

    private Decision extend(Vec goal, boolean finalVisible, boolean live, boolean ground) {
        var p = frame.position();
        Vec candidate = null;
        boolean committed = exploring();
        boolean early = false;
        if (live && exploration != null) {
            if (exploring()) {
                if (exploration.expired(frame.tick()) || remainingRockets(frame) <= 1)
                    return failed("EXPLORATION_RESERVE", null);
                if (corridor != null && exploration.advance(map, corridor, p)) {
                    corridor = null;
                    nextExtension = frame.tick();
                }
            } else {
                exploration.observe(map, p);
                // Seeing the landing column alone does not mean we have
                // passed the obstruction. Never interrupt an active burn.
                early = exploration.stalled(frame, goal) && frame.mode() == Mode.GLIDE
                        && !recovering && !awaitingCoast() && task.target().distance(p) > CRUISE_DISTANCE
                        && exploration.breakLoop(map, frame, goal, remainingRockets(frame), explorationTicks());
                if (!early) early = !finalVisible && frame.mode() == Mode.GLIDE && frame.tick() % 6 == 0
                        && corridor != null && corridor.frontier() && corridor.straight() && startReturn(goal, true);
            }
        }
        if (!early) {
            if (frame.tick() < nextExtension) return null;
            if (corridor != null && !(exploring() ? exploration.extendReturn(corridor, p)
                                                  : corridor.refresh(p, finalVisible))) return null;
        }

        nextExtension = frame.tick() + EXTENSION_INTERVAL;
        Corridor leg = null;
        if (!exploring()) {
            if (live && !finalVisible && remainingRockets(frame) >= 3) leg = suggested(ground);
            if (leg != null) {
                suggestedLeg = leg;
                lateral = true;
            } else leg = Corridor.extend(map, p, goal, ground, finalVisible,
                    lateral ? Corridor.Frontier.SIDE : Corridor.Frontier.CENTER);
        }
        // Retry without the extra geometric margin only after testing the
        // physical flight beyond the point where rolling replanning starts.
        if (leg == null && ground && !finalVisible && steps < TRIAL_LIMIT) {
            var view = map.snapshot();
            var narrow = Corridor.extend(view, p, goal, true, false, Corridor.Frontier.NARROW);
            if (narrow != null && verifiedExit(view, narrow)) leg = narrow;
        }
        // Preserve a working centered launch, including narrow departures.
        // Broader geometry can cut corners or miss another floor at speed.
        if (leg == null && live && !finalVisible && !exploring() && !lateral && steps < TRIAL_LIMIT) {
            var view = map.snapshot();
            var side = Corridor.extend(view, p, goal, ground, false, Corridor.Frontier.SIDE);
            // Prove the actual floor of a lateral opening before allowing
            // the rolling controller to refresh by horizontal distance.
            if (side != null && (!ground || side.openExit(view))) {
                if (verifiedExit(view, side.asWaypoint())) leg = side;
                else if (ground) candidate = side.endpoint();
            }
        }
        // Only revisit the departure grid once the ordinary exits have
        // failed. A precise centerline still needs a trial from the real start.
        if (leg == null && live && ground && !finalVisible && steps < TRIAL_LIMIT) {
            var view = map.snapshot();
            var refined = Corridor.extend(view, p, goal, true, false, Corridor.Frontier.REFINED);
            if (refined != null) {
                if (candidate == null && refined.openExit(view)) candidate = refined.endpoint();
                // A middle burnout can leave the glider beside a slit even
                // when both extremes pass. Retry that case with a shorter
                // lookahead, sharing the same snapshot and trial budget.
                for (var tracking : List.of(NORMAL, CLOSE)) {
                    if (steps >= TRIAL_LIMIT) break;
                    var waypoint = refined.asWaypoint().follow(tracking);
                    if (!verifiedExit(view, waypoint)) break;
                    if (simulate(view, waypoint, false, false, BURN_SPREAD / 2) != null
                            && simulate(view, waypoint, false, true, BURN_SPREAD / 2 + 1) != null) {
                        leg = refined.follow(tracking);
                        break;
                    }
                }
            }
        }
        if (leg == null && ground && live && !seen && remainingRockets(frame) >= 3 && candidate != null
                && launchMaze(map.snapshot(), candidate, true)) return null;
        if (live && leg != null && leg.frontier())
            discover(ground ? p.withY(p.y() + 6) : p, goal, leg);
        if (live && leg == null && exploration != null && frame.mode() == Mode.GLIDE
                && (exploring() || !finalVisible && startReturn(goal, false))) {
            var view = map.snapshot();
            leg = exploration.next(view, p);
            if (leg != null && !verifiedExit(view, leg)) leg = null;
            if (leg == null && steps < TRIAL_LIMIT) {
                leg = exploration.nextAlternative(view, p);
                if (leg != null && !verifiedExit(view, leg)) leg = null;
            }
            if (leg == null) {
                // A speculative reversal must not displace the ordinary
                // rolling controller if its current prefix is still valid.
                if (!committed) {
                    exploration.cancel();
                    if (early) nextExtension = frame.tick();
                    return null;
                }
                nextExtension = frame.tick();
                return failed(steps >= TRIAL_LIMIT ? "CORRIDOR_BUDGET" : "EXPLORATION_BLOCKED", null);
            }
            lateral = true;
        }
        if (leg != null) corridor = leg;
        else if (ground)
            return failed(steps >= TRIAL_LIMIT ? "CORRIDOR_BUDGET" : "CORRIDOR_PREFIX", null);
        return null;
    }

    private Decision decideOnce(boolean preview, boolean wholeRoute, boolean correctionsOnly) {
        nominal = alternative = null;
        steps = 0;
        seen = false;
        boolean ground = frame.mode() == Mode.GROUND;
        if (frame.result() != Replay.Result.RUNNING)
            return rejected((ground ? "START_" : "") + frame.result(), frame, 0);
        if (ground) {
            var hit = map.sweep(frame.position(), Vec.ZERO, Terrain.STANDING, "");
            if (hit.kind() != Terrain.Kind.CLEAR) {
                String cause =
                        hit.kind() == Terrain.Kind.UNSUPPORTED ? "NO_SUPPORT" : hit.kind().name();
                return failed("START_" + cause, new Evidence(cause, frame.tick(), hit.cell(), 0));
            }
        }
        // Resolve the first time the column loads. Do not follow a support
        // that later disappears down to another floor.
        var resolved = map.resolve(task.target());
        if (resolved != task.target()) task = task.withTarget(resolved);
        var goal = resolved.center();
        int x = (int) floor(goal.x()), y = (int) ceil(goal.y()) - 1, z = (int) floor(goal.z());
        var support = map.at(x, y, z);
        seen = support.shape() != Terrain.Shape.UNKNOWN;
        if (seen) {
            if (!support.surface().equals(resolved.surface()) || resolved.drop() != 0)
                return targetFailure("TARGET_SUPPORT", support, x, y, z);
            var hit = map.sweep(goal, Vec.ZERO, Terrain.STANDING, resolved.surface());
            if (hit.kind() == Terrain.Kind.UNSUPPORTED)
                return targetFailure("TARGET_SUPPORT", support, x, y, z);
            if (hit.kind() != Terrain.Kind.CLEAR) {
                var cell = hit.cell();
                if (hit.kind() == Terrain.Kind.UNKNOWN) seen = false;
                return targetFailure(seen ? "TARGET_CLEARANCE" : "TARGET_UNKNOWN",
                        map.at(cell.x(), cell.y(), cell.z()), cell.x(), cell.y(), cell.z());
            }
        }
        if (!seen && task.target().distance(frame.position()) < 24)
            return targetFailure("TARGET_UNKNOWN", Terrain.Block.UNKNOWN, x, y, z);
        if (entry != null) return flyEntry(preview);
        if (endurance != null) {
            if (!endurance.prepare(frame)) return rejected("ENDURANCE_HEIGHT", frame, 0);
            if (phase() != Endurance.Phase.APPROACH) return sustain(preview, ground);
        }
        double distance = task.target().distance(frame.position());
        boolean finalVisible = seen && distance <= Corridor.RANGE;
        boolean handoff = atMazeExit();
        if (maze != null && arrival.isEmpty() && (handoff || !advanceMaze())) {
            if (trial || predicting) return failed("ROUTE_SEARCH", null);
            maze = null;
            lowDeparture = false;
            ascending = false;
            corridor = null;
            extending = true;
            nextExtension = frame.tick();
            // An invalidated guide must not fall through to blind powered
            // steering. Try a fresh local guide or let recovery take over.
            if (!handoff) {
                var replacement = Corridor.extend(map.snapshot(), frame.position(), goal, false,
                        finalVisible, Corridor.Frontier.SIDE);
                if (replacement == null || !replacement.clearAhead(map, frame.position()))
                    return failed("ROUTE_SEARCH", null);
                corridor = replacement;
                nextExtension += EXTENSION_INTERVAL;
            }
        }
        if (maze != null && mazeFrontier && maze.last() && !seen && !trial && !predicting
                && !wholeRoute && !recovering && arrival.isEmpty() && frame.mode() == Mode.GLIDE)
            extendMaze(goal);
        if (!trial && !predicting && !wholeRoute && endurance == null && arrival.isEmpty()
                && (ground || frame.mode() == Mode.GLIDE)) {
            if (layered || finalVisible && trialEstimate == null && exit == null && passageReady()
                    && (corridor == null || extending) && (frame.tick() == 0 || distance <= CRUISE_DISTANCE)
                    && Corridor.separated(map, frame.position(), goal)) {
                var refusal = checkPassage(goal);
                if (refusal != null) return refusal;
            }
        }
        // A locally clear glide can converge on the underside of a platform.
        // Verify an ascent to the actual landing level before spending altitude.
        if (!trial && !predicting && !wholeRoute && endurance == null && seen && distance <= CRUISE_DISTANCE
                && corridor == null && trialEstimate == null && arrival.isEmpty()
                && frame.mode() == Mode.GLIDE && exit == null && !awaitingCoast()
                && goal.y() - frame.position().y() > Terrain.STANDING) {
            ascending = true;
            if (!preflight(goal))
                return failed(steps >= refusalLimit ? "CORRIDOR_BUDGET" : "CORRIDOR_SEARCH", null);
            extending = false;
            ceiling = Double.POSITIVE_INFINITY;
        }
        if (!trial && !predicting && frame.tick() == 0 && stock(frame) && endurance == null && !wholeRoute && !layered
                && visibleEstimate == null && distance > CRUISE_DISTANCE) {
            // A loaded destination can be beyond the normal rolling horizon.
            // Try a complete flight first, keeping the frontier search on a miss.
            boolean longer = ground && seen && !finalVisible && distance <= 2 * Corridor.RANGE;
            if (longer && Corridor.enclosed(map, frame.position(), goal, distance, true, true)
                    && preflight(goal)) {
                extending = false;
            } else if (Corridor.enclosed(map, frame.position(), goal, distance, ground, finalVisible)) {
                extending = !ground || !finalVisible;
                // A forward path through loaded cells may be impossible to
                // enter. Prefer a flight-checked exit before a geometric frontier.
                if (extending && ground) toSky(goal);
                else if (!extending && !preflight(goal))
                    return failed(steps >= refusalLimit ? "CORRIDOR_BUDGET" : "CORRIDOR_SEARCH", null);
            } else if (ground) {
                // An open or unknown column ahead can rule out an enclosed
                // route even though the launch is still deep under a roof.
                toSky(goal);
            }
        }
        if (entry != null) return flyEntry(preview);
        if (extending && arrival.isEmpty() && distance > 10) {
            var refusal = extend(goal, finalVisible, !trial && !predicting && !wholeRoute, ground);
            if (refusal != null) return refusal;
        }
        if (maze == null) {
            lowDeparture = false;
            if (corridor != null) mazeFrontier = false;
        }
        if (corridor != null && corridor.reachedSky(map, frame.position())) {
            corridor = null;
            ceiling = Double.POSITIVE_INFINITY;
        }
        if (corridor != null) {
            corridor.ahead(frame.position(), true);
            ridge = Relief.CLEAR;
            ceiling = corridor.approachHeight(goal);
        } else if (endurance == null && !wholeRoute && arrival.isEmpty()
                && distance > CRUISE_DISTANCE && frame.tick() % HORIZON == 0
                && (stock(frame) || Double.isFinite(ceiling))) {
            ceiling = Relief.headroom(map, frame.position(), goal, distance, Double.isFinite(ceiling));
            if (Double.isFinite(ceiling)) ridge = Relief.CLEAR;
        }
        if (map.heights != null && corridor == null && !Double.isFinite(ceiling)
                && endurance == null && !wholeRoute
                && frame.tick() % Relief.INTERVAL == 0) {
            ridge = distance > CRUISE_DISTANCE && arrival.isEmpty()
                    ? ridge.ahead(map, task.known(), frame.position(), goal, distance, hasReserve(frame))
                    : Relief.CLEAR;
        }
        // A low upper floor can leave less than the usual descent reserve.
        // With two horizons of glide height and a clear turn box, let the
        // passage trial and live guidance brake laterally through burnout.
        double turnReserve = layered ? 2 * HORIZON * LEVEL_SINK : DESCENT_RESERVE;
        turnRoom = seen && (!Double.isFinite(ceiling)
                || frame.position().y() - goal.y() > turnReserve) && hasTurnRoom(goal, 2);
        // After clearing the passage there may be ample lateral space even
        // though the roof prevents climbing to the usual descent reserve.
        wideTurn = (turnRoom || layered && seen && !following(frame.position(), distance))
                && hasTurnRoom(goal, 7);
        turnRoom |= wideTurn;
        if (exit != null) {
            // Recheck the whole remaining departure against the current snapshot.
            if (!ground && exit.active(frame)) {
                var d = checkExit(preview);
                if (d != null) return d;
            }
            exit = null;
        }
        connect(wholeRoute);
        int approachWork = steps;
        Replay.Frame first = null, unknown = null;
        boolean changePower =
                frame.mode() == Mode.GLIDE
                        && arrival.isEmpty()
                        && canIgnite(frame)
                        && !mayLeaveOwner(frame.velocity().scale(Plan.DELAY));
        int attempts = 0;
        // Start both horizons at deployment. Counting the unsteered jump
        // would end the turn and the safety check one tick too early.
        int jump = ground ? 1 : 0;
        boolean departure = ground || frame.mode() == Mode.AIR;
        boolean covered = false;
        String stage = departure ? "DEPARTURE" : "ROUTE";
        boolean rising =
                frame.mode() == Mode.GLIDE && frame.velocity().y() > 0 && arrival.isEmpty();
        Candidate fallback = null;
        double fallbackProgress = 0;
        int limit = approachWork + SEARCH_LIMIT;
        // Once the current impulse can be the last, a turn can spend momentum
        // that no further rocket can restore. Prefer steering along the bearing.
        boolean conserve =
                frame.mode() == Mode.GLIDE
                        && arrival.isEmpty()
                        && !hasReserve(frame)
                        && !frame.awaitingThrust()
                        && frame.boostLeft() <= BURN_SPREAD
                        && task.target().distance(frame.position()) > APPROACH_RADIUS;
        boolean levelFirst = false;
        // Above the destination, a blocked descent often needs lateral room.
        // Test the glide fan before either powered escape: another long burn
        // can return us to the same obstruction without losing altitude. Keep
        // the early escape when diverting could spend the braking reserve.
        boolean glideFirst =
                changePower
                        && task.target().distance(frame.position()) <= APPROACH_RADIUS
                        && Guidance.energy(frame.position(), frame.velocity(), goal)
                                > DESCENT_RESERVE;
        // A slow entry over a shaft can need a lateral glide before the
        // drop. A climb here can leave thrust bouncing across the shaft.
        // Keep both powered exits if no glide clears the normal horizon.
        if (changePower && rollingBurn() && finalVisible && !corridor.frontier()
                && following(frame.position(), distance) && frame.velocity().horizontal() < BOOST_SPEED * .5
                && aboveShaft(6, 3)) glideFirst = true;
        int directions = DIRECTIONS + (glideFirst ? 2 : 0);
        var retries = new ArrayList<Integer>();
        int longest = 0;
        int adjust = corridor != null && (correcting || corridor.closeTracking()) && !conserve && canCorrect() ? ADJUSTMENTS : 0;
        // Below the usual descent reserve, a rolling corridor can still
        // leave room to turn. Check this as a separate candidate so tight
        // exits and early burnout can still use the original braking guide.
        // Leave complete, preflighted approaches on their verified steering.
        boolean arc = frame.mode() == Mode.GLIDE && frame.boostLeft() > 0
                && seen && arrival.isEmpty() && !layered && endurance == null
                && (startDistance <= CRUISE_DISTANCE && corridor == null && !Double.isFinite(ceiling)
                        || extending && corridor != null && Double.isFinite(ceiling) && !turnRoom
                            && !following(frame.position(), distance)
                            && frame.position().y() - goal.y() > 2 * HORIZON * LEVEL_SINK
                            && hasTurnRoom(goal, 2));
        int last = correctionsOnly ? adjust : adjust + directions;
        for (int j = correctionsOnly ? 1 : arc ? -1 : 0; j <= last + retries.size(); j++) {
            int i = max(0, j - adjust);
            // With no reserve there are no ignition retries. Otherwise keep
            // refinement last so it cannot displace a powered escape.
            int alt;
            if (j < 0) alt = POWERED_ARC;
            else if (j > 0 && j <= adjust) alt = ADJUST - j + 1;
            else if (conserve) alt = glideDirection(i, levelFirst);
            else if (i < DIRECTIONS) alt = i;
            else if (i < directions) alt = i - DIRECTIONS;
            else if (i < directions + retries.size()) alt = retries.get(i - directions);
            else alt = REFINE;
            boolean refine = alt == REFINE;
            if (refine
                    && (frame.mode() != Mode.GLIDE
                            || !conserve && fallback != null
                            || first != null && !contact(first))) continue;
            extended = !conserve && !refine && i >= directions;
            if (refine) alt = 1;
            if (alt == BRAKE && !rising) continue;
            if (alt == GLIDE_BRAKE
                    && (!rising
                            || fallback != null
                            || frame.awaitingThrust()
                            || frame.boostLeft() > 0)) continue;
            // Only pair the direct bearing and forward climb. Check the usual steering
            // fan once, leaving the resource and search budgets shared by all candidates.
            int options = !extended && changePower && !glideFirst && (alt == 0 || alt == 1) ? 2 : 1;
            Power power = extended || options == 2 && alt == 1 ? Power.BOOST : Power.AUTO;
            if (glideFirst) power = i < DIRECTIONS ? Power.COAST : Power.BOOST;
            // Try the checked glide first. Keep the powered fallback if the view changes.
            if (frame.tick() < settleUntil && alt == 0 && options == 2) power = Power.COAST;
            if (refine || alt == BRAKE || alt == GLIDE_BRAKE) power = Power.COAST;
            double lower = 0, upper = 0;
            if (refine) {
                upper = climbRange();
                if (upper == 0) continue;
                options = conserve ? GLIDE_PITCH_TRIALS : PITCH_TRIALS;
                if (conserve && frame.boostLeft() > 0) options += RECOVERY_PITCH_TRIALS + 1;
            }
            int duration = (alt <= ADJUST ? HORIZON / 3 : HORIZON) + jump;
            for (int option = 0; option < options; option++) {
                if (refine && option == GLIDE_PITCH_TRIALS) {
                    // A different coast changes the admissible climb range.
                    // Restart refinement only if no forward maneuver was safe.
                    if (fallback != null) break;
                    alt = RECOVER;
                    lower = 0;
                    upper = climbRange();
                }
                if (steps > limit)
                    return fallback != null
                            ? accept(fallback)
                            : rejected(stage + "_BUDGET", first, attempts);
                nominal = alternative = null;
                proximity = Proximity.CLEAR;
                deferred = false;
                // Include the level continuation itself so the next decision
                // can follow the same prediction without another pitch change.
                boolean level = alt == RECOVER && option == options - 1;
                double lift = level ? 0 : (lower + upper) * .5;
                double climbPitch = refine ? toDegrees(asin(lift)) : MANEUVER_PITCH;
                var cmd = guide(frame, power, alt, climbPitch, ridge);
                boolean ignite = cmd.actions().contains(IGNITE);
                // Never spend another rocket just to obtain a wider margin.
                if (fallback != null && ignite) {
                    power = Power.COAST;
                    continue;
                }
                attempts++;
                var points = preview ? new ArrayList<Replay.Frame>() : null;
                if (preview) points.add(frame);
                int horizon =
                        ground || ignite
                                ? minimumBurn(frame.requested()) + BURN_SPREAD + 8 + jump
                                : HORIZON;
                if (check(current, horizon, alt, duration, climbPitch, cmd, points)) {
                    // Reject residual sliding before issuing the contact action. A verified
                    // zero-speed landing is independent of ordinary ground friction.
                    if (nominal.frame.impact() != null
                            && nominal.frame.impact().horizontal() >= Physics.MIN_SPEED) {
                        if (fallback != null) return accept(fallback);
                        return failed(
                                "SLIDE",
                                new Evidence(
                                        "SLIDE",
                                        nominal.frame.tick(),
                                        nominal.frame.cell(),
                                        attempts));
                    }
                    var candidate =
                            new Candidate(
                                    cmd,
                                    preview ? List.copyOf(points) : List.of(),
                                    nominal,
                                    alternative,
                                    deferred,
                                    extended);
                    if (proximity == Proximity.CLEAR) {
                        // In a descending shaft a short burn can send us back to
                        // the lip. If one burnout branch makes little progress,
                        // keep the checked ignition while trying a bounded glide.
                        if (ignite && changePower && !glideFirst && !seen && rollingBurn()
                                && (alt == 0 || alt == 1) && checkedProgress < horizon * .5
                                && frame.velocity().y() < 0 && following(frame.position(), distance)
                                && aboveShaft(4, 5)) {
                            fallback = candidate;
                            fallbackProgress = checkedProgress;
                            limit = min(limit, steps + CLEARANCE_LIMIT);
                            power = Power.COAST;
                            continue;
                        }
                        if (!wholeRoute && !ignite && changePower && alt == 0 && fallback == null
                                && slowCoast >= 12)
                            return accept(forwardBoost(candidate, limit, preview, option > 0));
                        if (!wholeRoute && ignite) rememberBurn(alt, horizon);
                        if (alt == 1 && !wholeRoute && !finalVisible && !ignite && fallback == null
                                && !refine && !extended) {
                            var horizontal = levelBeforeClimb(candidate, first, limit, preview);
                            if (horizontal != candidate) return accept(horizontal);
                        }
                        if (!wholeRoute && !ignite && burnGuide != null) {
                            var retained = continueBurn(candidate, checkedProgress, approachWork + SEARCH_LIMIT, preview);
                            if (retained != candidate) return accept(retained);
                        }
                        if (ignite
                                && changePower
                                && !glideFirst
                                && alt == 0
                                && task.target().distance(frame.position()) <= APPROACH_RADIUS)
                            candidate = glideApproach(candidate, limit, preview);
                        // Let a verified return to the guide end a retreat.
                        // Holding the previous escape here can keep flying backwards.
                        if (alt != 0 && !wholeRoute && !finalVisible && !ignite)
                            candidate = softenReversal(candidate, fallback, limit, preview);
                        if (!wholeRoute && alt == 0 && !ignite && !extended && !conserve && fallback == null
                                && (frame.boostLeft() > 0 || coastPitchReversals >= 2))
                            candidate = continueTurn(candidate, limit, preview);
                        return accept(candidate);
                    }
                    if (fallback == null) {
                        fallback = candidate;
                        fallbackProgress = checkedProgress;
                        limit = min(limit, steps + CLEARANCE_LIMIT);
                    }
                    // A close pass can guide the next pitch just like a collision,
                    // but must never invalidate a verified fallback.
                    if (refine && conserve) {
                        if (proximity == Proximity.ABOVE) upper = lift;
                        else lower = lift;
                        continue;
                    }
                    // The other power option would require ignition.
                    break;
                }
                // Keep failure diagnostics and refinement tied to the direct guide.
                if (alt == POWERED_ARC) break;
                // Every direction uses the same unsteered jump. A later rejection
                // belongs to the sampled continuation, not to the jump itself.
                if (ground && fault.tick() == frame.tick() + 1)
                    return rejected("JUMP_" + fault.result(), fault, 1);
                // Shifting the climb only helps if the climb itself was
                // obstructed. Do not admit a longer stay inside a deep well.
                if (departure && alt == VERTICAL && fault.tick() <= frame.tick() + duration)
                    covered = true;
                if (fault.result() == Replay.Result.UNKNOWN && unknown == null) unknown = fault;
                if (!arrival.isEmpty() || frame.mode() == Mode.LANDING) {
                    return rejected(
                            unknown != null ? "UNKNOWN" : "APPROACH_" + fault.result(),
                            fault,
                            attempts);
                }
                if (first == null) {
                    first = fault;
                    // Repeated steep pull-ups after a blocked dive can spend the
                    // speed needed to clear a broad surface. If a level glide
                    // typically loses less height, check that maneuver first.
                    levelFirst =
                            conserve
                                    && frame.boostLeft() == 0
                                    && cmd.look().pitch() > 0
                                    && fault.impact() != null
                                    && frame.position().y() - fault.position().y()
                                            > HORIZON * LEVEL_SINK;
                }
                if (alt == 0 && ridge != Relief.CLEAR && (ridge.via() != null || hitCeiling())) {
                    // A sampled detour can hide a wall, a climb can hit a roof.
                    // Retry once within budget. A blocked descent, in contrast,
                    // still needs the altitude reference on subsequent ticks.
                    ridge = Relief.CLEAR;
                    options++;
                    continue;
                }
                if (refine) {
                    // Height need not increase with pitch, especially after burnout.
                    // Contact only orders the next trial. Every branch is replayed.
                    if (!contact(fault)) break;
                    if (hitCeiling()) upper = lift;
                    else lower = lift;
                    continue;
                }
                // Leveling off does not cancel the upward velocity immediately.
                // Reserve up to four ticks for it to decay, keeping at least half
                // the climb (rounded down). Check all burnouts over the full horizon.
                if (alt == VERTICAL
                        && duration == HORIZON
                        && frame.boostLeft() > 0
                        && fault.tick() > frame.tick() + 2
                        && hitCeiling()) {
                    int time = fault.tick() - frame.tick();
                    duration = max(time / 2, time - VERTICAL_LEAD);
                    options++;
                    continue;
                }
                // Only a failure after the steering cutoff can be repaired this way.
                if (!extended && alt > 0 && fault.tick() > frame.tick() + duration) {
                    // Require lateral motion on departure. A longer vertical
                    // ascent alone could admit a jump into a deep shaft.
                    boolean retry =
                            departure
                                    ? alt <= CLIMB_TURNS.length
                                            && (ground ? canIgnite(frame) : ignite)
                                    : ignite && progressed();
                    if (retry) {
                        // Near the budget cap only one powered extension may
                        // fit. Start with the turn that stayed clear longest.
                        if (!departure && fault.tick() > longest) {
                            longest = fault.tick();
                            retries.addFirst(alt);
                        } else retries.add(alt);
                    }
                }
                power = ignite ? Power.COAST : Power.BOOST;
            }
        }
        // A previous guide may still be usable after a rolling refresh.
        // Failed probes have overwritten the last check's progress by now.
        if (!wholeRoute && burnGuide != null)
            fallback = continueBurn(fallback, fallbackProgress, approachWork + SEARCH_LIMIT, preview);
        if (fallback != null) return accept(fallback);
        if (covered && canIgnite(frame) && task.start().mode() == Mode.GROUND
                && task.start().velocity().equals(Vec.ZERO))
            return findExit(preview, limit, attempts, first, unknown);
        return unknown == null
                ? rejected(stage + "_SEARCH", first, attempts)
                : rejected("UNKNOWN", unknown, attempts);
    }

    private static boolean canExtendBurn(Replay.Frame f) {
        return f.mode() == Mode.GLIDE && f.result() == Replay.Result.RUNNING
                && f.thrust() && f.boostLeft() == 0 && f.requested() > 0;
    }

    private boolean clearOnset, triedPush;
    private Vec livePush, pushCoast;

    /**
     * A one-shot continuation for an isolated horizontal drift immediately
     * after observeLive. The caller must separately rule out contact, damage,
     * player input, changed equipment and other faults. Returns signed work:
     * positive on adoption, negative on failed verification, zero if ineligible.
     */
    public int recoverPush(Vec position, Vec velocity) {
        if (livePush == null || !livePush.equals(velocity)) return 0;
        triedPush = true;
        livePush = null;
        if (trial || predicting || recovering || seekAlternate || endurance != null || exit != null
                || !arrival.isEmpty() || frame.result() != Replay.Result.RUNNING
                || Guidance.dist(position, frame.position()) > Guidance.EPS) return 0;
        var delta = Guidance.diff(velocity, frame.velocity());
        if (abs(delta.y()) > 1e-6 || delta.horizontal() <= Guidance.NOISE || delta.horizontal() > .025) return 0;
        // Without thrust a horizontal collision push can retain .05 per
        // axis. Never infer a burn from a sample compatible with both cases.
        var off = Guidance.diff(velocity, pushCoast);
        if (abs(off.y()) <= Guidance.NOISE && abs(off.x()) <= .05f + Guidance.NOISE
                && abs(off.z()) <= .05f + Guidance.NOISE) return 0;
        var world = current.world.reanchor(position, velocity);
        if (world == null) return -1;
        var next = new Next(world, world.frame(Replay.Result.RUNNING), current.lead);
        if (current.lead != null) next.pushedLead = current.lead.add(delta);

        var view = map.snapshot();
        var pilot = new Cruise(this, view);
        pilot.frame = next.frame;
        pilot.current = new Next(world.fork(view), next.frame, next.lead);
        pilot.current.pushedLead = next.pushedLead;
        boolean safe = pilot.clearAfterPush();
        int work = 1 + pilot.steps;
        if (!safe) return -work;
        current = next;
        frame = next.frame;
        return work;
    }

    private boolean clearAfterPush() {
        // Follow current guidance without another ignition through all possible
        // burnouts and eight more ticks. Live steering still rechecks each tick.
        int horizon = frame.boostLeft() + 1 + CLEARANCE_TICKS;
        proximity = Proximity.CLEAR;
        brakeEarly = true;
        var first = guide(frame, Power.COAST, 0, MANEUVER_PITCH, ridge);
        if (!first.actions().isEmpty()
                || !check(current, horizon, 0, HORIZON, MANEUVER_PITCH, first, null)
                || proximity != Proximity.CLEAR) return false;
        // Reuse the nominal transitions of this isolated forecast. A late
        // removal may supply one extra impulse, with the same split command.
        var state = current;
        while (state.frame.boostLeft() > 0 && state.frame.mode() == Mode.GLIDE) {
            state = state.usual;
            if (state == null) return false;
        }
        return !canExtendBurn(state.frame)
                || check(possibleImpulse(state), horizon, 0, HORIZON, MANEUVER_PITCH, first, null);
    }

    // Entity removal and creation need not arrive at the same tick offset.
    // Only a matching observation can renew the one uncertain impulse.
    public Replay.Frame observeLive(Vec velocity) {
        var before = frame;
        int lag = lateTicks;
        observe(velocity);
        // The entry tree already includes the removal impulse. A push
        // invalidates its descendants and cannot reuse this proof.
        if (entry != null) return frame;
        if (!triedPush && frame.requested() == 1 && frame.thrust() && frame.mode() == Mode.GLIDE) {
            if (before.awaitingThrust()) {
                // A late or ambiguous onset gives no reliable remaining lifetime.
                var coast = before.glide(before.velocity(), frame.look(), false).velocity();
                clearOnset = lag == 0 && Guidance.dist(velocity, frame.velocity()) <= Guidance.NOISE
                        && Guidance.dist(coast, frame.velocity()) > 2 * Guidance.NOISE;
            } else if (clearOnset && before.thrust() && frame.boostLeft() >= BURN_SPREAD
                    && Guidance.dist(velocity, frame.velocity()) > Guidance.NOISE) {
                livePush = velocity;
                pushCoast = before.glide(before.velocity(), frame.look(), false).velocity();
            }
        }
        if (canExtendBurn(frame) && Guidance.dist(velocity, frame.velocity()) < 1e-6) allowLastImpulse();
        return frame;
    }

    private void allowLastImpulse() {
        current = possibleImpulse(current);
        frame = current.frame;
    }

    private static Next possibleImpulse(Next state) {
        var possible = state.world.possibleImpulse();
        return new Next(possible, possible.frame(state.frame.result()), state.lead);
    }

    public Replay.Frame observe(Vec velocity) {
        livePush = null;
        if (nominal == null) throw new IllegalStateException("missing decision");
        Next next = nominal;
        if (frame.awaitingThrust() && !frame.pending() && nominal.frame.thrust()
                && Guidance.dist(velocity, nominal.frame.velocity()) > Guidance.NOISE) {
            // An impulse changes only the post-move velocity. The very same
            // swept move can end in a coast during a client catch-up frame.
            // Keep the request outstanding and forbid another use.
            var coast = step(current, new Control(1, nominal.frame.look(), Set.of()), Burn.CONTINUE);
            if (coast.frame.result() == Replay.Result.RUNNING
                    && Guidance.dist(velocity, coast.frame.velocity()) < 1e-6) next = coast;
        } else if (alternative != null) {
            double residual = Guidance.dist(velocity, alternative.frame.velocity());
            boolean earlyLoss = frame.boostLeft() > (entry == null ? BURN_SPREAD : EntrySearch.LONGEST - Plan.BURN);
            boolean strict = frame.pending() && entry == null || earlyLoss;
            if (residual < Guidance.dist(velocity, nominal.frame.velocity())
                    && (!strict || residual < 1e-6)) {
                next = alternative;
                // An early loss of thrust doesn't establish that the rocket is gone.
                if (earlyLoss) ignitionHoldUntil = frame.tick() + 1 + frame.boostLeft();
            }
        }
        lateTicks = frame.awaitingThrust() && !frame.pending() && next.frame.awaitingThrust()
                ? lateTicks + 1 : 0;
        // The jump and deployment preview the same ignition.
        if (extended && next.frame.requested() > frame.requested()) lastExtension = frame.position();
        if (next.frame.requested() > frame.requested()) brakeEarly = false;
        if (!trial && !predicting && !recovering && endurance == null) {
            boolean reversed = !frame.thrust() && !next.frame.thrust()
                    && abs(frame.look().pitch()) == MANEUVER_PITCH
                    && frame.look().pitch() == -next.frame.look().pitch();
            coastPitchReversals = reversed ? coastPitchReversals + 1 : 0;
            if (loops == null) loops = new FlightLoops();
            loops.observe(frame, next.frame, next.frame.requested() > frame.requested() ? corridorAim() : null);
        }
        // Touchdown ends thrust and steering. Vanilla can apply gravity
        // as the glide pose clears while Replay models a level slide.
        // Let the ordinary landing checks validate contact and settlement.
        if (next.frame.mode() == Mode.LANDING) entry = null;
        else if (entry != null) entry.observe(next.frame, velocity);
        current = next;
        frame = next.frame;
        slowCoast = frame.mode() == Mode.GLIDE && !frame.thrust() && !awaitingCoast()
                && frame.velocity().horizontal() < .55 ? slowCoast + 1 : 0;
        nominal = alternative = null;
        return frame;
    }
}
