package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Terrain.*;

import java.util.*;

final class CruiseChecks {
    private static final int LONG_ROUTE = 1280;
    private static final Block WALL = new Block(Shape.SOLID, "");
    private static final Block GOAL = new Block(Shape.SOLID, "pad");
    private static final Block RISK = new Block(Shape.DANGER, "");

    // The pilot only gets a moving window. The independent replay has the real supports.
    private static final class Window {
        int z;
        boolean loaded = true, ceiling, shaft, unsafe;
        final int goal;

        Window(int goal) {
            this.goal = goal;
        }

        Block read(Cell c) {
            if (!loaded || Math.abs(c.z() - z) > 96) return Block.UNKNOWN;
            if (ceiling && c.y() == 66) return WALL;
            if (shaft
                    && c.y() >= 64
                    && c.y() <= 70
                    && (Math.abs(c.x()) == 1 || Math.abs(c.z()) == 1)) return WALL;
            if (c.y() != 63 || Math.abs(c.x()) > 2) return Block.AIR;
            if (Math.abs(c.z()) <= 2) return WALL;
            if (Math.abs(c.z() - goal) <= 2) return unsafe ? RISK : GOAL;
            return Block.AIR;
        }
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    private static Scenario task(int distance, int rockets) {
        return task(distance, rockets, .5);
    }

    private static Scenario task(int distance, int rockets, double x) {
        var input = FlightPolicyChecks.platform(rockets, distance);
        var base = input.start();
        var start = new Scenario.Start(base.mode(), new Vec(x, base.position().y(), base.position().z()),
                base.velocity(), base.look());
        return new Scenario(
                new Box(new Cell(-80, 0, -80), new Cell(80, 319, distance + 80)),
                start,
                input.gear(),
                input.target(),
                new Limits(2400, rockets, .35, .2),
                2,
                List.of(),
                Map.of(),
                Set.of(),
                Map.of(),
                Set.of());
    }

    private static void flight(int distance, int tier, int code, int delay, boolean invalidate) {
        flight(distance, Integer.toString(tier), code, delay, invalidate);
    }

    private static void flight(
            int distance, String levels, int code, int delay, boolean invalidate) {
        var input = task(distance, 12);
        var view = new Window(distance);
        var map = new Terrain(input.known(), view::read);
        boolean mixed = levels.length() > 1;
        var pilot =
                mixed
                        ? new Cruise(input, map, levels)
                        : new Cruise(input, map, levels.charAt(0) - '0');
        var full = new Terrain(input.known());
        full.fill(0, new Box(new Cell(-2, 63, -2), new Cell(2, 63, 2)), WALL);
        full.fill(0, new Box(new Cell(-2, 63, distance - 2), new Cell(2, 63, distance + 2)), GOAL);
        var real = new Replay(input, full);
        var state = real.initial();
        int fire = -1000, consumed = 0;
        int deferred = 0;
        int hold = 0;
        boolean cruising = false;
        boolean visible = false;
        require(pilot.estimate().enough(), "fuel");
        while (state.result() == Replay.Result.RUNNING) {
            view.z = (int) Math.floor(state.position().z());
            if (invalidate && state.tick() == 95) view.loaded = false;
            var d = pilot.decide(mixed);
            if (!view.loaded) {
                require(
                        d.command() == null && d.status().equals("UNKNOWN"),
                        "must stop with no readable cells");
                return;
            }
            require(d.command() != null, d.status() + " at " + state.tick());
            require(d.targetKnown() == (view.z >= distance - 96), "visibility");
            visible |= d.targetKnown();
            var c = d.command();
            if (d.ignitionDeferred()) {
                deferred++;
                require(
                        !c.actions().contains(Action.IGNITE)
                                && !state.awaitingThrust()
                                && state.boostLeft() == 0,
                        "deferral must precede use");
            }
            if (c.actions().contains(Action.IGNITE)) {
                require(!Cruise.mayLeaveOwner(state.velocity().scale(Plan.DELAY)), "risky use");
                require(state.boostLeft() == 0 && !state.awaitingThrust(), "overlap");
                require(state.tick() + 1 >= hold, "reignition before possible expiry");
                fire = state.tick() + 1;
                consumed++;
                if (mixed) {
                    int maxBurn = 10 * (levels.charAt(consumed - 1) - '0' + 1) + 11;
                    require(d.preview().size() == maxBurn + 9, "ignition horizon");
                    require(
                            d.preview().get(1 + Plan.DELAY).boostLeft() == maxBurn - 1,
                            "preview must use requested level");
                }
            }
            int tier = levels.charAt(mixed ? Math.max(0, consumed - 1) : 0) - '0';
            int age = state.tick() + 1 - fire;
            // Change the onset within one flight as well as between flights.
            int onset = delay == 0 ? 1 + (consumed - 1) % 2 : delay;
            int duration = (tier + 1) * 10 + (Math.max(0, code) + (consumed - 1) * 7) % 12;
            if (code < 0 && consumed == 2) {
                duration = -code;
                if (age == onset + duration) hold = fire + onset + (tier + 1) * 10 + 11;
            }
            var before = state;
            state =
                    real.frame(
                            real.step(
                                    c.look(),
                                    c.actions(),
                                    age == Plan.ACK,
                                    age == onset ? duration : 0));
            if (before.thrust() && !state.thrust()) cruising = true;
            if (cruising && code >= 0 && input.target().distance(before.position()) > 45) {
                double delta = Math.abs(before.look().pitch() - state.look().pitch());
                require(delta < 60, "abrupt cruise pitch at " + state.tick() + ": " + delta);
            }
            var expected = pilot.observe(state.velocity());
            if (age == onset)
                require(expected.boostLeft() == (tier + 1) * 10 + 10, "observed boost window");
            require(pilot.ignitionHoldUntil() == hold, "early coast hold");
            require(
                    state.position().equals(expected.position())
                            && state.velocity().equals(expected.velocity())
                            && state.pending() == expected.pending()
                            && state.awaitingThrust() == expected.awaitingThrust()
                            && state.thrust() == expected.thrust()
                            && state.requested() == expected.requested()
                            && state.result() == expected.result(),
                    "state mismatch");
        }
        require(
                !invalidate
                        && visible
                        && (code >= 0 || hold > 0)
                        && consumed > 0
                        && (distance != LONG_ROUTE || deferred > 0 && consumed >= 2)
                        && consumed <= 12
                        && state.result() == Replay.Result.SUCCESS,
                "did not stand on goal");
    }

    private static void audit() {
        String order = "# rocket-levels 3112\n";
        require(CruiseAudit.levels("flight 1\n# legacy") == null, "legacy rocket level");
        require("3112".equals(CruiseAudit.levels("flight 1\n" + order)), "mixed rocket order");
        for (var bad : List.of(order + order, "# rocket-levels 12x", "# rocket-levels")) {
            try {
                CruiseAudit.levels(bad);
                throw new AssertionError("invalid order accepted");
            } catch (IllegalArgumentException expected) {
                require(expected.getMessage().contains("rocket-levels"), "wrong order rejection");
            }
        }
        var input = task(640, 12);
        var view = new Window(640);
        var cells = new LinkedHashMap<Cell, Block>();
        var map = new Terrain(input.known(), c -> cells.computeIfAbsent(c, view::read));
        var command = new Cruise(input, map, 1).decide(false).command();
        var edits = new ArrayList<Edit>();
        cells.forEach((cell, block) -> edits.add(new Edit(new Box(cell, cell), block)));
        var recorded =
                new Scenario(
                        input.known(),
                        input.start(),
                        input.gear(),
                        input.target(),
                        input.limits(),
                        input.glideTicks(),
                        List.of(command),
                        Map.of(0, List.copyOf(edits)),
                        Set.of(),
                        Map.of(),
                        Set.of());
        require(CruiseAudit.check(recorded, 1).tick() == 1, "recorded decision");

        // Move a real observation into the future. Reading the whole log up front
        // would make the same command reproducible despite the missing observation.
        var delayed = edits.removeLast();
        var incomplete =
                new Scenario(
                        input.known(),
                        input.start(),
                        input.gear(),
                        input.target(),
                        input.limits(),
                        input.glideTicks(),
                        List.of(command),
                        Map.of(0, List.copyOf(edits), 2, List.of(delayed)),
                        Set.of(),
                        Map.of(),
                        Set.of());
        try {
            CruiseAudit.check(incomplete, 1);
            throw new AssertionError("used a future observation");
        } catch (IllegalStateException expected) {
            require(expected.getMessage().startsWith("unrecorded read at tick 1"), "missing read");
        }
    }

