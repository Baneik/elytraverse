package elytraverse.fabric;

import elytraverse.client.Place;
import elytraverse.core.Cruise;
import elytraverse.core.Diversion;
import elytraverse.core.FlightPolicy;
import elytraverse.core.Guidance;
import elytraverse.core.Physics;
import elytraverse.core.Plan;
import elytraverse.core.Planner;
import elytraverse.core.Replay;
import elytraverse.core.Scenario;
import elytraverse.core.Terrain;
import elytraverse.core.Vec;

import elytraverse.client.Preflight;
import elytraverse.client.FlightMonitor;

import static elytraverse.fabric.Controls.*;
import static elytraverse.fabric.Elytraverse.*;
import static elytraverse.fabric.Journal.Sample;
import static elytraverse.core.Scenario.*;

import static java.lang.Math.*;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import java.util.*;
import java.util.concurrent.*;

/** One explicit opt-in. An invalidation always discards the entire session. */
final class Session {
    private record Solution(FlightPolicy.Report report, FlightPolicy.Path preview, long nanos) {}

    final Minecraft mc;
    final ClientLevel world;
    final LocalPlayer player;
    Journal log;
    Survey survey;
    Scenario task;
    FlightPolicy.Path preview;
    FlightPolicy.Cursor cursor;
    private FlightPolicy policy;
    private Cruise cruise;
    private Diversion.Route diversion;
    private int divertedAt, nextReserveCheck;
    private Map<Terrain.Cell, Terrain.Block> observed = new LinkedHashMap<>();
    private Map<Terrain.Column, Integer> heights = new LinkedHashMap<>();
    private Preflight prepared;
    private int catchUp;
    boolean seen;
    private Cruise.Evidence evidence;
    private long totalWork;
    private Future<Solution> pending;
    private int stable, age, launchTick;
    private String invalid;
    private Sample before, last;
    private Control cmd;
    boolean requested;
    boolean recording, autoLimit;
    private RocketSupply supply;
    private int inventoryCount;
    private String levels = "";
    Place point;
    private final boolean airborne;
    private final Integer floor;
    private Place candidate;
    private int candidateUntil;
    int spent;
    FlightCamera camera;
    int launchAt, estimateCount;
    private final ArrayDeque<Vec> trail = new ArrayDeque<>();

    Session(Minecraft mc, Place point) {
        this.mc = mc;
        this.point = point;
        player = mc.player;
        world = mc.level;
        var settings = Settings.INSTANCE;
        floor = settings.endurance && world.dimension() == net.minecraft.world.level.Level.OVERWORLD
                ? settings.cycleFloor : null;
        airborne = automatic() && player.isFallFlying() && !player.onGround();
        if (automatic()) launchAt = player.tickCount + (airborne ? 0 : Settings.INSTANCE.delay);
    }

    boolean automatic() {
        return point != null;
    }

    int remainingDelay() {
        return Math.max(0, launchAt - player.tickCount);
    }

    String rocketLimit(int total) {
        return autoLimit && supply != null && supply.reusable ? "∞" : Integer.toString(total);
    }

    boolean flying() {
        return cursor != null || cruise != null;
    }

    void releaseCamera(boolean align) {
        if (camera == null) return;
        camera.release(this, align);
        camera = null;
    }

    boolean diverting() {
        return diversion != null;
    }

    boolean standing() {
        return stable > 0;
    }

    Replay.Frame current() {
        return cruise == null ? cursor.frame() : cruise.frame();
    }

    private Cruise launch() {
        // Airborne probes run in this same tick. A ground countdown can span
        // chunk loads and edits, so re-read every input before reusing a trial.
        if (prepared != null && (prepared.task().start().mode() == Mode.GLIDE || prepared.matches(survey))) {
            observed = prepared.cells();
            heights = prepared.columns();
            return prepared.pilot();
        }
        prepared = null;
        observed.clear();
        heights.clear();
        return new Cruise(
                task,
                new Terrain(task.known(), c -> observed.computeIfAbsent(c, this::read),
                        diversion == null ? survey.heights(heights) : null),
                diversion == null ? levels : "",
                diversion == null ? survey.cycleFloor : null);
    }

    private Terrain.Block read(Terrain.Cell cell) {
        var block = survey.read(cell);
        return diversion == null ? block : diversion.site().label(cell, block);
    }

    private Preflight probe(Survey view, int ticks, String order) {
        return Preflight.plan(view, view.freeze(ticks), order, view.cycleFloor);
    }

    // Only re-run a failed ground probe if a chunk it actually read has arrived.
    // A distant goal outside the tracking view must never hold the countdown.
    private Preflight waiting;
    private final Set<ChunkPos> missing = new HashSet<>();
    private int waitUntil, quietUntil, loaded;