    private static void steering() {
        var north = new Physics.Look(-179, 0);
        var across = new Physics.Look(179, 0);
        var high = new Physics.Look(180, -85);
        require(Cruise.steer(north, across).equals(across), "steer across yaw seam");
        require(Cruise.steer(new Physics.Look(0, -85), high).equals(high), "small change near pole");
        for (var from : List.of(new Physics.Look(0, 0), new Physics.Look(0, -90), new Physics.Look(61, 37))) {
            for (var to : List.of(new Physics.Look(180, 0), new Physics.Look(0, 90), new Physics.Look(-97, -28))) {
                var a = Physics.prepare(from).sight();
                var b = Physics.prepare(to).sight();
                var step = Physics.prepare(Cruise.steer(from, to)).sight();
                double turn = Math.toDegrees(2 * Math.asin(Guidance.dist(a, step) / 2));
                require(Math.abs(turn - 20) < .05 && Guidance.dist(step, b) < Guidance.dist(a, b),
                        "limited turn toward " + to + " from " + from);
            }
        }
    }

    private static void lateRemoval() {
        for (int level = 1; level <= 3; level++) {
            int maximum = (level + 1) * 10 + 11;
            for (int extra : new int[] {0, 1, 4}) {
                var task = task(320, 4);
                var view = new Window(320);
                var terrain = new Terrain(task.known(), view::read);
                var pilot = new Cruise(task, terrain, level);
                var sim = new Replay(task, terrain);
                int onset = 7, duration = maximum + extra;
                for (int tick = 1; tick <= onset + duration; tick++) {
                    var d = pilot.decide(false);
                    var c = d.command();
                    require(c != null, "late removal " + tick + " " + d.status());
                    require(c.actions().contains(Action.IGNITE) == (tick == 2), "overlapping rockets");
                    var real = sim.frame(sim.step(c.look(), c.actions(), tick == 3,
                            tick == onset ? duration : 0));
                    var f = pilot.observeLive(real.velocity());
                    require(f.position().equals(real.position()) && f.velocity().equals(real.velocity())
                            && f.thrust() == real.thrust(), "late impulse " + tick);
                    if (tick >= onset + maximum - 1)
                        require(f.boostLeft() == (real.thrust() ? 1 : 0), "one uncertain tick");
                    view.z = (int) Math.floor(real.position().z());
                }
                require(!pilot.awaitingCoast(), "confirmed end");
            }
        }
    }

    private static void delayedImpulse() {
        var ground = task(320, 4);
        var air = new Scenario(ground.known(), new Start(Mode.GLIDE, new Vec(.5, 80, .5),
                Vec.ZERO, ground.start().look()), ground.gear(), ground.target(), ground.limits(),
                2, List.of(), Map.of(), Set.of(), Map.of(), Set.of());
        var terrain = new Terrain(ground.known(), new Window(320)::read);
        for (int onset : new int[] {3, 6, 10, 11}) {
            // The full accepted delay must be survivable even over the launch pad.
            var task = onset <= 10 ? ground : air;
            var pilot = new Cruise(task, terrain, 1);
            var sim = new Replay(task, terrain);
            int fire = task == air ? 1 : 2;
            for (int tick = 1; tick <= fire + 11; tick++) {
                var d = pilot.decide(true);
                if (tick == fire + 11 && onset == 11) {
                    require(d.command() == null && d.status().equals("THRUST_TIMEOUT")
                            && pilot.waitForCoast().command() == null, "unconfirmed rocket is bounded");
                    break;
                }
                var c = d.command();
                require(c != null, "delayed onset " + onset + " tick " + tick + " " + d.status() + " " + d.evidence());
                require(c.actions().contains(Action.IGNITE) == (tick == fire), "no duplicate use");
                if (pilot.lateTicks() > 0)
                    require(d.preview().size() >= 40, "late onset must recheck a full burn");
                var real = sim.frame(sim.step(c.look(), c.actions(), tick == fire + 1,
                        tick == fire + onset ? 31 : 0));
                var observed = pilot.observe(real.velocity());
                require(observed.equals(real), "late impulse state " + tick + "/" + onset);
            }
        }
    }

    private static void climbAroundDeck(int width, int rockets, boolean reachable) {
        var input = Scenario.parseTask("""
                flight 1
                known -80 0 -80 80 127 80
                start GLIDE 0.5 49 0.5 0.3 -0.12 0.15 0 0
                gear 430 %d 0
                target pad 0.5 76 0.5 0.6 0
                limits 600 %d 0.35 0.2
                """.formatted(rockets, rockets));
        // Zero horizontal distance to the goal. The only way up is to
        // leave the footprint of the eight-block-thick deck first.
        var map = new Terrain(input.known(), c -> {
            if (c.y() < 32) return RISK;
            if (c.y() >= 96) return WALL;
            if (c.y() == 75 && Math.abs(c.z()) <= 1 && Math.abs(c.x()) <= 1) return GOAL;
            return Math.abs(c.x()) <= width && c.y() >= 68 && c.y() < 76 ? WALL : Block.AIR;
        });
        // With only one rocket, any accepted plan must survive every
        // onset/duration pair. Conservatively declining it is also valid.
        for (int sample = 0; sample < (rockets == 1 ? 24 : 2); sample++) {
            int delay = 1 + sample % 2;
            int burn = rockets == 1 ? 20 + sample / 2 : delay == 1 ? 20 : 31;
            var pilot = new Cruise(input, map, 1);
            var sim = new Replay(input, map);
            var f = sim.initial();
            int fire = -100;
            boolean outside = false;
            while (f.result() == Replay.Result.RUNNING) {
                var d = pilot.decide(false);
                if (!reachable || rockets == 1 && d.command() == null) {
                    require(f.tick() == 0 && d.command() == null && d.status().startsWith("CORRIDOR_"),
                            "do not commit to a glide below an inaccessible deck");
                    return;
                }
                var c = d.command();
                require(c != null, "deck detour " + d.status());
                if (c.actions().contains(Action.IGNITE)) fire = f.tick() + 1;
                int age = f.tick() + 1 - fire;
                f = sim.frame(sim.step(c.look(), c.actions(), age == 1, age == delay ? burn : 0));
                outside |= Math.abs(f.position().x() - .5) > width + .5;
                require(pilot.observe(f.velocity()).position().equals(f.position()), "deck detour drift");
            }
            require(outside && f.result() == Replay.Result.SUCCESS, "must land above the deck");
        }
    }

    private static void narrowFrontier() {
        var input = task(320, 12);
        var start = input.start().position();
        var goal = input.target().center();
        // A one-block-wide passage admits the gliding body, but cannot
        // satisfy the extra one-block margin used by the first search.
        int[] visible = {160};
        var map = new Terrain(input.known(), c -> {
            if (c.z() > visible[0]) return Block.UNKNOWN;
            if (c.x() != 0 || c.y() < 64 || c.y() >= 88) return WALL;
            return Block.AIR;
        });
        require(Corridor.extend(map, start, goal, true, false, Corridor.Frontier.CENTER) == null, "wide search at a slit");
        var leg = Corridor.extend(map, start, goal, true, false, Corridor.Frontier.NARROW);
        require(leg != null, "narrow search at a slit");
        var close = leg.follow(Corridor.Tracking.CLOSE).copy();
        var p = start.withY(start.y() + 2.5);
        var v = new Vec(0, 0, 1.5);
        require(close.aim(p, Vec.ZERO).z() < close.aim(p, v).z()
                        && close.aim(p, v).z() < leg.aim(p, v).z(),
                "close tracking varies with speed without changing the original");
        var damped = close.follow(Corridor.Tracking.DAMPED).copy();
        require(damped.closeTracking() && damped.tracking == Corridor.Tracking.DAMPED
                        && damped.aim(p, v).equals(close.aim(p, v)),
                "damping must preserve the close guide across trial copies");
        var launch = new Cruise(input, map, 1).decide(true);
        require(launch.command() != null && !launch.targetKnown(), "flight-checked narrow departure");
        visible[0] = 96;
        require(new Cruise(input, map, 1).decide(false).command() == null, "short narrow frontier");
    }

    private enum Tunnel { CONTINUOUS, HAZARDOUS, OPEN_ENDS, ROLLING }