    private void groundProbe() {
        int now = player.tickCount;
        if (waiting != null) {
            // The search frontier can move as a batch of chunks arrives. Avoid
            // choosing a path through an intermediate, still changing snapshot.
            var chunks = world.getChunkSource();
            if (loaded != chunks.getLoadedChunksCount()) {
                loaded = chunks.getLoadedChunksCount();
                quietUntil = now + 8;
            }
            boolean changed = missing.stream().anyMatch(c ->
                    chunks.getChunk(c.x(), c.z(), ChunkStatus.FULL, false) != null);
            if (now < waitUntil && (!changed || now < quietUntil)) return;
            var previous = waiting;
            waiting = null;
            missing.clear();
            log.event("terrainWaitEnd", "retry", changed);
            prepare(changed ? probe(survey, Survey.MAX_TICKS, levels) : previous);
            return;
        }
        var result = probe(survey, Survey.MAX_TICKS, levels);
        boolean incomplete = switch (result.status()) {
            case "CORRIDOR_PREFIX", "CORRIDOR_SEARCH", "UNKNOWN", "TARGET_UNKNOWN",
                    "START_UNKNOWN", "JUMP_UNKNOWN" -> true;
            default -> false;
        };
        if (incomplete) {
            var view = ChunkTrackingView.of(player.chunkPosition(),
                    mc.options.getEffectiveRenderDistance());
            result.cells().forEach((cell, block) -> {
                if (block.shape() != Terrain.Shape.UNKNOWN) return;
                var chunk = new ChunkPos(cell.x() >> 4, cell.z() >> 4);
                if (view.contains(chunk)) missing.add(chunk);
            });
            if (!missing.isEmpty()) {
                waitUntil = now + 100;
                waiting = result;
                log.event("terrainWait", "reason", result.status(), "missing", missing.size(),
                        "work", result.decision().work(), "nanos", result.nanos());
                return;
            }
        }
        prepare(result);
    }

    private void prepare(Preflight probe) {
        task = probe.task();
        var d = probe.decision();
        seen = d.targetKnown();
        evidence = d.evidence();
        var estimate = probe.estimate();
        String status = probe.status();
        log.event(
                "plan",
                "status",
                status,
                "work",
                d.work(),
                "nanos",
                probe.nanos(),
                "targetKnown",
                seen,
                "estimate",
                estimate,
                "evidence",
                d.evidence(),
                "points",
                d.preview().size());
        log.departure(task, probe.cells(), probe.columns(), levels, survey.cycleFloor);
        if (probe.landing() != task.target()) {
            log.event("support", "tick", 0, "feet", probe.landing().center());
            task = task.withTarget(probe.landing());
            if (automatic() && task.start().mode() == Mode.GROUND
                    && !probe.landing().outside(position(player))
                    && FlightMonitor.atLandingHeight(player.getY(), probe.landing().center().y())) {
                stop("ALREADY_HERE");
                return;
            }
        }
        if (!status.equals("PREFIX")) {
            stop("PLAN_" + status);
            return;
        }
        prepared = probe;
        preview = new FlightPolicy.Path(List.of(), d.preview());
        estimateCount = estimate.rockets();
        String budget = "烟花预估 " + estimateCount + "/" + rocketLimit(survey.count);
        if (survey.cycleFloor != null) budget = "长距节省 · " + budget;
        if (spent == 0 && inventoryCount > survey.count && (supply == null || !supply.reusable))
            budget += " · 总库存 " + inventoryCount;
        if (automatic()) {
            notifyPlayer(
                    mc,
                    point.coords()
                            + " · "
                            + round(task.target().distance(task.start().position()))
                            + " 格"
                            + (seen ? "" : " · §e落点待复核§r")
                            + " · "
                            + budget);
            return;
        }
        notifyPlayer(
                mc,
                destination()
                        + (seen ? " · 落点已加载" : " · 目标区块尚未加载")
                        + " · 仅预览起飞段 · "
                        + budget
                        + " · "
                        + instructions());
    }

    private String instructions() {
        return automatic()
                ? "预检通过，倒计时结束自动起飞 · " + FlightKeys.INTERRUPT.instruction() + " 取消"
                : FlightKeys.DESTINATION.instruction()
                        + " 起飞，"
                        + FlightKeys.INTERRUPT.instruction()
                        + " 取消";
    }

    Target landing() {
        return cruise == null ? task.target() : cruise.target();
    }

    private String destination() {
        var goal = landing().center();
        return "目标脚底 ("
                + (int) floor(goal.x())
                + ", "
                + (goal.y() == floor(goal.y()) ? Integer.toString((int) goal.y()) : Double.toString(goal.y()))
                + ", "
                + (int) floor(goal.z())
                + ") · 水平 "
                + round(task.target().distance(task.start().position()))
                + " 格";
    }