    // The passage closes after the launch proof. The last request must
    // stay unissued even when the entire approach floor is hazardous.
    private static void rocketReserve(int delay, int burn, Tunnel tunnel, boolean close) {
        boolean rolling = tunnel == Tunnel.ROLLING;
        boolean finite = rolling || tunnel == Tunnel.OPEN_ENDS;
        boolean hazard = tunnel == Tunnel.HAZARDOUS;
        var input = Scenario.parseTask("""
                flight 1
                known -512 -64 -512 512 319 512
                start GROUND 0.5 200 0.5 0 0 0 0 0
                gear 430 2 0
                target pad 0.5 200 150.5 0.6 0
                limits 1200 2 0.35 0.2
                """);
        boolean[] closed = {false};
        int[] edge = {144};
        var map = new Terrain(input.known(), c -> {
            if (rolling && c.z() >= edge[0]) return Block.UNKNOWN;
            // With open ends, geometry alone can still suggest a long detour.
            if (finite && (Math.abs(c.x()) > 10 || c.z() < -12 || c.z() > 162 || c.y() < 199 || c.y() > 212))
                return Block.AIR;
            if (c.y() == 199 && Math.abs(c.x()) <= 1 && Math.abs(c.z() - 150) <= 1)
                return GOAL;
            if (c.y() < 200) return hazard && c.z() > 3 ? RISK : WALL;
            return c.y() >= 212 || Math.abs(c.x()) >= 10 || closed[0] && c.z() == 80
                    ? WALL : Block.AIR;
        });
        var pilot = new Cruise(input, map, "11");
        var sim = new Replay(input, map);
        var f = sim.initial();
        int fire = -100;
        while (f.result() == Replay.Result.RUNNING) {
            // The pad becomes visible on approach, then unloads during a retreat.
            edge[0] = ((int) Math.floor(f.position().z() / 16) + 9) * 16;
            if (f.tick() == 8) closed[0] = close;
            var d = pilot.decide(delay % 2 == 1);
            if (d.command() == null || pilot.seekAlternate()) {
                require(close && (d.status().equals("ROCKET_RESERVE") || finite && pilot.seekAlternate())
                                && !pilot.awaitingCoast() && f.requested() == 1 && f.available() == 1,
                        "preserve a usable last rocket " + delay + "/" + burn + " " + d.status());
                var state = new Start(f.mode(), f.position(), f.velocity(), f.look());
                var alt = Diversion.find(input, f, pilot.ignitionHoldUntil(), state, 420,
                        c -> map.at(c.x(), c.y(), c.z()));
                require(alt.status().equals(hazard ? "NO_SITE" : "VERIFIED"), alt.status());
                return;
            }
            if (f.tick() == 0) require(pilot.estimate().enough(), "launch before closure");
            var cmd = d.command();
            if (cmd.actions().contains(Action.IGNITE)) {
                require(!close || fire < 0, "spent escape rocket");
                fire = f.tick() + 1;
            }
            int age = f.tick() + 1 - fire;
            f = sim.frame(sim.step(cmd.look(), cmd.actions(), age == 1, age == delay ? burn : 0));
            var observed = finite ? pilot.observeLive(f.velocity()) : pilot.observe(f.velocity());
            require(observed.position().equals(f.position()) && observed.velocity().equals(f.velocity())
                            && observed.result() == f.result(), "reserve forecast altered live state");
        }
        require(!close && f.result() == Replay.Result.SUCCESS, "open route " + f.result());
    }

    private static void brakingReserve(double distance, int rockets) {
        var input = Scenario.parseTask("""
                flight 1
                known -80 0 -80 80 160 80
                start GLIDE 0.5 103.68 %s 0 -0.095 0 0 0
                gear 430 2 0
                target pad 0.5 101 0.5 0.6 0
                limits 600 2 0.35 0.2
                """.formatted(.5 - distance));
        var map = new Terrain(input.known(), c -> c.y() < 101 ? GOAL : Block.AIR);
        var pilot = new Cruise(input, map, 1);
        var sim = new Replay(input, map);
        var f = sim.initial();
        while (f.result() == Replay.Result.RUNNING) {
            var d = pilot.decide(false);
            require(d.command() != null, d.status());
            var cmd = d.command();
            boolean first = f.pending();
            f = sim.frame(sim.step(cmd.look(), cmd.actions(), first, first ? 25 : 0));
            require(f.impact() == null || f.impact().horizontal() < Physics.MIN_SPEED,
                    "predicted approach cannot slide");
            var observed = pilot.observe(f.velocity());
            require(observed.position().equals(f.position()) && observed.velocity().equals(f.velocity())
                            && observed.result() == f.result(), "braking forecast mismatch");
        }
        require(f.result() == Replay.Result.SUCCESS && f.requested() == rockets,
                "brake only on a failing glide");
    }

    private static void changedPassage() {
        var input = task(160, 4);
        var edits = new HashMap<Cell, Block>();
        var map = new Terrain(input.known(), c -> {
            if (c.y() == 63 && c.z() == 160) return GOAL;
            if (c.y() < 64 || c.y() >= 88) return WALL;
            return edits.getOrDefault(c, Block.AIR);
        });
        var pilot = new Cruise(input, map, 1);
        var launch = pilot.decide(true);
        require(launch.command() != null && pilot.estimate().enough(), "open passage");
        // After the jump, even the very next movement must use live geometry.
        var f = pilot.observe(launch.preview().get(1).velocity());
        require(f.mode() == Mode.AIR, "jump before deployment");
        edits.put(new Cell(0, 65, 0), RISK);
        var blocked = pilot.decide(false);
        require(blocked.command() == null, "discard all preflight transitions on live terrain");
    }

    private static void partialRoof() {
        var task = task(160, 6);
        var start = task.start().position();
        var goal = task.target().center();
        var cap = new Block(Shape.PARTIAL, "", List.of(new Part(0, 0, 0, 1, .875, 1)));
        var map = new Terrain(task.known(), c -> {
            if (c.y() == 63 && c.z() == 160) return GOAL;
            if (c.y() == 88) return cap;
            // Keep the sealed partition beyond the local headroom probe.
            if (c.y() < 64 || c.y() > 88 || c.z() == 120) return WALL;
            return Block.AIR;
        });
        require(Corridor.enclosed(map, start, goal, 160, true, true), "partial corridor ceiling");
        require(Double.isFinite(Relief.headroom(map, start, goal, 160, true)), "partial headroom");
        var choice = new Cruise(task, map, 1).decide(false);
        require(choice.command() == null && choice.status().startsWith("CORRIDOR_"),
                "a partial ceiling cannot bypass a sealed passage");
        for (var block : List.of(Block.UNKNOWN, RISK)) {
            var unknown = new Terrain(task.known(), c -> c.y() == 88 ? block : Block.AIR);
            require(!Corridor.enclosed(unknown, start, goal, 160, true, true),
                    "unmodeled cells cannot establish a roof");
        }
    }

    private static void caveExit(int distance, int delay) {
        var input = task(distance, 12).withTarget(new Target("pad", new Vec(.5, 112, distance + .5), .6, 0));
        // A blind wall faces the destination. The only opening is behind the launch.
        var terrain = new Terrain(input.known(), c -> {
            if (c.y() == 111 && Math.abs(c.z() - distance) <= 1 && Math.abs(c.x()) <= 1) return GOAL;
            if (c.y() < 64 || c.y() < 112 && (c.z() > 9 || c.y() >= 84 && c.z() > -25)) return WALL;
            return Block.AIR;
        }, (x, z) -> z > -25 ? 112 : 64);
        var start = input.start().position();
        var goal = input.target().center();
        var closed = new Terrain(input.known(),
                c -> c.z() <= -25 ? Block.UNKNOWN : terrain.at(c.x(), c.y(), c.z()),
                (x, z) -> z > -25 ? 112 : UNKNOWN_HEIGHT);
        for (int stride = Corridor.COARSE; stride >= Corridor.CORNER_STEP; stride--)
            require(Corridor.escape(closed, start, goal, stride) == null, "unknown space is not an exit");
        // The far side of the wall is open to the sky. That says nothing
        // about how to leave the cave before the landing chunk arrives.
        var partial = new Terrain(input.known(),
                c -> c.z() > 80 ? Block.UNKNOWN : c.z() > 20 ? Block.AIR : terrain.at(c.x(), c.y(), c.z()),
                (x, z) -> z > 80 ? UNKNOWN_HEIGHT : z > 20 ? 64 : terrain.heights.applyAsInt(x, z));
        var pilot = new Cruise(input, partial, 1);
        var launch = pilot.decide(false);
        require(!launch.targetKnown() && launch.command() != null && pilot.corridorAim() != null
                && pilot.corridorAim().z() < 0, "open column beyond wall must not hide exit");
        flyCave(input, terrain, delay);
    }

    private static void bentExit(int delay) {
        var input = task(300, 12).withTarget(new Target("pad", new Vec(.5, 112, 300.5), .6, 0));
        // Three blocks of headroom. The first turn falls entirely between
        // coarse samples, before the roof begins to rise toward daylight.
        var terrain = new Terrain(input.known(), c -> {
            int x = c.x(), y = c.y(), z = c.z();
            if (y == 111 && Math.abs(z - 300) <= 1 && Math.abs(x) <= 1) return GOAL;
            if (y < 64) return WALL;
            if (y >= 112 || x >= 8) return Block.AIR;
            boolean stem = Math.abs(x) <= 2 && z <= 1 && z >= -5;
            boolean bend = x >= 0 && z <= -4 && z >= -5 - x;
            return (stem || bend) && y < 67 + Math.max(x, 0) ? Block.AIR : WALL;
        }, (x, z) -> x >= 8 ? 64 : 112);
        require(Corridor.escape(terrain, input.start().position(), input.target().center(), Corridor.COARSE)
                        == null,
                "coarse guide must miss the bend");
        flyCave(input, terrain, delay);
    }

    private static void flyCave(Scenario input, Terrain terrain, int delay) {
        var pilot = new Cruise(input, terrain, 1);
        var sim = new Replay(input, terrain);
        var state = sim.initial();
        int fire = -1000;
        boolean outside = false;
        while (state.result() == Replay.Result.RUNNING) {
            var d = pilot.decide(false);
            require(d.command() != null, "cave " + d.status() + " " + state.tick() + " " + state.position());
            if (state.tick() == 0) {
                require(pilot.corridorAim() != null && pilot.corridorAim().z() < 0, "backtrack to daylight");
                require(pilot.estimate().enough(), "cave estimate");
            }
            var c = d.command();
            if (c.actions().contains(Action.IGNITE)) fire = state.tick() + 1;
            int age = state.tick() + 1 - fire;
            state = sim.frame(sim.step(c.look(), c.actions(), age == 1, age == delay ? (delay == 1 ? 20 : 31) : 0));
            require(pilot.observe(state.velocity()).position().equals(state.position()), "cave drift");
            var p = state.position();
            outside |= p.y() > 112 && terrain.heights.applyAsInt((int) Math.floor(p.x()), (int) Math.floor(p.z())) == 64;
        }
        require(outside && state.result() == Replay.Result.SUCCESS, "cave " + state.result());
    }

    // A low passage hands off to final approach while the last rocket can
    // still push the pilot across the landing column for several ticks.
    private static void coveredTurn(int delay, int burn, int halfWidth) {
        int distance = 130;
        var input = task(distance, 8);
        var full = new Terrain(input.known(), c -> {
            if (Math.abs(c.x()) > halfWidth || c.y() >= 80) return WALL;
            if (c.y() == 63 && Math.abs(c.x()) <= 1 && Math.abs(c.z() - distance) <= 1) return GOAL;
            return c.y() < 64 ? WALL : Block.AIR;
        });
        var sim = new Replay(input, full);
        var state = sim.initial();
        int[] center = {0};
        var pilot = new Cruise(input, new Terrain(input.known(), c -> Math.abs(c.z() - center[0]) > 96
                ? Block.UNKNOWN : full.at(c.x(), c.y(), c.z())), 1);
        String label = "covered approach delay=" + delay + " burn=" + burn + " width=" + halfWidth;
        int fire = -100, powered = 0;
        while (state.result() == Replay.Result.RUNNING) {
            center[0] = (int) Math.floor(state.position().z());
            var decision = pilot.decide(false);
            var cmd = decision.command();
            require(cmd != null, label + " " + decision.status());
            if (cmd.actions().contains(Action.IGNITE)) fire = state.tick() + 1;
            if (state.thrust() && input.target().distance(state.position()) <= 9) {
                powered++;
                double turn = Math.abs(Math.IEEEremainder(cmd.look().yaw() - state.look().yaw(), 360));
                if (halfWidth >= 7) require(turn <= 30.01, label + " turn=" + turn);
            }
            int age = state.tick() + 1 - fire;
            state = sim.frame(sim.step(cmd.look(), cmd.actions(), age == Plan.ACK, age == delay ? burn : 0));
            var predicted = pilot.observeLive(state.velocity());
            require(predicted.position().equals(state.position()) && predicted.velocity().equals(state.velocity()),
                    label + " prediction drift");
        }
        require(state.result() == Replay.Result.SUCCESS && state.requested() <= 2, label + " " + state.result());
        if (burn == 27 || burn == 28) require(powered >= 12, label + " missing powered approach");
    }

    private static void slowFalling(int distance, int duration, Map<Integer, Integer> updates) {
        var base = task(distance, 8);
        var from = base.start();
        var start = new Start(Mode.GROUND, from.position(), Vec.ZERO, from.look(), .62f, duration);
        var input = new Scenario(base.known(), start, base.gear(), base.target(), base.limits(),
                2, List.of(), Map.of(), Set.of(), Map.of(), Set.of());
        var terrain = new Terrain(input.known(), c -> c.y() != 63 ? Block.AIR
                : c.x() == 0 && c.z() == distance ? GOAL : WALL);
        var pilot = new Cruise(input, terrain, 1);
        var real = new Replay(input, terrain);
        var state = real.initial();
        int fire = -100;
        while (state.result() == Replay.Result.RUNNING) {
            int tick = state.tick() + 1;
            var remaining = updates.get(tick);
            if (remaining != null) {
                require(pilot.updateSlowFalling(remaining), "slow falling update " + tick);
                real.slowFalling(remaining);
            }
            var d = pilot.decideLive(false, false);
            require(d.command() != null, "slow falling " + d.status() + " at " + tick);
            var command = d.command();
            if (command.actions().contains(Action.IGNITE)) fire = tick;
            state = real.frame(real.step(command.look(), command.actions(),
                    tick == fire + Plan.ACK, tick == fire + Plan.DELAY ? 31 : 0));
            var predicted = pilot.observeLive(state.velocity());
            require(state.position().equals(predicted.position()) && state.velocity().equals(predicted.velocity())
                    && state.slowFallingTicks() == predicted.slowFallingTicks(), "effect drift at " + tick);
        }
        require(state.result() == Replay.Result.SUCCESS && state.tick() < 800, "slow falling arrival " + state);
    }

    // A pad underneath a two-block overhang needs a turn outside the roof.
    private static void slowCoveredLanding() {
        var task = Scenario.parseTask("""
                flight 1
                known -40 0 -40 40 120 40
                start GLIDE 0.4 79 0.35 0 -0.39 0 0 90
                slow_falling 1200
                gear 300 0 0
                target pad 0.5 64 0.5 0.6 0
                limits 256 0 0.35 0.2
                """);
        var map = new Terrain(task.known());
        map.fill(0, new Box(new Cell(-3, 63, -3), new Cell(3, 63, 3)), GOAL);
        map.fill(0, new Box(new Cell(-1, 66, -1), new Cell(2, 67, 2)), WALL);
        var approach = Reachability.covered(task, 4032, map);
        require(approach.path() != null && approach.cost() <= 4032, "covered slow falling approach");
        var landing = new Replay(Plan.schedule(task, approach.path()), map).execute(f -> {});
        require(landing.result() == Replay.Result.SUCCESS && landing.requested() == 0, "covered touchdown");
    }