    private Control update() {
        if (current().tick() != 0) observed.clear();
        if (prepared == null) heights.clear();
        long start = System.nanoTime();
        var display = Settings.INSTANCE;
        boolean reused = prepared != null;
        var d = reused ? prepared.decision() : cruise.decide(display.showRoute && display.trail != 4, diversion != null);
        prepared = null;
        if (!d.preview().isEmpty()) preview = new FlightPolicy.Path(List.of(), d.preview());
        evidence = d.evidence();
        long nanos = System.nanoTime() - start;
        int t = current().tick();
        totalWork += d.work();
        log.observation(observed, t == 0 ? 0 : t + 1, heights);
        log.event(
                "decision",
                "tick",
                divertedAt + t + 1,
                "diverting",
                diversion != null,
                "endurance",
                cruise.phase(),
                "status",
                d.status(),
                "evidence",
                d.evidence(),
                "work",
                d.work(),
                "reusedProbe",
                reused,
                "nanos",
                nanos,
                "cells",
                observed.size(),
                "columns",
                heights.size(),
                "ridgeY",
                cruise.ridgeY(),
                "ceilingY",
                cruise.ceilingY(),
                "corridorAim",
                cruise.corridorAim(),
                "climbY",
                cruise.climbY(),
                "via",
                cruise.via(),
                "ignitionDeferred",
                d.ignitionDeferred(),
                "targetKnown",
                d.targetKnown(),
                "remaining",
                task.target().distance(current().position()));
        if (seen != d.targetKnown()) {
            seen = d.targetKnown();
            if (seen) log.event("support", "tick", divertedAt + t + 1, "feet", cruise.target().center());
            log.event(
                    "visibility",
                    "tick",
                    divertedAt + t + 1,
                    "known",
                    seen,
                    "diverting",
                    diversion != null);
        }
        boolean recover = diversion == null && before.gliding()
                && !before.grounded() && current().mode() == Mode.GLIDE;
        if (d.command() == null) {
            if (recover && cruise.awaitingCoast()) {
                var hold = cruise.waitForCoast();
                totalWork += hold.work();
                log.observation(observed, t + 1);
                log.event("coast", "tick", t + 1, "trigger", d.status(),
                        "status", hold.status(), "work", hold.work());
                if (hold.command() != null) {
                    preview = new FlightPolicy.Path(List.of(), List.of());
                    return hold.command();
                }
            } else if (recover && divert(d.status())) return update();
            stop("PREFIX_" + d.status());
            return null;
        }
        boolean ignite = d.command().actions().contains(Action.IGNITE);
        if (recover && cruise.seekAlternate() && divert("ROUTE_RESERVE")) return update();
        if (recover && !cruise.awaitingCoast() && (t >= nextReserveCheck || ignite) && lowReserve()) {
            if (divert("WING_RESERVE")) return update();
            if (Diversion.remaining(task, current(), availableLife()) <= 80 || ignite) {
                stop("PREFIX_WING_RESERVE");
                return null;
            }
        }
        if (diversion != null
                && (t >= diversion.path().size() || !d.command().equals(diversion.path().get(t)))) {
            stop("DIVERSION_CHANGED");
            return null;
        }
        return d.command();
    }

    private int availableLife() {
        return inventoryFree(mc) ? durability(true) : wings(player);
    }

    private Start glideState() {
        return new Start(Mode.GLIDE, before.p(), before.v(), before.look());
    }

    // Schedule the expensive check earlier at altitude. This threshold never
    // certifies a landing. A feasible terminal glide keeps the original goal.
    private boolean lowReserve() {
        int t = current().tick();
        int warning = 160 + (int) ceil((before.p().y() - world.getMinY()) / 2);
        if (Diversion.remaining(task, current(), wings(player)) > warning) return false;
        int life = availableLife();
        int left = Diversion.remaining(task, current(), life);
        if (left > warning || cruise.hasLandingWithin(left)) return false;
        nextReserveCheck = t + 20;
        if (!seen || left < task.glideTicks() + 22) return true;
        var proof = Diversion.destination(task, current(), glideState(), life,
                c -> observed.computeIfAbsent(c, survey::read));
        totalWork += proof.work();
        log.observation(observed, t + 1);
        log.event("reserve", "tick", t + 1, "remaining", left, "work", proof.work(),
                "glideTicks", proof.path() == null ? null : proof.path().size());
        return proof.path() == null;
    }

    private boolean divert(String reason) {
        int tick = current().tick();
        long start = System.nanoTime();
        var search =
                Diversion.find(
                        task,
                        current(),
                        cruise.ignitionHoldUntil(),
                        glideState(),
                        availableLife(),
                        cell -> observed.computeIfAbsent(cell, survey::read));
        var route = search.route();
        totalWork += search.work();
        log.event(
                "diversion",
                "tick",
                tick + 1,
                "trigger",
                reason,
                "status",
                search.status(),
                "work",
                search.work(),
                "nanos",
                System.nanoTime() - start,
                "cells",
                observed.size(),
                "candidates",
                search.candidates(),
                "tried",
                search.tried(),
                "site",
                route == null ? null : route.site(),
                "ticks",
                route == null ? 0 : route.path().size());
        log.observation(observed, tick + 1);
        if (route == null) return false;
        log.divert(task);
        divertedAt = tick;
        diversion = route;
        candidate = null;
        spent += current().requested();
        task = route.task();
        launchTick = player.tickCount;
        cruise = launch();
        seen = true;
        notifyPlayer(mc, "正在备降 · " + explain("PREFIX_" + reason));
        return true;
    }

    boolean valid() {
        return mc.level == world && mc.player == player && local(mc) && player.isAlive();
    }

    void begin(Target goal, int n, boolean exact) {
        recording = goal == null;
        log =
                new Journal(
                        recording ? "observe" : "plan",
                        world.dimension().toString(),
                        Sample.capture(player));
        lastDirectory = log.directory;
        if (recording) {
            notifyPlayer(mc, "只记录，不操控。" + FlightKeys.INTERRUPT.instruction() + " 结束记录");
            return;
        }
        autoLimit = n < 0;
        var options = RocketSupply.options(player.getInventory(), n);
        inventoryCount = options.stream().mapToInt(RocketSupply::available).sum();
        if (exact) {
            // Static previews still use a single burn window for the entire policy.
            for (var option : options)
                if (option.remaining() == n) {
                    supply = option;
                    break;
                }
        } else supply = RocketSupply.rolling(options, n);
        boolean missing = n != 0 && supply == null && !(airborne && floor != null && autoLimit);
        levels = supply == null ? "" : supply.levels();
        boolean live = airborne || !exact && n != 0;
        n = levels.length();
        targetEvent(goal, n, live);
        if (!airborne && !stationary()) {
            stop("STAND_STILL");
            return;
        }
        if (automatic()
                && !airborne
                && !goal.outside(position(player))
                && FlightMonitor.atLandingHeight(player.getY(), goal.center().y())) {
            stop("ALREADY_HERE");
            return;
        }
        if (durability(live) < 32) {
            stop("CHECK_ELYTRA");
            return;
        }
        if (missing) {
            stop("INSUFFICIENT_ROCKETS");
            return;
        }
        if (goal.center().y() < world.getMinY() + 1 || goal.center().y() > world.getMaxY() - 1) {
            stop("TARGET_HEIGHT");
            return;
        }
        survey = view(goal, n, airborne, live);
        if (!automatic())
            notifyPlayer(mc, "正在读取已加载的地形，请保持静止。" + FlightKeys.INTERRUPT.instruction() + " 取消");
    }

    private int durability(boolean live) {
        return live ? WingSupply.inspect(player).durability() : wings(player);
    }

    private Survey view(Target goal, int count, boolean glide, boolean live) {
        return new Survey(
                world,
                new Start(
                        glide ? Mode.GLIDE : Mode.GROUND,
                        position(player),
                        glide ? velocity(player) : Vec.ZERO,
                        look(player)),
                goal,
                new Gear(durability(live), count, 0),
                count,
                live,
                floor);
    }

    private void targetEvent(Target goal, int n, boolean live) {
        log.event(
                "target",
                "selection",
                automatic() ? point.source() == null ? "saved" : "map" : "preview",
                "delayTicks",
                automatic() ? remainingDelay() : 0,
                "autoLimit",
                autoLimit,
                "initialStock",
                inventoryCount,
                "reusable",
                supply != null && supply.reusable,
                "rocketSlot",
                supply == null || n == 0 ? null : supply.slot(),
                "live",
                live,
                "thrustDelays",
                n == 0 ? List.of() : live ? List.of(Plan.ACK, Plan.DELAY) : List.of(Plan.DELAY),
                "goal",
                goal,
                "rockets",
                n,
                "level",
                n == 0 ? 0 : levels.charAt(0) - '0',
                "rocketLevels",
                levels,
                "airborne",
                player.isFallFlying(),
                "priorRequests",
                spent);
    }

    void invalidate(String reason, String detail) {
        if (invalid == null) {
            invalid = reason;
            log.event("invalidation", "reason", reason, "detail", detail);
        }
    }

    boolean canRedirect() {
        return automatic() && flying() && diversion == null && current().mode() == Mode.GLIDE;
    }

    void redirect(Place next) {
        if (!canRedirect()) return;
        if (next.target().equals(point.target())) {
            candidate = null;
            notifyPlayer(mc, "继续飞往 " + point.name());
            return;
        }
        candidate = next;
        candidateUntil = player.tickCount + 100;
        if (!coasting()) notifyPlayer(mc, "待推力结束后复核改道至 " + next.name() + "，当前航线继续执行");
    }

    String pendingDestination() {
        return candidate == null ? "" : candidate.name();
    }

    private boolean coasting() {
        var f = current();
        return f.mode() == Mode.GLIDE
                && !f.awaitingThrust()
                && f.boostLeft() == 0
                && (cruise == null || f.tick() + 1 >= cruise.ignitionHoldUntil())
                && GlideWatch.ready(player);
    }

    private Survey redirectView(Place place) {
        if (place.y() < world.getMinY() + 1 || place.y() > world.getMaxY() - 1)
            throw new IllegalArgumentException("TARGET_HEIGHT");
        return view(place.target(), survey.count - current().requested(), true, true);
    }

    private void switchTarget() {
        if (!canRedirect() || player.tickCount >= candidateUntil) {
            candidate = null;
            notifyPlayer(mc, "改道已取消，继续原航线");
            return;
        }
        // Never transfer an unknown rocket state to the new controller.
        if (!coasting()) return;
        var next = candidate;
        candidate = null;
        if (durability(true) < 4) {
            notifyPlayer(mc, "鞘翅耐久不足，继续原航线");
            return;
        }
        int total = spent + current().requested();
        int remaining = survey.count - current().requested();
        String suffix = supply == null ? "" : supply.levels();
        if (remaining != suffix.length() || remaining > 0 && !supply.matches(player.getInventory())) {
            notifyPlayer(mc, "烟花已变化，未改道");
            return;
        }
        Survey proposal;
        try {
            proposal = redirectView(next);
        } catch (IllegalArgumentException ex) {
            notifyPlayer(mc, "目标坐标不可用，继续原航线");
            return;
        }
        var probe = probe(proposal, task.limits().ticks() - current().tick(), suffix);
        log.event(
                "redirect",
                "goal",
                proposal.target,
                "status",
                probe.status(),
                "nanos",
                probe.nanos(),
                "remaining",
                remaining,
                "evidence",
                probe.decision().evidence());
        if (!probe.status().equals("PREFIX")) {
            notifyPlayer(mc, "未改道，继续原航线。" + explain("PLAN_" + probe.status()));
            return;
        }
        // Redirects share the authorization and the last automatic selection.
        var previous = log;
        log = new Journal("plan", world.dimension().toString(), before);
        lastDirectory = log.directory;
        previous.event("final", "actual", before);
        previous.event("continue", "next", log.name);
        previous.end("REDIRECTED", phase(), task, false);
        log.event("resume", "previous", previous.name);
        spent = total;
        levels = suffix;
        point = next;
        survey = proposal;
        // A ground departure with zero rockets follows a fixed route until its first redirect.
        cursor = null;
        policy = null;
        nextReserveCheck = 0;
        totalWork = 0;
        targetEvent(proposal.target, remaining, true);
        prepare(probe);
        cruise = launch();
        launchTick = player.tickCount;
        log.event("start", "actual", before, "allowDiversion", true);
        notifyPlayer(mc, "已改道至 " + point.name());
    }