    static void main() {
        slowCoveredLanding();
        slowFalling(100, 0, Map.of(8, 80, 40, 105, 76, 0));
        slowFalling(320, Integer.MAX_VALUE, Map.of());
        steering();
        delayedImpulse();
        lateRemoval();
        climbAroundDeck(14, 3, true);
        climbAroundDeck(14, 0, false);
        climbAroundDeck(90, 3, false);
        // A single unsampled onset used to lead to a sliding touchdown.
        climbAroundDeck(8, 1, true);
        narrowFrontier();
        changedPassage();
        for (int delay = 1; delay <= 2; delay++)
            for (int burn = 20; burn <= 31; burn++) {
                rocketReserve(delay, burn, Tunnel.CONTINUOUS, true);
                rocketReserve(delay, burn, Tunnel.HAZARDOUS, true);
            }
        for (boolean close : new boolean[] {false, true}) {
            rocketReserve(3, 30, Tunnel.OPEN_ENDS, close);
            rocketReserve(5, 31, Tunnel.OPEN_ENDS, close);
            rocketReserve(7, 32, Tunnel.OPEN_ENDS, close);
            rocketReserve(1, 34, Tunnel.OPEN_ENDS, close);
            rocketReserve(1, 20, Tunnel.ROLLING, close);
            rocketReserve(3, 27, Tunnel.ROLLING, close);
            rocketReserve(7, 34, Tunnel.ROLLING, close);
        }
        brakingReserve(2.2, 0);
        brakingReserve(2.6, 1);
        partialRoof();
        CloseStudy.check();
        ShortApproachChecks.check();
        for (int delay = Plan.ACK; delay <= Plan.DELAY; delay++) {
            for (int burn = Plan.BURN; burn <= Plan.BURN + 11; burn++) coveredTurn(delay, burn, 14);
            // An actual wall can block the curve even after the room check.
            coveredTurn(delay, 27, 3);
            coveredTurn(delay, 28, 2);
        }
        VerticalApproachChecks.check();
        caveExit(150, 1);
        caveExit(300, 2);
        bentExit(1);
        bentExit(2);
        audit();
        ReliefChecks.check(task(640, 12));
        AirStudy.check();
        IgnitionStudy.check();
        CruiseStudy.check();
        EnclosureStudy.check();
        ExplorationChecks.check();
        BranchChecks.check();
        FlightLoopsChecks.check();
        FlightEscapeChecks.check();
        SteeringContinuityChecks.check();
        CoastPitchChecks.check();
        GlideBrakeChecks.check();
        CorridorTurnChecks.check();
        SweptClearanceChecks.check();
        BurnContinuationChecks.check();
        ForwardBoostChecks.check();
        NarrowPassageChecks.check();
        LowPassChecks.check();
        CoastChecks.check();
        CoastTurnChecks.check();
        CoastDiveChecks.check();
        LastImpulseChecks.check();
        RecoveryLandingChecks.check();
        DiversionPriorityChecks.check();
        LayeredBrakeChecks.check();
        CoveredBrakeChecks.check();
        ShaftGlideChecks.check();
        RollingShaftChecks.check();
        VisibleExitChecks.check();
        MazeChecks.check();
        MazeSmoothingChecks.check();
        MazeGateChecks.check();
        MazeRouteChecks.check();
        MazeFlightChecks.check();
        MazeDescentChecks.check();
        MazeClimbChecks.check();
        MazeTrackingChecks.check();
        MazeCoastChecks.check();
        StalledExplorationChecks.check();
        PassageStudy.check();
        ApproachStudy.check();
        onset();
        departure();
        coveredDeparture();
        ignitionCorner();
        ignitionLedge();
        ceiling();
        clearance();
        diagnostics();
        diversion();
        diversionRings();
        recovery();
        require(Cruise.mayLeaveOwner(new Vec(-.293, 1.456, -.692)), "observed self-hit");
        require(!Cruise.mayLeaveOwner(new Vec(-.276, 1.177, -.651)), "protected ascent");
        require(Cruise.mayLeaveOwner(new Vec(0, -1.6, 0)), "descending separation");
        for (int sign : new int[] {-1, 1}) {
            require(Cruise.mayLeaveOwner(new Vec(1.425 * sign, 0, 0)), "side separation");
            require(Cruise.mayLeaveOwner(new Vec(0, 0, 1.425 * sign)), "rotated separation");
            require(!Cruise.mayLeaveOwner(new Vec(1.42 * sign, 0, 1.42)), "box corner");
        }
        for (int tier = 1; tier <= 3; tier++) {
            for (int delay = 0; delay <= 2; delay++) {
                // Some 640-block flights now finish on the first rocket. Exercise
                // deferral and an unexpected second burnout on a longer route.
                for (int code = 0; code < 12; code++) {
                    flight(640, tier, code, delay, false);
                    flight(LONG_ROUTE, tier, code, delay, false);
                }
                flight(LONG_ROUTE, tier, -1, delay, false);
                flight(LONG_ROUTE, tier, -3, delay, false);
            }
        }
        orderedFuel();
        flight(640, 1, 0, 2, true);
        var input = task(640, 1);
        var view = new Window(640);
        var pilot = new Cruise(input, new Terrain(input.known(), view::read), 1);
        require(
                pilot.estimate().status().equals("ESTIMATE_SPENT"),
                "insufficient fuel " + pilot.estimate());
        require(!pilot.decide(true).targetKnown(), "unseen target");
        view.ceiling = true;
        var rejected = pilot.decide(false);
        require(
                rejected.status().equals("JUMP_BLOCKED")
                        && rejected.command() == null
                        && rejected.work() == 1
                        && rejected.evidence().cell().equals(new Cell(0, 66, 0)),
                "stale launch");
        view.ceiling = false;
        view.shaft = true;
        var vertical = pilot.decide(true);
        require(
                vertical.command() != null && vertical.preview().get(2).look().pitch() == -90,
                "vertical departure through an open shaft");
        var deep = task(96, 1);
        var floor = new Window(96);
        var well =
                new Terrain(
                        deep.known(),
                        c ->
                                Math.max(Math.abs(c.x()), Math.abs(c.z())) == 1
                                                && c.y() >= 64
                                                && c.y() <= 126
                                        ? WALL
                                        : floor.read(c));
        var trapped = new Cruise(deep, well, 1).decide(true);
        require(trapped.status().equals("DEPARTURE_SEARCH") && trapped.command() == null,
                "a vertical prefix cannot establish a way out of a deep shaft");
        var near = task(40, 2);
        var window = new Window(40);
        window.unsafe = true;
        require(
                new Cruise(near, new Terrain(near.known(), window::read), 1)
                        .decide(false)
                        .status()
                        .equals("TARGET_SUPPORT"),
                "changed support");
        System.out.println("Cruise checks passed");
    }

    private static void orderedFuel() {
        var input = task(640, 2);
        var map = new Terrain(input.known(), new Window(640)::read);
        for (var invalid : List.of("", "1", "123", "01", "14")) {
            try {
                new Cruise(input, map, invalid);
                throw new AssertionError("accepted invalid fuel schedule");
            } catch (IllegalArgumentException expected) {
                // Invalid stock must fail before launch.
            }
        }
        var uniform = new Cruise(input, map, 1);
        var pair = new Cruise(input, map, "11");
        require(uniform.estimate().equals(pair.estimate()), "same-tier estimate");
        require(uniform.decide(true).equals(pair.decide(true)), "same-tier preview and work");
        var mixed = new Cruise(input, map, "13").estimate();
        require(mixed.rockets() == 2 && !mixed.equals(pair.estimate()), "second minimum burn");
        var empty = task(640, 0);
        require(
                new Cruise(empty, map, "")
                        .decide(true)
                        .equals(new Cruise(empty, map, 1).decide(true)),
                "unpowered preview");
        for (int delay = 0; delay <= 2; delay++) {
            for (String order : List.of("132", "312", "213")) {
                flight(LONG_ROUTE, order.repeat(4), 0, delay, false);
                flight(LONG_ROUTE, order.repeat(4), 11, delay, false);
                flight(LONG_ROUTE, order.repeat(4), -1, delay, false);
            }
        }
    }

    private static void onset() {
        var far = task(640, 12);
        var window = new Window(640);
        // Only the earlier onset crosses this cell on the direct departure.
        // Reject that branch, but permit a different, fully checked heading.
        var gap = new Cell(0, 109, 27);
        var terrain = new Terrain(far.known(), c -> c.equals(gap) ? Block.UNKNOWN : window.read(c));
        var decision = new Cruise(far, terrain, 1).decide(true);
        require(
                decision.command() != null
                        && decision.preview().size() == 41
                        && decision.preview().get(2).look().yaw() != 0,
                "must steer around unknown early thrust path");
        for (int delay : new int[] {1, 2}) {
            for (int duration = 20; duration <= 31; duration++) {
                var pilot = new Cruise(far, terrain, 1);
                var world = new Replay(far, terrain);
                world.initial();
                for (int tick = 1; tick < decision.preview().size(); tick++) {
                    var c = pilot.decide(false).command();
                    require(c != null, "lost departure around unknown");
                    if (tick == 2)
                        require(
                                c.look().yaw() != 0 && c.actions().contains(Action.IGNITE),
                                "executed unchecked early thrust");
                    var f =
                            world.frame(
                                    world.step(
                                            c.look(),
                                            c.actions(),
                                            tick == 3,
                                            tick == 2 + delay ? duration : 0));
                    require(
                            f.result() == Replay.Result.RUNNING
                                    && f.position().equals(pilot.observe(f.velocity()).position()),
                            "entered unknown on departure");
                }
            }
        }
        var local =
                new Terrain(
                        far.known(),
                        c -> Math.abs(c.x()) <= 3 && Math.abs(c.z()) <= 3 && c.y() < 68
                                ? window.read(c)
                                : Block.UNKNOWN);
        var blocked = new Cruise(far, local, 1).decide(true);
        require(
                blocked.status().equals("UNKNOWN")
                        && blocked.command() == null
                        && blocked.preview().isEmpty()
                        && blocked.evidence().attempts() == 18,
                "every departure enters unobserved terrain");

        var near = task(55, 1);
        var map = new Terrain(near.known(), new Window(55)::read);
        for (double noise : new double[] {0, .0001}) {
            var pilot = new Cruise(near, map, 1);
            var real = new Replay(near, map);
            real.initial();
            for (int tick = 1; tick <= 3; tick++) {
                var d = pilot.decide(false);
                var c = d.command();
                require(d.targetKnown() && c != null, "visible departure");
                var actual =
                        real.frame(real.step(c.look(), c.actions(), tick == 3, tick == 3 ? 20 : 0));
                var measured =
                        tick == 3 ? actual.velocity().add(new Vec(noise, 0, 0)) : actual.velocity();
                var f = pilot.observe(measured);
                require(
                        f.position().equals(actual.position()),
                        "onset must not change displacement");
                if (tick == 3) {
                    require(f.requested() == 1 && !f.pending(), "confirmation at onset");
                    if (noise == 0)
                        require(
                                f.thrust() && f.boostLeft() == 30 && f.velocity().equals(measured),
                                "missed first impulse");
                    else
                        require(
                                !f.thrust()
                                        && Guidance.dist(f.velocity(), measured) > Guidance.NOISE,
                                "unexplained drift must reach the session guard");
                }
            }
        }
    }