    private boolean stationary() {
        return player.onGround()
                && velocity(player).horizontal() < .00001
                && velocity(player).y() <= 0
                && !player.isFallFlying()
                && !player.isShiftKeyDown()
                && !player.isSprinting();
    }

    private boolean groundInput() {
        if (airborne) return false;
        var o = mc.options;
        return o.keyUp.isDown()
                || o.keyDown.isDown()
                || o.keyLeft.isDown()
                || o.keyRight.isDown()
                || o.keyJump.isDown()
                || o.keySprint.isDown()
                || o.keyShift.isDown()
                || o.keyUse.isDown()
                || o.keyAttack.isDown();
    }

    private static void discardClicks(KeyMapping key) {
        key.setDown(false);
        while (key.consumeClick()) {}
    }

    private boolean unavailable() {
        return player.isSpectator()
                || player.isPassenger()
                || player.getAbilities().flying
                || player.isInWater()
                || player.isInLava()
                || player.isUsingItem()
                || !player.getActiveEffects().isEmpty()
                || player.isSleeping();
    }

    private void submit() {
        task = survey.freeze();
        log.event(
                "scan",
                "cells",
                survey.cells,
                "runs",
                survey.ranges.size(),
                "ticks",
                survey.slices,
                "nanos",
                survey.nanos,
                "maxSliceNanos",
                survey.peak,
                "bounds",
                survey.bounds);
        log.snapshot(task);
        var input = task;
        int level = levels.isEmpty() ? 1 : levels.charAt(0) - '0';
        pending =
                WORKER.submit(
                        () -> {
                            long start = System.nanoTime();
                            var result = FlightPolicy.solve(input, level, Planner.DEFAULT_STEPS);
                            var path = result.policy() == null ? null : result.policy().preview();
                            return new Solution(result, path, System.nanoTime() - start);
                        });
    }

    private void collect() {
        if (!pending.isDone()) return;
        Solution answer;
        try {
            answer = pending.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            stop("INTERRUPTED");
            return;
        } catch (ExecutionException e) {
            throw new IllegalStateException(e.getCause());
        }
        pending = null;
        var r = answer.report;
        log.event("plan", "status", r.status(), "work", r.work(), "nanos", answer.nanos);
        if (r.policy() == null) {
            stop("PLAN_" + r.status());
            return;
        }
        policy = r.policy();
        preview = answer.preview;
        log.preview(task, preview);
        estimateCount = survey.count;
        notifyPlayer(mc, destination() + " · 预览已就绪。" + instructions());
    }

    void before() {
        before = null;
        cmd = null;
        if (log.error != null) {
            stop("LOG_ERROR");
            return;
        }
        if (invalid != null) {
            stop(invalid);
            return;
        }
        if (recording) {
            if (!mc.isPaused()) before = Sample.capture(player);
            return;
        }
        if (!flying()) {
            if (automatic()
                    && (mc.gui.screen() != null || mc.gui.overlay() != null || groundInput())) {
                stop("CANCELLED");
                return;
            }
            if (!airborne
                    && (!stationary()
                            || Guidance.dist(position(player), survey.start.position()) > .00001)) {
                stop("START_CHANGED");
                return;
            }
            if (mc.isPaused()) return;
            if (airborne) {
                if (unavailable() || !GlideWatch.ready(player)) {
                    stop("AIR_UNCONFIRMED");
                    return;
                }
                if (durability(true) < 32) {
                    stop("CHECK_ELYTRA");
                    return;
                }
                // The player keeps moving even with the destination list open.
                survey = view(survey.target, survey.count, true, true);
                prepare(probe(survey, Survey.MAX_TICKS, levels));
                if (active != this) return;
            } else if (task == null) {
                if (survey.live) groundProbe();
                else if (survey.scan()) submit();
                return;
            }
            if (pending != null) {
                collect();
                return;
            }
            if (!automatic() && ++age > 600) {
                stop("PREVIEW_EXPIRED");
                return;
            }
            if (automatic() ? remainingDelay() > 0 : !requested) {
                if (player.tickCount % 8 == 1) draw();
                return;
            }
            if (mc.gui.screen() != null || mc.gui.overlay() != null || groundInput()) {
                stop("CANCELLED");
                return;
            }
            // A slow frame can run jump, deploy and the entire acknowledgement
            // window before the server gets to process the rocket request.
            if (!airborne && supply != null && mc.getDeltaTracker().getGameTimeDeltaTicks() >= 2) {
                if (catchUp++ == 0)
                    log.event("launchWait", "deltaTicks", mc.getDeltaTracker().getGameTimeDeltaTicks());
                if (catchUp >= 40) stop("CLIENT_BUSY");
                return;
            }
            boolean stocked =
                    survey.count == 0 || supply != null && supply.matches(player.getInventory());
            if (durability(survey.live) != task.gear().durability() || !stocked) {
                stop("GEAR_CHANGED");
                return;
            }
            if (survey.live) cruise = launch();
            else cursor = policy.cursor();
            // Capture after the countdown, before the first command. Redirects retain this view.
            camera = new FlightCamera(player);
            launchTick = player.tickCount;
            log.event("start", "actual", Sample.capture(player), "allowDiversion", survey.live);
        }
        // A paused integrated server does not advance the model. Recheck the
        // last real sample on resume, including any player or gear changes.
        if (mc.isPaused()) return;
        // Do not let vanilla clicks fire the held rocket or break a landing block.
        // Planned ignition goes through gameMode.useItem directly.
        discardClicks(mc.options.keyUse);
        discardClicks(mc.options.keyAttack);
        if (unavailable() || wings(player) < 2) {
            stop("PLAYER_CHANGED");
            return;
        }
        // The server can clear the gliding pose between ticks after contact.
        // Accept only that one-way transition on the already verified support.
        if (last != null) {
            if (player.getHealth() < last.health()) {
                stop("DAMAGE");
                return;
            }
            if (last.playerTick() != player.tickCount
                    || Guidance.dist(position(player), last.p()) > .00001
                    || Guidance.dist(velocity(player), last.v()) > .001
                    || (last.gliding() != player.isFallFlying()
                            && !(last.gliding()
                                    && current().mode() == Mode.LANDING
                                    && player.onGround()))) {
                stop("STATE_CHANGED");
                return;
            }
            if (camera != null
                    && (abs(IEEEremainder(player.getYRot() - last.look().yaw(), 360)) > .01
                            || abs(player.getXRot() - last.look().pitch()) > .01)) {
                // Only while steering does a change to the entity imply external interference.
                stop("ROTATION_CHANGED");
                return;
            }
        }
        if (supply != null) supply.observe(player.getInventory());
        if (cruise != null && current().mode() == Mode.GLIDE
                && wings(player) <= WingSupply.CHANGE_AT && inventoryFree(mc)) {
            var spare = WingSupply.inspect(player);
            if (spare.source() >= 0) {
                int old = wings(player);
                boolean equipped = spare.equip(mc);
                log.event("wingSwap", "tick", current().tick() + 1, "source", spare.source(),
                        "from", old, "to", wings(player), "equipped", equipped);
                if (!equipped) {
                    stop("WING_SWAP_FAILED");
                    return;
                }
            }
        }
        if (current().mode() == Mode.GLIDE && wings(player) <= 3) {
            stop("PREFIX_WING_RESERVE");
            return;
        }
        before = Sample.capture(player);
        if (candidate != null) switchTarget();
        if (current().result() == Replay.Result.SUCCESS) return; // Only observe settlement now.
        cmd = cruise == null ? cursor.next() : update();
        // Keep advancing the landing replay, but never apply its braking angles after handoff.
        if (cmd == null || camera == null) return;
        if (cmd.actions().contains(Action.IGNITE)
                && (supply == null || supply.remaining() != survey.count - current().requested())) {
            stop("ROCKET_CHANGED");
            return;
        }
        var failure = issue(mc, cmd, supply, log);
        if (failure != null) {
            log.event("refused", "command", cmd, "reason", failure);
            stop(failure);
        }
    }

    private String check(Sample actual, Replay.Frame frame) {
        if (invalid != null) return invalid;
        var fault = FlightMonitor.check(before, actual, frame);
        if (fault != null) return fault;
        if (frame.mode() == Mode.LANDING) {
            var target = landing();
            if (target.outside(actual.p()) || !FlightMonitor.atLandingHeight(actual.p().y(), target.center().y()))
                return "MISSED_TARGET";
            if (frame.contactTick() == frame.tick() && cmd != null) {
                if (!actual.grounded()) return "NO_CONTACT";
                var impact =
                        before.gliding() || cmd.actions().contains(Action.DEPLOY)
                                ? Physics.glide(before.v(), actual.look(), false).move()
                                : before.v();
                if (impact.horizontal() > task.limits().horizontal()
                        || -impact.y() > task.limits().descent()) return "HARD_LANDING";
                log.event("contact", "estimate", impact, "actual", actual);
            }
            // Vanilla can briefly clear onGround when leaving the glide pose.
            if (actual.grounded() && !actual.gliding() && actual.v().horizontal() < .1) stable++;
            else stable = 0;
        }
        return null;
    }

    void after() {
        if (before == null) return;
        var actual = Sample.capture(player);
        if (recording) {
            log.tick(before, actual, null, null, 0, null);
            return;
        }
        int hold = cruise == null ? 0 : cruise.ignitionHoldUntil();
        var frame =
                cmd == null
                        ? current()
                        : cruise == null
                                ? cursor.observe(actual.p(), actual.v())
                                : cruise.observe(actual.v());
        if (cruise != null && cruise.ignitionHoldUntil() > hold)
            log.event(
                    "earlyCoast", "tick", frame.tick(), "nextIgnition", cruise.ignitionHoldUntil());
        if (cruise != null && cruise.lateTicks() > 0)
            log.event("lateThrust", "tick", frame.tick(), "extra", cruise.lateTicks(),
                    "deltaTicks", mc.getDeltaTracker().getGameTimeDeltaTicks());
        var fault = check(actual, frame);
        log.tick(before, actual, cmd, cmd == null ? null : frame, stable, fault);
        last = actual;
        if (fault != null) {
            if (fault.equals("VELOCITY_DRIFT")) log.drift(player, actual, frame);
            stop(fault);
            return;
        }
        if (camera != null && actual.gliding()) camera.gliding(mc);
        if (standing()) releaseCamera(true);
        if (frame.result() == Replay.Result.SUCCESS && stable >= 20) {
            stop(diversion == null ? "SUCCESS" : "DIVERTED");
            return;
        }
        // Only a verified sample at the requested destination may release a held direction.
        // Keep the independent 20-tick settlement criterion for unattended flights.
        if (diversion == null
                && standing()
                && (actual.forward() != actual.back() || actual.left() != actual.right())) {
            stop("ARRIVED");
            return;
        }
        if (frame.mode() == Mode.LANDING
                && actual.playerTick() - launchTick > task.limits().ticks()) {
            stop("SETTLE_TIMEOUT");
            return;
        }
        if (frame.tick() % 3 == 0) {
            trail.addLast(actual.p());
            if (trail.size() > 18) trail.removeFirst();
        }
        if (frame.tick() % 8 == 1) draw();
    }