    private static void departure() {
        var task = task(192, 8);
        // With the turn ending one tick early this well used to pass
        // preflight, then fail on the very next decision.
        var well =
                new Terrain(
                        task.known(),
                        c -> {
                            if (c.y() == 63)
                                return Math.abs(c.x()) <= 2 && c.z() >= 190 ? GOAL : WALL;
                            int radius = Math.max(Math.abs(c.x()), Math.abs(c.z()));
                            return radius >= 15 && radius < 18 && c.y() <= 145 ? WALL : Block.AIR;
                        });
        var refused = new Cruise(task, well, 1).decide(true);
        require(
                refused.command() == null
                        && refused.status().equals("DEPARTURE_SEARCH")
                        && refused.evidence().cause().equals("BLOCKED"),
                "reject before leaving the ground");

        class Ridge {
            Block roof = Block.AIR;

            Block read(Cell c) {
                if (c.y() == 63) return Math.abs(c.x()) <= 2 && c.z() >= 190 ? GOAL : WALL;
                if (c.y() >= 68 && roof != Block.AIR) return roof;
                return c.z() >= 4 && c.z() < 7 && c.y() <= 98 ? WALL : Block.AIR;
            }
        }
        // Returning to the bearing after 18 ticks runs into the ridge.
        // Climb alongside it through burnout, even when onset shifts.
        var ridge = new Ridge();
        var terrain = new Terrain(task.known(), ridge::read);
        for (int delay = 1; delay <= 2; delay++) {
            for (int burn = 30; burn <= 41; burn++) {
                var pilot = new Cruise(task, terrain, 2);
                var world = new Replay(task, terrain);
                var f = world.initial();
                var jump = pilot.decide(true);
                var frames = jump.preview();
                require(
                        jump.command() != null
                                && jump.command().actions().equals(Set.of(Action.JUMP)),
                        "jump before extended climb");
                while (f.result() == Replay.Result.RUNNING) {
                    var d = f.tick() == 0 ? jump : pilot.decide(f.tick() == 1);
                    var c = d.command();
                    require(c != null, d.status() + " after jump " + f.tick());
                    if (f.tick() == 1) {
                        require(
                                c.actions().equals(Set.of(Action.DEPLOY, Action.IGNITE))
                                        && d.preview().equals(frames.subList(1, frames.size())),
                                "jump must cover full deployment check");
                    }
                    int tick = f.tick() + 1;
                    f =
                            world.frame(
                                    world.step(
                                            c.look(),
                                            c.actions(),
                                            tick == 3,
                                            tick == 2 + delay ? burn : 0));
                    require(
                            pilot.observe(f.velocity()).position().equals(f.position()),
                            "departure drift");
                }
                require(
                        f.result() == Replay.Result.SUCCESS && f.requested() == 1,
                        "ridge crossing");
            }
        }
        // A changed view after the jump must still prevent deployment.
        for (var roof : List.of(Block.UNKNOWN, RISK, WALL)) {
            var pilot = new Cruise(task, terrain, 2);
            var d = pilot.decide(true);
            pilot.observe(d.preview().get(1).velocity());
            ridge.roof = roof;
            var stopped = pilot.decide(false);
            String reason = roof == WALL ? "BLOCKED" : roof.shape().name();
            require(
                    stopped.command() == null && stopped.evidence().cause().equals(reason),
                    "changed departure " + stopped);
            ridge.roof = Block.AIR;
        }
    }

    // A late client impulse clears the jamb by one centimetre. The
    // independent server momentum clips it on the X substep of the turn.
    private static void ignitionCorner() {
        // At -90 degrees rounded sight still steers. Shift the launch by the
        // measured difference at tick 8 to keep the same centimetre gap.
        double x = Physics.MODEL == Physics.Model.ROUNDED ? .602 : .5;
        var input = task(120, 1, x);
        var wall = new Cell(5, 66, 0);
        var map = new Terrain(input.known(), c -> c.equals(wall) || c.y() < 64 ? WALL : Block.AIR);
        var sim = new Replay(input, map);
        var f = sim.initial();
        var exit = new Launch.Exit(0, 3, 18, 31, Math.toRadians(102.34654));
        Vec lead = null;
        for (int tick = 1; tick <= 8; tick++) {
            var c = exit.command(f);
            var before = f;
            f = sim.frame(sim.step(c.look(), c.actions(), tick == 3, tick == 4 ? 31 : 0));
            require(f.result() == Replay.Result.RUNNING, "client corner " + f);
            if (tick == 1) continue;
            var server = Physics.glide(lead == null ? before.velocity() : lead, c.look(), true);
            lead = server.velocity();
            var hit = sim.checkLateral(before, server.move());
            require(hit == (tick == 8 ? Replay.Result.BLOCKED : Replay.Result.RUNNING),
                    "server corner " + tick + " " + hit);
        }
        require(f.position().x() < 4.7 && f.position().x() > 4.68, "jamb clearance");
    }

    private static void ignitionLedge() {
        var input = task(120, 1);
        var ledge = new Cell(0, 64, 1);
        var map = new Terrain(input.known(), c -> c.equals(ledge) || c.y() < 64 ? WALL : Block.AIR);
        var sim = new Replay(input, map);
        var look = new Physics.Look(0, 0);
        sim.initial();
        var jump = sim.frame(sim.step(look, Set.of(Action.JUMP)));
        var ahead = Physics.glide(jump.velocity(), look, true);
        var launch = sim.frame(sim.step(look, Set.of(Action.DEPLOY, Action.IGNITE)));
        var client = sim.frame(sim.step(look, Set.of(), true, 0));
        var server = Physics.glide(ahead.velocity(), look, true);
        require(client.result() == Replay.Result.RUNNING && client.position().y() > 65
                && launch.position().y() + server.move().y() < 65, "ignition heights straddle ledge");
        require(sim.checkLateral(launch, server.move()) == Replay.Result.BLOCKED,
                "early thrust hits the ledge below the client");

        // With an upward impulse the moving player clears the ledge. The
        // coasting one drops below the rim but is still in the launch column.
        sim = new Replay(input, map);
        sim.initial();
        jump = sim.frame(sim.step(look, Set.of(Action.JUMP)));
        var up = new Physics.Look(0, -60);
        Vec lead = jump.velocity();
        var coast = jump;
        for (int tick = 2; tick <= 8; tick++) {
            var before = coast;
            coast = sim.frame(sim.step(up, tick == 2 ? Set.of(Action.DEPLOY, Action.IGNITE) : Set.of(),
                    tick == 3, 0));
            server = Physics.glide(lead, up, true);
            lead = server.velocity();
            require(coast.result() == Replay.Result.RUNNING
                    && sim.checkLateral(before, server.move()) == Replay.Result.RUNNING,
                    "coasting and powered heights must stay paired at " + tick);
        }
        require(coast.position().y() < 65 && coast.position().z() < .7, "stationary coast beside ledge");
    }

    private static void coveredDeparture() {
        var task = Scenario.parseTask("""
                flight 1
                known -80 0 -80 80 319 120
                start GROUND 0.5 64 0.5 0 0 0 0 0
                gear 420 1 0
                target pad 0.5 78 40.5 0.6 0
                limits 550 1 0.35 0.2
                """);
        // Fly away from the goal first. The roof only opens over the far
        // half of the tunnel. The floor extends all the way to the opening.
        class Tunnel {
            int height;
            Block gate = Block.AIR;

            Block read(Cell c) {
                int x = Math.abs(c.x()), y = c.y() - 64, z = -c.z();
                if (y >= 14) return Block.AIR;
                if (y < 0) return WALL;
                if (y == 13 && x <= 1 && Math.abs(z + 40) <= 1) return GOAL;
                if (x == 0 && z == 0 && y < 3) return Block.AIR;
                if (x <= 1 && z >= 1 && z <= 10 && (y < height || z > 5))
                    return z == 2 ? gate : Block.AIR;
                return WALL;
            }
        }
        var tunnel = new Tunnel();
        var terrain = new Terrain(task.known(), tunnel::read);
        for (int height : new int[] {3, 1}) {
            tunnel.height = height;
            int fire = height == 3 ? 4 : 8;
            // A short glide before ignition keeps the high passage usable
            // through the full onset window. The low pass has less time.
            for (int delay = 1; delay <= (height == 3 ? 10 : 2); delay++) {
                for (int burn = 20; burn <= 31; burn++) {
                    var pilot = new Cruise(task, terrain, 1);
                    var real = new Replay(task, terrain);
                    var f = real.initial();
                    var jump = pilot.decide(true);
                    require(jump.command() != null && jump.preview().size() == fire + 39
                            && pilot.estimate().enough(), "covered launch " + jump.status());
                    boolean turned = false;
                    while (f.result() == Replay.Result.RUNNING) {
                        int tick = f.tick() + 1;
                        var d = tick == 1 ? jump : pilot.decide(tick <= fire);
                        if (tick <= fire)
                            require(d.preview().equals(jump.preview().subList(tick - 1, fire + 39)),
                                    "changed prefix before ignition " + tick);
                        var c = d.command();
                        require(c != null && c.actions().contains(Action.DEPLOY) == (tick == 2)
                                && c.actions().contains(Action.IGNITE) == (tick == fire),
                                "covered timing " + tick + " " + d.status());
                        if (tick == fire && height == 1)
                            require(f.velocity().y() < 0, "ignite after the apex");
                        f = real.frame(real.step(c.look(), c.actions(), tick == fire + 1,
                                tick == fire + delay ? burn : 0));
                        if (f.position().z() < -5 && f.position().y() >= 78) turned = true;
                        var predicted = pilot.observe(f.velocity());
                        require(predicted.position().equals(f.position())
                                && predicted.velocity().equals(f.velocity()), "exit drift");
                    }
                    require(turned && f.result() == Replay.Result.SUCCESS && f.requested() == 1,
                            "missed exit " + f);
                }
            }
        }
        // Remove the opening after deployment but before the delayed use.
        for (var gate : List.of(WALL, RISK, Block.UNKNOWN)) {
            var pilot = new Cruise(task, terrain, 1);
            for (int i = 1; i < 8; i++)
                pilot.observe(pilot.decide(true).preview().get(1).velocity());
            tunnel.gate = gate;
            require(pilot.decide(false).command() == null, "stale exit " + gate);
            require(new Cruise(task, terrain, 1).decide(true).command() == null, "sealed " + gate);
            tunnel.gate = Block.AIR;
        }
    }

    private static void ceiling() {
        var base = task(480, 1);
        var glide =
                new Scenario(
                        base.known(),
                        new Start(Mode.GLIDE, new Vec(.5, 100, .5), new Vec(0, 1, .3),
                                new Physics.Look(0, -90)),
                        new Gear(400, 1, 18),
                        base.target(),
                        base.limits(),
                        2,
                        List.of(),
                        Map.of(),
                        Set.of(),
                        Map.of(),
                        Set.of());
        // The last predicted move reaches column 19. Hide just that far end
        // to distinguish a shorter climb from a shorter safety check.
        for (int edge : new int[] {96, 19}) {
            var map = new Terrain(glide.known(), c -> {
                if (c.z() >= edge) return Block.UNKNOWN;
                return c.y() == 112 || c.z() >= 3 && c.y() <= 105 ? WALL : Block.AIR;
            });
            var d = new Cruise(glide, map, 1).decide(true);
            require(d.command() != null && d.command().actions().isEmpty()
                            && d.preview().size() == 19 && !d.targetKnown(),
                    "full powered preview");
            var end = d.preview().getLast();
            if (edge == 96) {
                require(d.command().look().pitch() == -90 && end.look().pitch() == 0
                                && end.position().z() >= 19 && end.position().y() >= 106
                                && end.position().y() + GLIDING < 112,
                        "level under the ceiling");
            } else {
                require(d.command().look().pitch() == 90
                                && end.position().z() + HALF_WIDTH < edge,
                        "brake before entering the unknown");
            }
        }
    }

    private static void clearance() {
        var base = task(480, 1);
        var start = new Start(Mode.GLIDE, new Vec(.5, 128, .5), new Vec(0, 0, .6),
                new Physics.Look(0, 0));
        var glide = new Scenario(
                base.known(), start, new Gear(400, 1, 10), base.target(), base.limits(),
                2, List.of(), Map.of(), Set.of(), Map.of(), Set.of());
        // A one-block slot leaves only .2 on each side. It cannot satisfy
        // the soft preference, but both first-step thrust outcomes are safe.
        var slot = new Terrain(glide.known(),
                c -> c.z() > 96 ? Block.UNKNOWN : c.x() == 0 ? Block.AIR : WALL);
        var gap = new Clearance(slot);
        gap.move(start.position(), start.position().add(new Vec(0, .4, 2)));
        require(Math.abs(gap.gap() - .2) < 1e-12, "slot margin");
        for (boolean expiry : new boolean[] {false, true}) {
            var pilot = new Cruise(glide, slot, 1);
            var d = pilot.decide(true);
            require(d.command() != null && d.command().actions().isEmpty()
                            && d.preview().size() == 19 && d.preview().getLast().position().z() > 10,
                    "use the verified fallback through a narrow slot");
            var sim = new Replay(glide, slot);
            sim.initial();
            if (expiry) sim = sim.coast();
            var c = d.command();
            var f = sim.frame(sim.step(c.look(), c.actions()));
            var observed = pilot.observe(f.velocity());
            require(observed.equals(f) && (expiry || d.preview().get(1).equals(f)),
                    "fallback must retain its own observation and preview");
        }
    }

    private static void diagnostics() {
        var input = task(40, 2);
        var view = new Window(40);
        var edits = new HashMap<Cell, Block>();
        var map = new Terrain(input.known(), cell -> edits.getOrDefault(cell, view.read(cell)));
        var pilot = new Cruise(input, map, 1);
        for (int y = 63; y <= 65; y++) {
            var cell = new Cell(0, y, 40);
            edits.put(cell, y == 63 ? Block.AIR : WALL);
            var d = pilot.decide(false);
            require(
                    d.status().equals(y == 63 ? "TARGET_SUPPORT" : "TARGET_CLEARANCE")
                            && d.evidence().cell().equals(cell)
                            && d.command() == null,
                    "pad geometry");
            edits.put(cell, Block.UNKNOWN);
            if (y != 63)
                require(pilot.decide(false).status().equals("TARGET_UNKNOWN"), "unknown clearance");
            edits.clear();
        }
        var start = new Cell(0, 63, 0);
        for (var block : List.of(Block.AIR, Block.UNKNOWN, RISK)) {
            edits.put(start, block);
            String reason = block == Block.AIR ? "NO_SUPPORT" : block.shape().name();
            require(
                    pilot.decide(false).status().equals("START_" + reason),
                    "stale start " + reason);
            require(
                    new Cruise(input, map, 1).decide(false).status().equals("START_" + reason),
                    "start " + reason);
        }
        edits.clear();
        view.shaft = true;
        edits.put(new Cell(0, 67, 0), WALL);
        var trapped = pilot.decide(false);
        require(
                trapped.status().equals("DEPARTURE_SEARCH")
                        && trapped.evidence().attempts() == 18
                        && trapped.evidence().tick() > 1,
                "sampled departure " + trapped.status());
        edits.clear();
        view.shaft = false;
        var c = pilot.decide(false).command();
        var sim = new Replay(input, map);
        sim.initial();
        for (int t = 1; t <= 2; t++) {
            var actual = sim.frame(sim.step(c.look(), c.actions()));
            pilot.observe(actual.velocity());
            if (t == 1) c = pilot.decide(false).command();
        }
        edits.put(new Cell(0, 64, 0), WALL);
        var blocked = pilot.decide(false);
        require(
                blocked.status().equals("ROUTE_SEARCH") && blocked.command() == null,
                "in-flight rejection");
    }