    private void dot(Vec p, int rgb) {
        world.addParticle(
                new DustParticleOptions(rgb, 1.15f),
                true,
                false,
                p.x(),
                p.y() + .15,
                p.z(),
                0,
                0,
                0);
    }

    private void draw() {
        if (!Settings.INSTANCE.showRoute) return;
        var points = preview.frames();
        if (Settings.INSTANCE.trail != 4) {
            if (!flying())
                for (int j = 1; j < points.size(); j += 2) {
                    var f = points.get(j);
                    if (f.mode() != Mode.LANDING)
                        dot(f.position(), f.thrust() ? 0xFFB233 : 0x29DAD5);
                }
            else for (var pos : trail) dot(pos, 0x60F07D);
        }
        if (Settings.INSTANCE.marker == 3) return;
        var g = landing().center();
        for (int k = 0; k < 16; k++) {
            double r = task.target().radius(), angle = k * PI / 8;
            dot(g.add(new Vec(r * cos(angle), 0, r * sin(angle))), 0x60F07D);
        }
    }

    String stage() {
        if (diversion != null) return "备降";
        if (cruise != null && current().mode() == Mode.GLIDE && cruise.phase() != null)
            return switch (cruise.phase()) {
                case CLIMB -> "爬升";
                case CYCLE -> "滑翔";
                case APPROACH -> "进近";
            };
        return switch (current().mode()) {
            case GROUND, AIR -> "起飞";
            case LANDING -> "站稳 " + stable + "/20";
            case GLIDE -> task.target().distance(position(player)) < 20 ? "接近" : "巡航";
        };
    }

    private String phase() {
        if (recording) return "observe";
        if (flying()) return current().mode() == Mode.LANDING ? "landing" : "flight";
        if (preview != null) return "preview";
        return task == null ? "survey" : "planning";
    }

    private static String explain(String reason) {
        if (reason.startsWith("PLAN_") || reason.startsWith("PREFIX_")) {
            String code = reason.substring(reason.indexOf('_') + 1);
            if (code.startsWith("APPROACH_") || code.equals("SLIDE")) return "已规划的降落段未通过复核";
            return switch (code) {
                case "START_NO_SUPPORT" -> "起点缺少可用支撑，请移到平整地面再试";
                case "START_BLOCKED", "START_DANGER", "START" -> "起点站立空间或地面不符合要求，请换位置再试";
                case "JUMP_BLOCKED" -> "原地起跳会碰顶，请移到上方开阔处再试";
                case "JUMP_DANGER" -> "起跳空间含危险或未建模的方块，请换位置再试";
                case "START_UNKNOWN", "JUMP_UNKNOWN" -> "起点附近地形未知，暂时不能确认起跳";
                case "DEPARTURE_SEARCH" -> "起跳可行，已试方向均未通过离场检查，可换位置再试";
                case "DEPARTURE_BUDGET" -> "起跳可行，搜索预算内未找到安全离场方向";
                case "CORRIDOR_SEARCH" -> "未找到能穿过通道并在目标站稳的航线";
                case "CORRIDOR_BUDGET" -> "预算内未能验证通道航线";
                case "CORRIDOR_PREFIX" -> "已加载范围内未找到可接续的通道";
                case "ESTIMATE_SPENT" -> "空旷估算已用完授权烟花，仍未完成接近。可提高上限或缩短距离";
                case "ESTIMATE_TIME" -> "估计飞行时间超限，请检查鞘翅耐久或缩短距离";
                case "WING_RESERVE" -> "剩余耐久或时间不足以确认到达";
                case "ROCKET_RESERVE" -> "预计点火后仍受阻，已保留最后一枚烟花";
                case "ROUTE_RESERVE" -> "预计前方航段受阻";
                case "ESTIMATE_ROUTE" -> "空旷估算未能接近目标，请检查距离与高度";
                case "ENDURANCE_HEIGHT" -> "当前速度和高度无法满足俯冲净空";
                case "ENDURANCE_CLIMB" -> "长距爬升路径受阻，请换开阔位置或使用普通模式";
                case "ENDURANCE_CYCLE" -> "俯冲或拉升路径受阻";
                case "UNKNOWN" -> "近期航段涉及未知空间，无法确认净空";
                case "ROUTE_SEARCH" -> "已试方向均未找到安全的后续航段";
                case "THRUST_TIMEOUT" -> "点火后持续未观测到烟花推力";
                case "ROUTE_BUDGET", "STEP_LIMIT", "TIMEOUT" -> "搜索预算内未找到通过验证的航线";
                case "TARGET_SUPPORT" -> "指定脚底下方缺少可用支撑，请检查落点高度和方块";
                case "TARGET_CLEARANCE" -> "目标站立空间受阻或含风险方块，请检查落点上方";
                case "TARGET_UNKNOWN" -> "无法读取目标附近地形，尚不能判断落点";
                default -> "未找到通过验证的航线";
            };
        }
        if (reason.startsWith("INVALID UNLOADED_CHUNK")) return "所需区块未加载，请缩短距离或增加视距";
        return switch (reason) {
            case "SUCCESS" -> "已在目标站稳";
            case "ARRIVED" -> "已抵达目标，已恢复移动";
            case "DIVERTED" -> "已在备降点站稳，未到达原目标";
            case "DIVERSION_CHANGED" -> "当前操纵与已验证的备降航线不符";
            case "CANCELLED" -> "已取消";
            case "ALREADY_HERE" -> "已在目标范围内，无需起飞";
            case "CHECK_ELYTRA" -> "请穿好可滑翔的鞘翅，确保可用耐久至少 32 点";
            case "WING_SWAP_FAILED" -> "无法确认鞘翅更换结果";
            case "INSUFFICIENT_ROCKETS" -> "同级普通烟花不足（1 至 3 级，无爆炸效果）";
            case "INVENTORY_BUSY" -> "背包正在操作或无法安全换槽，未能完成烟花补给";
            case "STAND_STILL", "START_CHANGED" -> "请在地面静止后重新选点";
            case "CLIENT_BUSY" -> "客户端持续卡顿，已取消起飞";
            case "AIR_UNCONFIRMED" -> "未确认无动力滑翔，请保持手动飞行，待烟花燃尽后再选点";
            case "TARGET_HEIGHT" -> "指定脚底高度超出可站立范围";
            case "INVALID WORLD_BORDER" -> "目标或快照范围超出世界边界";
            case "INVALID AREA_LIMIT", "INVALID OCCUPANCY_LIMIT" -> "超过静态快照范围，请缩短距离";
            case "GEAR_CHANGED", "ROCKET_CHANGED" -> "装备或授权烟花已变化";
            case "PLAYER_CHANGED" -> "角色状态或鞘翅耐久不满足试飞条件";
            case "DEPLOY_REJECTED" -> "未能展开鞘翅";
            case "USE_REJECTED" -> "未能使用烟花";
            case "POSITION_DRIFT", "VELOCITY_DRIFT", "MODE_DRIFT", "STATE_CHANGED", "TICK_GAP" ->
                    "实测飞行状态偏离预测，后续操纵已作废";
            case "HORIZONTAL_COLLISION", "VERTICAL_COLLISION" -> "飞行中发生意外碰撞";
            case "DAMAGE" -> "角色受伤，自动操纵已停止";
            case "CHUNK_CHANGED", "BLOCK_CHANGED" -> "地形已变化，原航线已作废";
            case "PREVIEW_EXPIRED" -> "预览已过期，请重新选点";
            case "ROTATION_CHANGED" -> "角色朝向被外部修改，已交还控制";
            case "LOG_ERROR" -> "日志写入失败，请检查可用空间和目录权限";
            default -> "已停止";
        };
    }