    private static void diversion() {
        var input = task(640, 12);
        var start = new Start(Mode.GLIDE, new Vec(.5, 98, .5), Vec.ZERO, new Physics.Look(0, 0));
        var glide =
                new Scenario(
                        input.known(),
                        start,
                        input.gear(),
                        input.target(),
                        input.limits(),
                        2,
                        List.of(),
                        Map.of(),
                        Set.of(),
                        Map.of(),
                        Set.of());
        var state = new Replay(glide).initial();
        var blocks = new HashMap<Cell, Block>();
        java.util.function.Function<Cell, Block> read =
                cell -> blocks.getOrDefault(cell, Block.AIR);
        require(
                Diversion.find(glide, state, 0, start, 400, read).status().equals("NO_SITE"),
                "void");
        for (var remote : List.of(new Cell(-32, 65, 0), new Cell(0, 65, 32))) {
            blocks.put(remote, WALL);
            var distant = Diversion.find(glide, state, 0, start, 400, read);
            require(
                    distant.route() != null && distant.route().site().support().equals(remote),
                    "expanded search " + distant.status());
            blocks.clear();
        }
        for (int x = -2; x <= 2; x++)
            for (int z = -2; z <= 2; z++) blocks.put(new Cell(x, 70, z), WALL);
        var island = new Cell(4, 70, 0);
        blocks.put(island, WALL);
        blocks.put(new Cell(-4, 62, 0), WALL);
        blocks.put(new Cell(8, 85, 0), RISK);
        blocks.put(new Cell(8, 84, 0), WALL);
        var near = new Vec(.5, 71, .5);
        var neighborhood = new Terrain(input.known(), read);
        blocks.put(new Cell(0, 71, 0), WALL);
        var pads = Diversion.nearby(neighborhood, near, start.position());
        require(pads.size() == 3 && pads.getFirst().center().equals(near.withY(72)),
                "prefer the top of a buried destination");
        var nearby = Diversion.find(glide, state, 0, start, 400, read, pads);
        require(nearby.route() != null && nearby.route().site().equals(pads.getFirst()),
                "verified glide to nearby support");
        blocks.remove(new Cell(0, 71, 0));
        var find = Diversion.find(glide, state, 0, start, 400, read);
        require(
                find.route() != null
                        && find.route().site().support().equals(island)
                        && find.route().site().openSides() == 8,
                "prefer high isolated support " + find.status());
        var route = find.route();
        var map = new Terrain(input.known(), c -> route.site().label(c, read.apply(c)));
        var real = new Replay(route.task(), map);
        var frame = real.initial();
        for (var c : route.path()) {
            require(c.actions().isEmpty(), "no backup rocket");
            frame = real.frame(real.step(c.look(), c.actions()));
        }
        require(
                frame.result() == Replay.Result.SUCCESS
                        && frame.stable() == 20
                        && route.task().target().distance(frame.position()) <= .16,
                "verified alternate");
        blocks.put(island, Block.UNKNOWN);
        var changed = new Cruise(route.task(), map, 1).decide(false);
        require(
                changed.command() == null && changed.status().equals("TARGET_UNKNOWN"),
                "stale alternate");
        blocks.clear();
        var isolated = new Cell(2, 70, 1);
        blocks.put(isolated, WALL);
        blocks.put(new Cell(0, 70, 13), WALL);
        for (var hazard : List.of(RISK, Block.UNKNOWN, WALL)) {
            blocks.put(new Cell(1, 72, 1), hazard);
            require(Diversion.nearby(neighborhood, near, start.position()).stream()
                            .noneMatch(site -> site.support().equals(isolated)),
                    "reject obstructed, dangerous or unknown landing " + hazard);
        }
        blocks.remove(new Cell(1, 72, 1));
        require(Diversion.nearby(neighborhood, near, start.position()).size() == 1,
                "exclude distant pad");
        require(
                Diversion.find(glide, state, 2, start, 400, read).status().equals("NOT_COASTING"),
                "hold");
        require(
                Diversion.find(glide, state, 0, start, 3, read).status().equals("NO_RESERVE"),
                "wear");
        var powered = new Replay(glide);
        powered.initial();
        var pending = powered.frame(powered.step(start.look(), Set.of(Action.IGNITE)));
        require(
                Diversion.find(glide, pending, 0, start, 400, read).status().equals("NOT_COASTING"),
                "pending");
        var on = powered.frame(powered.step(start.look(), Set.of(), true, 20));
        require(
                Diversion.find(glide, on, 0, start, 400, read).status().equals("NOT_COASTING"),
                "thrust");
    }

    private static void diversionRings() {
        var glide = Scenario.parseTask("""
                flight 1
                known -128 -64 -128 128 319 768
                start GLIDE 0.5 98 0.5 0 -0.15 0.9 0 0
                gear 400 12 0
                target pad 0.5 98 640.5 0.6 0 1
                limits 7940 12 0.35 0.2
                """);
        var start = glide.start();
        var frame = new Replay(glide).initial();
        // The high pad behind the glider is clear, but costs more height than we have.
        var inner = new Diversion.Site(new Cell(8, 96, -4), 8);
        var outer = new Diversion.Site(new Cell(0, 65, 20), 8);
        var blocks = Map.of(inner.support(), WALL, outer.support(), WALL);
        java.util.function.Function<Cell, Block> read = c -> blocks.getOrDefault(c, Block.AIR);
        var miss = Diversion.find(glide, frame, 0, start, 400, read, List.of(inner));
        var direct = Diversion.find(glide, frame, 0, start, 400, read, List.of(outer));
        require(miss.status().equals("NO_ROUTE") && direct.route() != null, "explicit sites only");
        var expanded = Diversion.find(glide, frame, 0, start, 400, read);
        require(direct.route().equals(expanded.route()) && expanded.tried() == 2
                        && expanded.candidates() == 2 && expanded.work() == miss.work() + direct.work(),
                "expand after failed inner glide, retaining the verified path and cost");

        // Four missed approaches across two rings exhaust the shared budget before ring three.
        var pads = Set.of(inner.support(), new Cell(-8, 96, -4), new Cell(16, 96, -12),
                new Cell(-16, 96, -12), new Cell(0, 65, 36));
        var exhausted = Diversion.find(glide, frame, 0, start, 400,
                c -> pads.contains(c) ? WALL : Block.AIR);
        require(exhausted.status().equals("BUDGET") && exhausted.route() == null
                        && exhausted.tried() == 4 && exhausted.candidates() == 4,
                "do not reset the verification budget or scan another ring");
    }

    private static void recovery() {
        // Lose the destination immediately after use. Check both onset
        // ticks, early extinction and both ends of each normal burn window.
        for (int tier = 1; tier <= 3; tier++)
            for (int delay : new int[] {1, 2})
                for (int burn : new int[] {3, 10 * (tier + 1), 10 * (tier + 1) + 11}) {
                    var input = task(40, 2);
                    var view = new Window(40);
                    var map = new Terrain(input.known(), view::read);
                    var pilot = new Cruise(input, map, tier);
                    var sim = new Replay(input, map);
                    sim.initial();
                    for (int t = 1; t <= 2; t++) {
                        var c = pilot.decide(false).command();
                        pilot.observe(sim.frame(sim.step(c.look(), c.actions())).velocity());
                    }
                    view.unsafe = true;
                    require(pilot.awaitingCoast(), "missing acknowledgement");
                    int t = 0;
                    while (pilot.awaitingCoast()) {
                        require(++t <= 56, "unbounded hold");
                        require(pilot.decide(false).command() == null, "lost target");
                        var c = pilot.waitForCoast().command();
                        require(c != null && c.actions().isEmpty(), "hold without ignition");
                        var f = sim.frame(sim.step(c.look(), c.actions(), t == 1,
                                t == delay ? burn : 0));
                        var predicted = pilot.observe(f.velocity());
                        require(f.position().equals(predicted.position())
                                && f.velocity().equals(predicted.velocity())
                                && f.result() == Replay.Result.RUNNING, "hold physics");
                    }
                    require(t >= delay + burn - 1 && pilot.frame().requested() == 1,
                            "premature handoff or new ignition");
                }

        var input = task(640, 1);
        var bounds = new Box(new Cell(-128, -64, -128), new Cell(128, 800, 800));
        for (int h : new int[] {10, 40, 100, 160, 320, 520, 650})
            for (var v : List.of(Vec.ZERO, new Vec(0, -.2, 1.4), new Vec(.3, 1, 1.1),
                    new Vec(1, -1, .1))) {
                var start = new Start(Mode.GLIDE, new Vec(.5, h + 64, .5), v, new Physics.Look(0, 0));
                var flight = new Scenario(bounds, start, input.gear(), input.target(),
                        input.limits(), 2, List.of(), Map.of(), Set.of(), Map.of(), Set.of());
                var frame = new Replay(flight).initial();
                var result = Diversion.find(flight, frame, 0, start, 40,
                        c -> c.y() <= 63 ? WALL : Block.AIR);
                require(result.route() != null && result.route().path().size() <= 740,
                        "alternate at height " + h + " " + v + " " + result.status());
            }
    }
}