    private boolean emergency(String reason) {
        if (!flying()
                || !valid()
                || player.onGround() && !reason.equals("DIVERTED")
                || mc.isPaused()) return false;
        return switch (reason) {
            case "SUCCESS",
                    "ARRIVED",
                    "CANCELLED",
                    "REPLACED",
                    "ROTATION_CHANGED",
                    "WORLD_CHANGED",
                    "DISCONNECT",
                    "SHUTDOWN" ->
                    false;
            default -> true;
        };
    }

    void close(String reason) {
        if (pending != null) pending.cancel(true);
        if (log == null) return;
        if (flying() && valid()) {
            var f = current();
            int until = cruise == null ? 0 : cruise.ignitionHoldUntil() - f.tick() - 1;
            if (f.awaitingThrust()) until = 10 * (supply.lastLevel() + 1) + 11 + Plan.DELAY;
            GlideWatch.remember(player, player.tickCount + Math.max(until, f.boostLeft()));
        }
        boolean arrived = reason.equals("SUCCESS") || reason.equals("ARRIVED");
        if (supply != null && valid() && (arrived || reason.equals("DIVERTED")) && player.onGround())
            log.event("restoreSlot", "restored", supply.restore(player.getInventory()));
        if (valid()) log.event("final", "actual", Sample.capture(player));
        if (cruise != null) log.event("cruise", "work", totalWork, "targetKnown", seen);
        boolean pause = emergency(reason);
        // The integrated server pauses asynchronously. This records the request only.
        if (pause) {
            if (mc.gui.screen() != null) mc.gui.setScreen(null);
            mc.pauseGame(false);
        }
        log.end(reason, phase(), task, pause);
        String detail = "";
        if (evidence != null && evidence.cell() != null && evidence.attempts() <= 1) {
            var c = evidence.cell();
            detail = " [" + c.x() + ", " + c.y() + ", " + c.z() + "]";
        }
        if (!valid()) return;
        if (flying() && reason.equals("CANCELLED")) {
            notifyPlayer(mc, "已退出自动飞行，操控已交还", log.name);
            return;
        }
        String warning = "";
        if (reason.equals("DIVERTED")) {
            if (pause) warning = "§e已请求暂停。§r ";
        } else if (pause) warning = "§c已请求暂停，恢复游戏后请手动接管！§r ";
        else if (flying() && !arrived) warning = "§c请立即接管！§r ";
        boolean routine = reason.equals("CANCELLED") || arrived;
        notifyPlayer(
                mc,
                warning + explain(reason) + detail + (routine ? "" : " (" + reason + ")"),
                log.name);
    }
}
