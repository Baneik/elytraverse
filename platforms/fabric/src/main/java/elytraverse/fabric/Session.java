package elytraverse.fabric;

import elytraverse.client.Place;
import elytraverse.client.RouteCache;
import elytraverse.client.WallHint;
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

import static elytraverse.fabric.Messages.tr;
import static elytraverse.fabric.Controls.*;
import static elytraverse.fabric.Elytraverse.*;
import static elytraverse.fabric.Journal.Sample;
import static elytraverse.core.Scenario.*;

import static java.lang.Math.*;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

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
    private boolean blockedPassage;
    private boolean nearby;
    private int divertedAt, nextReserveCheck;
    private String coastTrigger;
    private int nextRecoveryCheck;
    private Map<Terrain.Cell, Terrain.Block> observed = new LinkedHashMap<>();
    private Map<Terrain.Column, Integer> heights = new LinkedHashMap<>();
    private Preflight prepared;
    private int catchUp;
    boolean seen;
    private Cruise.Evidence evidence;
    private long totalWork;
    private Future<Solution> pending;
    private int stable, age, launchTick;
    private RouteCache.Trace flown;
    private String invalid;
    private Sample before, last;
    private Control cmd;
    boolean requested;
    boolean recording, autoLimit;
    private RocketSupply supply;
    private WingSupply.Outfit outfit;
    private boolean equipmentReleased;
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
        floor = settings.endurance
                ? (world.dimension() == Level.NETHER ? settings.netherFloor : settings.cycleFloor) : null;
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
        return diversion != null || nearby;
    }

    boolean standing() {
        return stable > 0;
    }

    Replay.Frame current() {
        return cruise == null ? cursor.frame() : cruise.frame();
    }

    // A countdown can replace the preview. Write the single departure.view only
    // when the last trial is known, including refusals and cancelled previews.
    private void recordDeparture() {
        if (prepared != null)
            log.departure(prepared.task(), prepared.cells(), prepared.columns(), levels,
                    diversion == null ? survey.cycleFloor : null, prepared.pilot().suggestions());
    }

    private Cruise launch() {
        stopPrediction();
        recordDeparture();
        if (prepared != null && diversion == null) {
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
        var input = view.freeze(ticks);
        var places = Places.get(mc);
        if (places == null) return Preflight.plan(view, input, order, view.cycleFloor);
        var trip = RouteCache.trip(input);
        var cached = places.routes.match(trip);
        var predicted = places.prediction.lookup(trip);
        var hints = combine(cached.passages(), predicted);
        var result = Preflight.plan(view, input, order, view.cycleFloor, hints);
        log.event("routeHints", "cache", cached.source(), "cached", cached.passages().size(),
                "prediction", places.prediction.status(trip), "columns", places.prediction.columns(trip),
                "predicted", predicted.size(), "offered", hints.size(),
                "retriedWithoutHints", !hints.isEmpty() && result.pilot().suggestions().isEmpty(),
                "trial", result.pilot().passageStatus(),
                "visibleExit", result.pilot().triedVisibleExit(), "mazeLeg", result.pilot().mazeLeg());
        return result;
    }

    // Prefer a flown passage, but keep a different seed bearing available
    // in case the launch geometry has changed since the recorded trip.
    private static List<Cruise.Passage> combine(List<Cruise.Passage> cached, List<Cruise.Passage> predicted) {
        if (cached.isEmpty()) return predicted;
        if (predicted.isEmpty()) return cached;
        var hints = new ArrayList<Cruise.Passage>();
        hints.add(cached.getFirst());
        if (Guidance.dist(cached.getFirst().to(), predicted.getFirst().to()) > 8)
            hints.add(predicted.getFirst());
        for (int i = 1; i < cached.size() && hints.size() < Cruise.MAX_PASSAGES; i++)
            hints.add(cached.get(i));
        return hints;
    }

    private SeedPrediction prediction;
    private long predictionDeadline;
    private Preflight visibleRefusal;
    private SeedPrediction.Rolling rolling;
    private boolean predictionStarted, cachePriority;
    private int nextCacheCheck;
    private Vec cacheOrigin;

    private void awaitPrediction(SeedPrediction worker) {
        prediction = worker;
        predictionDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
    }

    private void stopPrediction() {
        if (rolling != null) rolling.cancel();
        rolling = null;
        predictionStarted = false;
        cacheOrigin = null;
        nextCacheCheck = 0;
        cachePriority = false;
    }

    private List<Cruise.Passage> refreshHints() {
        if (diverting() || !cruise.acceptsPassages()) return List.of();
        int tick = cruise.frame().tick() + 1;
        var position = cruise.frame().position();
        var goal = survey.target.center();
        // Avoid spending a second launch probe on the same patch of terrain.
        if (cacheOrigin == null) cacheOrigin = survey.start.position();
        if (!predictionStarted && Guidance.dist(position, cacheOrigin) < 40) return List.of();
        var places = Places.get(mc);
        if (places == null) return List.of();
        if (!predictionStarted) {
            rolling = places.prediction.rolling(mc, places, survey);
            predictionStarted = true;
        }
        if (tick >= nextCacheCheck && Guidance.dist(position, cacheOrigin) >= 40) {
            nextCacheCheck = tick + 32;
            cacheOrigin = position;
            var cached = places.routes.match(RouteCache.Trip.of(position, goal));
            cachePriority = !cached.passages().isEmpty();
            if (cachePriority) {
                log.event("rollingHints", "tick", tick, "source", cached.source(),
                        "offered", cached.passages().size());
                return cached.passages();
            }
        }
        // During a slow turn the time gate can open before the distance
        // gate. Keep the measured passage until the next actual cache probe.
        if (rolling == null || cachePriority) return List.of();
        var result = rolling.poll(position, tick);
        if (result == null) return List.of();
        log.event("rollingHints", "tick", tick, "source", "SEED", "status", result.status(),
                "columns", result.columns(), "offered", result.hints().size());
        return result.hints();
    }

    // Only re-run a failed ground probe if a chunk it actually read has arrived.
    // A distant goal outside the tracking view must never hold the countdown.
    private Preflight waiting;
    private final Set<ChunkPos> missing = new HashSet<>();
    private int waitUntil, quietUntil, loaded;

    private void groundProbe() {
        // Waiting for chunks or a seed prediction can outlast a beacon or potion.
        if (survey.start.jumpPower() != jumpPower(player)) {
            survey = view(survey.target, survey.count, false, true);
            waiting = visibleRefusal = null;
            missing.clear();
        }
        if (prediction != null) {
            if (prediction.running() && System.nanoTime() - predictionDeadline < 0) return;
            var worker = prediction;
            prediction = null;
            if (worker.running()) worker.cancelAutomatic();
            if (visibleRefusal != null) {
                var previous = visibleRefusal;
                visibleRefusal = null;
                var key = RouteCache.trip(previous.task());
                var predicted = worker.lookup(key);
                var offered = previous.pilot().suggestions();
                boolean retry = !predicted.isEmpty() && !combine(offered, predicted).equals(offered);
                log.event("visibleRetry", "reason", previous.status(), "prediction", worker.status(key),
                        "columns", worker.columns(key), "retry", retry,
                        "work", previous.decision().work(), "nanos", previous.nanos());
                // A timeout or an empty result cannot justify a second full search.
                prepare(retry ? probe(survey, Survey.MAX_TICKS, levels) : previous);
                return;
            }
        }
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
                    Game.loaded(chunks, c));
            if (now < waitUntil && (!changed || now < quietUntil)) return;
            var previous = waiting;
            waiting = null;
            missing.clear();
            log.event("terrainWaitEnd", "retry", changed);
            finishGroundProbe(changed ? probe(survey, Survey.MAX_TICKS, levels) : previous);
            return;
        }
        var result = probe(survey, Survey.MAX_TICKS, levels);
        boolean incomplete = switch (result.status()) {
            case "CORRIDOR_PREFIX", "CORRIDOR_SEARCH", "CORRIDOR_VERTICAL_SEARCH",
                    "UNKNOWN", "TARGET_UNKNOWN", "START_UNKNOWN", "JUMP_UNKNOWN" -> true;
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
        finishGroundProbe(result);
    }

    // The ordinary planner sees the entire landing first. Only a failed
    // ground search may wait once for a seed-assisted first leg.
    private void finishGroundProbe(Preflight result) {
        if (result.decision().command() == null && result.decision().targetKnown()
                && result.pilot().canTryVisibleHint()) {
            var places = Places.get(mc);
            if (places != null && places.prediction.prepare(mc, places, survey, true)) {
                visibleRefusal = result;
                awaitPrediction(places.prediction);
                return;
            }
        }
        prepare(result);
    }

    private static boolean invalidPad(String reason) {
        return reason.equals("TARGET_SUPPORT") || reason.equals("TARGET_CLEARANCE");
    }

    // Only a known bad pad warrants a different destination. Preserve strict
    // previews and the original route when a proposed manual redirect fails.
    private void prepare(Preflight probe) {
        boolean rechecking = prepared != null;
        boolean replace = !rechecking && automatic() && !flying() && !nearby && invalidPad(probe.status());
        boolean glideOnly = airborne && survey.count == 0;
        if (replace && !glideOnly) {
            var map = new Terrain(survey.bounds, c -> probe.cells().computeIfAbsent(c, survey::read));
            if (tryNearby(probe.status(), map)) return;
        }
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
                "wearBonus",
                survey.wearBonus,
                "tickLimit",
                task.limits().ticks(),
                "evidence",
                d.evidence(),
                "points",
                d.preview().size());
        prepared = probe;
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
            if (replace && glideOnly && verifyNearbyGlide(probe)) return;
            stop("PLAN_" + status);
            return;
        }
        preview = new FlightPolicy.Path(List.of(), d.preview());
        estimateCount = estimate.rockets();
        if (rechecking || nearby || automatic() && !log.detailed) return;
        String budget = tr("chat.estimate", estimateCount, rocketLimit(survey.count));
        if (survey.cycleFloor != null) budget = tr("chat.endurance") + " · " + budget;
        if (spent == 0 && inventoryCount > survey.count && (supply == null || !supply.reusable))
            budget += " · " + tr("chat.stock", inventoryCount);
        if (automatic()) {
            long distance = round(task.target().distance(task.start().position()));
            notifyPlayer(
                    mc,
                    point.coords() + " · " + tr("hud.distance", distance)
                            + (seen ? "" : " · §e" + tr("chat.pending") + "§r")
                            + " · " + budget);
            return;
        }
        notifyPlayer(
                mc,
                String.join(" · ", destination(), seen ? tr("chat.loaded") : tr("chat.unloaded"),
                        tr("chat.departure"), budget, instructions()));
    }

    private String instructions() {
        String cancel = FlightKeys.INTERRUPT.instruction();
        return automatic()
                ? tr("chat.auto", cancel)
                : tr("chat.launch", FlightKeys.DESTINATION.instruction(), cancel);
    }

    Target landing() {
        return cruise == null ? task.target() : cruise.target();
    }

    private String destination() {
        var goal = landing().center();
        String y = goal.y() == floor(goal.y())
                ? Integer.toString((int) goal.y()) : Double.toString(goal.y());
        return tr("chat.destination", (int) floor(goal.x()), y, (int) floor(goal.z()),
                round(task.target().distance(task.start().position())));
    }

    private Control update() {
        if (current().tick() != 0) observed.clear();
        if (prepared == null) heights.clear();
        long start = System.nanoTime();
        var display = Settings.INSTANCE;
        boolean reused = prepared != null;
        var incoming = reused ? List.<Cruise.Passage>of() : refreshHints();
        if (!incoming.isEmpty()) cruise.offerPassages(incoming);
        var d = reused ? prepared.decision()
                : cruise.decideLive(display.showRoute && display.trail != 4, diversion != null);
        prepared = null;
        if (!d.preview().isEmpty()) preview = new FlightPolicy.Path(List.of(), d.preview());
        evidence = d.evidence();
        long nanos = System.nanoTime() - start;
        int t = current().tick();
        totalWork += d.work();
        log.decision(divertedAt + t + 1, d.status(), evidence);
        if (log.tracing()) {
            log.observation(observed, t == 0 ? 0 : t + 1, heights, incoming);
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
                    "passageTrial",
                    cruise.passageStatus(),
                    "exploration",
                    cruise.explorationPhase(),
                    "mazeLeg",
                    cruise.mazeLeg(),
                    "climbY",
                    cruise.climbY(),
                    "via",
                    cruise.via(),
                    "ignitionDeferred",
                    d.ignitionDeferred(),
                    "boostProbe",
                    cruise.boostProbe(),
                    "targetKnown",
                    d.targetKnown(),
                    "remaining",
                    task.target().distance(current().position()));
        }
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
        if (recover && cruise.recovering() && cruise.awaitingCoast())
            log.event("coast", "tick", t + 1, "trigger", coastTrigger, "status", d.status(), "work", d.work());
        if (d.command() == null) {
            if (recover && !cruise.recovering() && cruise.awaitingCoast()) {
                var hold = cruise.waitForCoast();
                totalWork += hold.work();
                log.observation(observed, t + 1);
                log.event("coast", "tick", t + 1, "trigger", d.status(),
                        "status", hold.status(), "work", hold.work());
                if (hold.command() != null) {
                    coastTrigger = d.status();
                    candidate = null;
                    preview = new FlightPolicy.Path(List.of(), List.of());
                    return hold.command();
                }
            } else if (recover && !cruise.awaitingCoast()) {
                if (!nearby && invalidPad(d.status()) && tryNearby(d.status(),
                        new Terrain(task.known(), c -> observed.computeIfAbsent(c, survey::read))))
                    return update();
                if (divert(d.status())) return update();
            }
            stop("PREFIX_" + d.status());
            return null;
        }
        if (recover && cruise.recovering()) {
            // Do not use a predicted burnout to select a pad. After the
            // measured coast, keep a viable unpowered arrival. Otherwise
            // try the local ground before following another short prefix.
            if (!cruise.awaitingCoast() && t >= nextRecoveryCheck) {
                nextRecoveryCheck = t + 10;
                int life = availableLife();
                int left = Diversion.remaining(task, current(), life);
                if (needsLanding(life, left)) {
                    if (divert(coastTrigger)) return update();
                    if (left <= 80) {
                        stop("PREFIX_WING_RESERVE");
                        return null;
                    }
                }
            }
            return d.command();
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

    // Emergency landings must still be possible if every wear roll costs a point.
    private int availableLife() {
        return inventoryFree(mc) ? durability(true) : wings(player);
    }

    private Start glideState() {
        return new Start(Mode.GLIDE, before.p(), before.v(), before.look(),
                Physics.DEFAULT_JUMP_POWER, before.slowFallingTicks());
    }

    // Schedule the expensive check earlier at altitude. This threshold never
    // certifies a landing. A feasible terminal glide keeps the original goal.
    private boolean lowReserve() {
        int t = current().tick();
        int warning = 160 + (int) ceil((before.p().y() - GameData.bottom(world)) / 2);
        if (Diversion.remaining(task, current(), wings(player)) > warning) return false;
        int life = availableLife();
        int left = Diversion.remaining(task, current(), life);
        if (left > warning) return false;
        nextReserveCheck = t + 20;
        return needsLanding(life, left);
    }

    private boolean needsLanding(int life, int left) {
        int t = current().tick();
        if (cruise.hasLandingWithin(left)) return false;
        if (!seen || left < task.glideTicks() + 22) return true;
        var proof = Diversion.destination(task, current(), glideState(), life,
                c -> observed.computeIfAbsent(c, survey::read));
        totalWork += proof.work();
        log.observation(observed, t + 1);
        log.event("reserve", "tick", t + 1, "remaining", left, "work", proof.work(),
                "glideTicks", proof.path() == null ? null : proof.path().size());
        return proof.path() == null;
    }

    // A manual glide has no active cursor yet. Keep the original refusal if no
    // candidate is proven, otherwise replay the proof with the same per-tick
    // command and terrain checks used for an in-flight diversion.
    private boolean verifyNearbyGlide(Preflight probe) {
        var search = probe.nearbyGlide(survey);
        if (search.route() == null) {
            log.event("nearbyRejected", "trigger", probe.status(), "status", search.status(),
                    "work", search.work(), "tried", search.tried());
            return false;
        }
        diversion = search.route();
        task = diversion.task();
        seen = true;
        evidence = null;
        preview = new FlightPolicy.Path(List.of(), List.of());
        log.event("nearby", "trigger", probe.status(), "requested", survey.target.center(),
                "selected", task.target().center(), "work", search.work());
        notifyPlayer(mc, tr("chat.nearby", destination()));
        return true;
    }

    // A replacement gets one attempt per destination. The original budget,
    // clock and measured glide state carry over exactly as on a manual redirect.
    private boolean tryNearby(String reason, Terrain map) {
        boolean moving = flying();
        int left = moving ? task.limits().ticks() - current().tick() : Survey.MAX_TICKS;
        int life = moving ? availableLife() : durability(true);
        if (life < 4 || left < 24) return false;
        var original = survey.target;
        var sites = Diversion.nearby(map, original.center(), position(player));
        if (sites.isEmpty()) return false;
        int count = survey.count - (moving ? current().requested() : 0);
        // A known bad pad can be replaced after burnout by a fresh, validated
        // departure near the original goal. A lost route cannot authorize
        // another powered attempt, even if the pad subsequently changes.
        boolean emergency = coastTrigger != null && !invalidPad(coastTrigger);
        if (moving && (emergency || count == 0 || !supply.reconcile(player.getInventory())))
            return divert(reason, sites);
        String suffix = moving ? supply.levels() : levels;
        if (count != suffix.length()) return false;
        int work = 0;
        for (var site : sites) {
            var goal = new Target(original.surface(), site.center(), .16, 0);
            if (goal.center().y() > GameData.top(world) - 1) continue;
            if (!moving && !airborne && !goal.outside(position(player))
                    && FlightMonitor.atLandingHeight(player.getY(), goal.center().y())) {
                stop("ALREADY_HERE");
                return true;
            }
            var proposal = view(goal, count, moving || airborne, true);
            var trial = probe(proposal, left, suffix);
            work += trial.decision().work();
            if (trial.status().equals("PREFIX") && trial.decision().targetKnown()) {
                if (moving) resume(point, proposal, trial, suffix, true);
                else {
                    survey = proposal;
                    nearby = true;
                    prepare(trial);
                }
                if (active != this) return true;
                log.event("nearby", "trigger", reason, "requested", original.center(),
                        "selected", goal.center(), "work", work);
                notifyPlayer(mc, tr("chat.nearby", destination()));
                return true;
            }
            // Never multiply an expensive corridor search by the number of pads.
            if (work >= 1800) break;
        }
        return false;
    }

    private boolean divert(String reason) {
        return divert(reason, List.of());
    }

    private boolean divert(String reason, List<Diversion.Site> preferred) {
        int tick = current().tick();
        long start = System.nanoTime();
        var search =
                Diversion.find(
                        task,
                        current(),
                        cruise.ignitionHoldUntil(),
                        glideState(),
                        availableLife(),
                        cell -> observed.computeIfAbsent(cell, survey::read), preferred);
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
        blockedPassage = reason.startsWith("CORRIDOR_") || reason.startsWith("EXPLORATION_")
                || reason.equals("ROUTE_SEARCH") || reason.equals("ROUTE_BUDGET");
        divertedAt = tick;
        diversion = route;
        candidate = null;
        spent += current().requested();
        task = route.task();
        launchTick = player.tickCount;
        cruise = launch();
        seen = true;
        notifyPlayer(mc, tr("chat.divert", explain("PREFIX_" + reason)));
        return true;
    }

    boolean valid() {
        return mc.level == world && mc.player == player && available(mc) && player.isAlive();
    }

    void begin(Target goal, int n, boolean exact) {
        recording = goal == null;
        log =
                new Journal(
                        recording ? "observe" : "plan",
                        world.dimension().toString(),
                        Sample.capture(player),
                        recording || Settings.INSTANCE.diagnostics);
        lastDirectory = log.directory;
        if (recording) {
            notifyPlayer(mc, tr("chat.record", FlightKeys.INTERRUPT.instruction()));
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
        boolean glideOnly = airborne && autoLimit && floor != null
                && Survey.allowsEndurance(world, player.getY(), goal);
        boolean missing = n != 0 && supply == null && !glideOnly;
        levels = supply == null ? "" : supply.levels();
        boolean live = airborne || !exact && n != 0;
        n = levels.length();
        targetEvent(goal, n, live);
        if (FlightEffects.blocked(player)) {
            stop("ACTIVE_EFFECT");
            return;
        }
        if (!live && FlightEffects.slowFallingTicks(player) > 0) {
            stop("SLOW_FALLING_STATIC");
            return;
        }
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
        if (goal.center().y() < GameData.bottom(world) + 1 || goal.center().y() > GameData.top(world) - 1) {
            stop("TARGET_HEIGHT");
            return;
        }
        survey = view(goal, n, airborne, live);
        if (live && !airborne && n >= 3 && survey.cycleFloor == null) {
            var places = Places.get(mc);
            if (places != null && places.prediction.prepare(mc, places, survey))
                awaitPrediction(places.prediction);
        }
        if (!automatic() && log.detailed)
            notifyPlayer(mc, tr("chat.scan", FlightKeys.INTERRUPT.instruction()));
    }

    private int durability(boolean live) {
        var gear = WingSupply.inspect(player);
        return live ? gear.durability() : gear.launchLife();
    }

    private boolean matchesGear(WingSupply wings) {
        return survey.live
                ? wings.durability() == task.gear().durability() && wings.bonus() == survey.wearBonus
                : wings.launchLife() == task.gear().durability();
    }

    private Survey view(Target goal, int count, boolean glide, boolean live) {
        var wings = WingSupply.inspect(player);
        int slow = FlightEffects.slowFallingTicks(player);
        // The preview starts at departure, not at the beginning of the countdown.
        if (!glide && automatic() && slow != Integer.MAX_VALUE) slow = max(0, slow - remainingDelay());
        return new Survey(
                world,
                new Start(
                        glide ? Mode.GLIDE : Mode.GROUND,
                        position(player),
                        glide ? velocity(player) : Vec.ZERO,
                        look(player),
                        glide ? Physics.DEFAULT_JUMP_POWER : jumpPower(player), slow),
                goal,
                new Gear(live ? wings.durability() : wings.launchLife(), count, 0),
                count,
                live,
                floor,
                live ? wings.bonus() : 0);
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
        return automatic() && flying() && diversion == null && (cruise == null || !cruise.recovering())
                && current().mode() == Mode.GLIDE;
    }

    void redirect(Place next) {
        if (!canRedirect()) return;
        if (next.target().equals(point.target())) {
            candidate = null;
            notice(tr("chat.continue", point.name()));
            return;
        }
        candidate = next;
        candidateUntil = player.tickCount + 100;
        if (!coasting() && log.detailed) notifyPlayer(mc, tr("chat.reroute_wait", next.name()));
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
        if (place.y() < GameData.bottom(world) + 1 || place.y() > GameData.top(world) - 1)
            throw new IllegalArgumentException("TARGET_HEIGHT");
        return view(place.target(), survey.count - current().requested(), true, true);
    }

    private void switchTarget() {
        if (!canRedirect() || player.tickCount >= candidateUntil) {
            candidate = null;
            notice(tr("chat.reroute_cancel"));
            return;
        }
        // Never transfer an unknown rocket state to the new controller.
        if (!coasting()) return;
        var next = candidate;
        candidate = null;
        if (durability(true) < 4) {
            notifyPlayer(mc, tr("chat.reroute_wings"));
            return;
        }
        int remaining = survey.count - current().requested();
        String suffix = supply == null ? "" : supply.levels();
        if (remaining != suffix.length() || remaining > 0 && !supply.reconcile(player.getInventory())) {
            notifyPlayer(mc, tr("chat.reroute_stock"));
            return;
        }
        Survey proposal;
        try {
            proposal = redirectView(next);
        } catch (IllegalArgumentException ex) {
            notifyPlayer(mc, tr("chat.reroute_target"));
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
            notifyPlayer(mc, tr("chat.reroute_failed", explain("PLAN_" + probe.status())));
            return;
        }
        resume(next, proposal, probe, suffix, false);
        notice(tr("chat.rerouted", point.name()));
    }

    private void resume(Place next, Survey proposal, Preflight probe, String suffix, boolean alternate) {
        // Redirects share the authorization and the last automatic selection.
        var previous = log;
        log = new Journal("plan", world.dimension().toString(), before, previous.detailed);
        lastDirectory = log.directory;
        previous.event("final", "actual", before);
        previous.event("continue", "next", log.name);
        previous.end("REDIRECTED", phase(), task, false);
        log.event("resume", "previous", previous.name);
        spent += current().requested();
        nearby = alternate;
        levels = suffix;
        point = next;
        survey = proposal;
        // A ground departure with zero rockets follows a fixed route until its first redirect.
        cursor = null;
        policy = null;
        nextReserveCheck = 0;
        coastTrigger = null;
        nextRecoveryCheck = 0;
        totalWork = 0;
        targetEvent(proposal.target, suffix.length(), true);
        prepare(probe);
        cruise = launch();
        launchTick = player.tickCount;
        log.event("start", "actual", before, "allowDiversion", true);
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
        notifyPlayer(mc, String.join(" · ", destination(), tr("chat.ready"), instructions()));
    }

    void before() {
        before = null;
        cmd = null;
        if (recording && log.error != null) {
            stop(log.error);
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
        if (!mc.isPaused() && FlightEffects.blocked(player)) {
            stop("ACTIVE_EFFECT");
            return;
        }
        if (!flying()) {
            if (automatic()
                    && (Game.screen(mc) != null || Game.overlay(mc) || groundInput())) {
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
            if (Game.screen(mc) != null || Game.overlay(mc) || groundInput()) {
                stop("CANCELLED");
                return;
            }
            // A slow frame can run jump, deploy and the entire acknowledgement
            // window before the server gets to process the rocket request.
            if (!airborne && supply != null && GameData.delta(mc) >= 2) {
                if (catchUp++ == 0)
                    log.event("launchWait", "deltaTicks", GameData.delta(mc));
                if (catchUp >= 40) stop("CLIENT_BUSY");
                return;
            }
            boolean stocked =
                    survey.count == 0 || supply != null && supply.reconcile(player.getInventory());
            var gear = WingSupply.inspect(player);
            if (!matchesGear(gear) || !stocked) {
                stop("GEAR_CHANGED");
                return;
            }
            if (!airborne && prepared == null && task.start().jumpPower() != jumpPower(player)) {
                // A static policy was verified off-thread for one particular jump.
                stop("JUMP_CHANGED");
                return;
            }
            int slow = FlightEffects.slowFallingTicks(player);
            if (!airborne && prepared == null && slow != task.start().slowFallingTicks()) {
                stop("SLOW_FALLING_STATIC");
                return;
            }
            if (!airborne && prepared != null) {
                Preflight checked;
                if (prepared.task().start().jumpPower() != jumpPower(player)
                        || prepared.task().start().slowFallingTicks() != slow) {
                    survey = view(survey.target, survey.count, false, true);
                    checked = Preflight.plan(survey, survey.freeze().withTarget(prepared.landing()),
                            levels, survey.cycleFloor, prepared.pilot().suggestions());
                } else checked = prepared.recheck(survey, levels, survey.cycleFloor);
                if (checked != prepared) {
                    prepare(checked);
                    if (active != this) return;
                }
            }
            // Wait for the countdown, route and stock checks before touching the chest slot.
            if (!airborne && !WingSupply.wearing(player)) {
                if (unavailable()) {
                    stop("PLAYER_CHANGED");
                    return;
                }
                if (!inventoryFree(mc)) {
                    stop("INVENTORY_BUSY");
                    return;
                }
                outfit = gear.dress(mc);
                log.event("equip", "source", gear.source(), "equipped", outfit != null);
                if (outfit == null || !matchesGear(WingSupply.inspect(player))) {
                    stop("WING_SWAP_FAILED");
                    return;
                }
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
        // LANDING starts only after verified contact. An armor mod may already
        // have equipped a chestplate while the glide pose is still clearing.
        if (unavailable() || (current().mode() != Mode.LANDING && wings(player) < 2)) {
            stop("PLAYER_CHANGED");
            return;
        }
        int remaining = FlightEffects.slowFallingTicks(player);
        if (current().mode() != Mode.LANDING && current().slowFallingTicks() != remaining) {
            if (cruise == null || diversion != null || !cruise.updateSlowFalling(remaining)) {
                stop("SLOW_FALLING_CHANGED");
                return;
            }
            log.slowFalling(remaining);
            log.event("slowFalling", "tick", current().tick() + 1, "remaining", remaining);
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
                var next = outfit == null ? null : outfit.replacement(player, spare.source());
                boolean equipped = spare.equip(mc);
                if (equipped) outfit = next;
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
        // Equipping wings can itself change the jump attribute.
        if (cmd.actions().contains(Action.JUMP) && task.start().jumpPower() != jumpPower(player)) {
            stop("JUMP_CHANGED");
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
        if (FlightEffects.blocked(player)) return "ACTIVE_EFFECT";
        if (frame.mode() == Mode.LANDING) {
            var target = landing();
            if (target.outside(actual.p()) || !FlightMonitor.atLandingHeight(actual.p().y(), target.center().y()))
                return "MISSED_TARGET";
            if (frame.contactTick() == frame.tick() && cmd != null) {
                if (!actual.grounded()) return "NO_CONTACT";
                var impact =
                        before.gliding() || cmd.actions().contains(Action.DEPLOY)
                                ? Physics.glide(before.v(), actual.look(), false, before.slowFallingTicks() > 0).move()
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

    // A redirect starts a new airborne survey. Never join its new destination
    // to the previous departure, or learn from an alternate landing.
    private boolean originalRoute() {
        return !diverting() && survey.start.mode() == Mode.GROUND && mc.level == world && mc.player == player;
    }

    private void rememberArrival(Vec landing) {
        if (flown == null || !originalRoute()) return;
        var places = Places.get(mc);
        if (places == null) return;
        List<Cruise.Passage> learned = cruise == null ? List.of() : cruise.learned();
        var trip = RouteCache.Trip.of(survey.start.position(), survey.target.center());
        int count = places.routes.remember(flown, trip, landing, learned);
        if (count > 0) log.event("routeLearned", "points", count, "detours", learned.size());
    }

    // FlightMonitor has already checked the tick, movement, pose, collisions and damage.
    // Only a live automatic flight with its original authorization may attempt recovery.
    private boolean recoverPush(Sample actual, Replay.Frame expected) {
        if (cruise == null || cmd == null || !automatic() || !originalRoute() || cruise.recovering()
                || invalid != null || unavailable() || FlightEffects.blocked(player)
                || groundInput() || actual.wings() <= 3 || supply == null
                || abs(IEEEremainder(actual.look().yaw() - expected.look().yaw(), 360)) > .01
                || abs(actual.look().pitch() - expected.look().pitch()) > .01
                || supply.remaining() != survey.count - expected.requested()) return false;
        long start = System.nanoTime();
        int work = cruise.recoverPush(actual.p(), actual.v());
        totalWork += abs(work);
        log.event("pushRecovery", "tick", expected.tick(), "accepted", work > 0,
                "work", abs(work), "nanos", System.nanoTime() - start);
        if (work <= 0) return false;
        // Recovery shares this tick's observations. The next live decision rereads the world.
        log.observation(observed, expected.tick());
        log.push(expected.tick(), actual);
        return true;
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
                                : cruise.observeLive(actual.v());
        if (cruise != null && cruise.ignitionHoldUntil() > hold)
            log.event(
                    "earlyCoast", "tick", frame.tick(), "nextIgnition", cruise.ignitionHoldUntil());
        if (cruise != null && cruise.lateTicks() > 0)
            log.event("lateThrust", "tick", frame.tick(), "extra", cruise.lateTicks(),
                    "deltaTicks", GameData.delta(mc));
        var fault = check(actual, frame);
        if ("VELOCITY_DRIFT".equals(fault)) {
            log.drift(player, actual, frame);
            if (recoverPush(actual, frame)) {
                frame = cruise.frame();
                fault = check(actual, frame);
            }
        }
        log.tick(before, actual, cmd, cmd == null ? null : frame, stable, fault);
        last = actual;
        if (fault != null) {
            stop(fault);
            return;
        }
        if (actual.gliding() && originalRoute()) {
            if (flown == null) {
                var places = Places.get(mc);
                if (places != null) flown = places.routes.begin(survey.start.position(), survey.target.center());
            }
            if (flown != null) flown.sample(actual.p());
        }
        if (camera != null && actual.gliding()) camera.gliding(mc);
        if (standing()) {
            releaseCamera(true);
            // Let the server process the exchange during the settlement window,
            // well before an optional disconnect on the last stable tick.
            if (outfit != null && inventoryFree(mc)) restoreEquipment();
        }
        if (frame.result() == Replay.Result.SUCCESS && stable >= 20) {
            rememberArrival(actual.p());
            stop(diverting() ? "DIVERTED" : "SUCCESS");
            return;
        }
        // Only a verified sample at the requested destination may release a held direction.
        // Keep the independent 20-tick settlement criterion for unattended flights.
        if (!diverting()
                && standing()
                && (actual.forward() != actual.back() || actual.left() != actual.right())) {
            rememberArrival(actual.p());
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
        GameData.dot(world, p, rgb);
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
        if (diverting() || cruise != null && cruise.recovering() && cruise.awaitingCoast())
            return tr("stage.divert");
        if (cruise != null && current().mode() == Mode.GLIDE && cruise.phase() != null)
            return switch (cruise.phase()) {
                case CLIMB -> tr("stage.climb");
                case CYCLE -> tr("stage.glide");
                case APPROACH -> tr("stage.approach");
            };
        return switch (current().mode()) {
            case GROUND, AIR -> tr("stage.takeoff");
            case LANDING -> tr("stage.landing", stable);
            case GLIDE -> task.target().distance(position(player)) < 20 ? tr("stage.near") : tr("stage.cruise");
        };
    }

    private String phase() {
        if (recording) return "observe";
        if (flying()) return current().mode() == Mode.LANDING ? "landing" : "flight";
        if (preview != null) return "preview";
        return task == null ? "survey" : "planning";
    }

    private void notice(String text) {
        if (log.detailed) notifyPlayer(mc, text);
        else Game.status(mc, Component.literal(text));
    }

    private String explain(String reason) {
        if (reason.startsWith("PLAN_") || reason.startsWith("PREFIX_")) {
            String code = reason.substring(reason.indexOf('_') + 1);
            if (code.startsWith("APPROACH_") || code.equals("SLIDE")) return tr("reason.approach");
            return switch (code) {
                case "START_NO_SUPPORT" -> tr("reason.start_no_support");
                case "START_BLOCKED", "START_DANGER", "START" -> tr("reason.start_blocked");
                case "JUMP_BLOCKED" -> tr("reason.jump_blocked");
                case "JUMP_DANGER" -> tr("reason.jump_danger");
                case "START_UNKNOWN", "JUMP_UNKNOWN" -> tr("reason.start_unknown");
                case "DEPARTURE_SEARCH" -> tr("reason.departure_search");
                case "DEPARTURE_BUDGET" -> tr("reason.departure_budget");
                case "CORRIDOR_SEARCH" -> tr("reason.corridor_search");
                case "CORRIDOR_BUDGET" -> tr("reason.corridor_budget");
                case "CORRIDOR_PREFIX" -> tr("reason.corridor_prefix");
                case "EXPLORATION_BLOCKED" -> tr("reason.exploration_blocked");
                case "EXPLORATION_RESERVE" -> tr("reason.exploration_reserve");
                case "CORRIDOR_VERTICAL_SEARCH" -> tr("reason.vertical_search");
                case "CORRIDOR_VERTICAL_BUDGET" -> tr("reason.vertical_budget");
                case "CORRIDOR_VERTICAL_STALLED" -> tr("reason.vertical_stalled");
                case "ESTIMATE_SPENT" -> tr("reason.estimate_spent");
                case "ESTIMATE_TIME" -> tr("reason.estimate_time");
                case "WING_RESERVE" -> tr("reason.wing_reserve");
                case "ROCKET_RESERVE" -> tr("reason.rocket_reserve");
                case "ROUTE_RESERVE" -> tr("reason.route_reserve");
                case "ESTIMATE_ROUTE" -> tr("reason.estimate_route");
                case "ENDURANCE_HEIGHT" -> tr("reason.endurance_height");
                case "ENDURANCE_CLIMB" -> tr("reason.endurance_climb");
                case "ENDURANCE_CYCLE" -> tr("reason.endurance_cycle");
                case "UNKNOWN" -> tr("reason.unknown");
                case "ROUTE_SEARCH" -> tr("reason.route_search");
                case "THRUST_TIMEOUT" -> tr("reason.thrust_timeout");
                case "ROUTE_BUDGET", "STEP_LIMIT", "TIMEOUT" -> tr("reason.route_budget");
                case "VERIFICATION_FAILED" -> tr("reason.prediction");
                case "TARGET_SUPPORT" -> tr("reason.target_support");
                case "TARGET_CLEARANCE" -> tr("reason.target_clearance");
                case "TARGET_UNKNOWN" -> tr("reason.target_unknown");
                default -> tr("reason.no_route");
            };
        }
        if (reason.startsWith("INVALID UNLOADED_CHUNK")) return tr("reason.unloaded_chunk");
        if (reason.startsWith("PREDICTION_")) return tr("reason.prediction");
        return switch (reason) {
            case "SUCCESS" -> tr("reason.success");
            case "ARRIVED" -> tr("reason.arrived");
            case "DIVERTED" -> tr("reason.diverted");
            case "DIVERSION_CHANGED" -> tr("reason.diversion_changed");
            case "CANCELLED" -> tr("reason.cancelled");
            case "ALREADY_HERE" -> tr("reason.already_here");
            case "CHECK_ELYTRA" -> tr("reason.check_elytra");
            case "WING_SWAP_FAILED" -> tr("reason.wing_swap_failed");
            case "INSUFFICIENT_ROCKETS" -> tr("reason.insufficient_rockets");
            case "INVENTORY_BUSY" -> tr("reason.inventory_busy");
            case "STAND_STILL", "START_CHANGED" -> tr("reason.stand_still");
            case "CLIENT_BUSY" -> tr("reason.client_busy");
            case "AIR_UNCONFIRMED" -> tr("reason.air_unconfirmed");
            case "TARGET_HEIGHT" -> tr("reason.target_height");
            case "INVALID WORLD_BORDER" -> tr("reason.world_border");
            case "INVALID AREA_LIMIT", "INVALID OCCUPANCY_LIMIT" -> tr("reason.area_limit");
            case "GEAR_CHANGED", "ROCKET_CHANGED" -> tr("reason.gear_changed");
            case "PLAYER_CHANGED" -> tr("reason.player_changed");
            case "SLOW_FALLING_STATIC" -> tr("reason.slow_falling_static");
            case "SLOW_FALLING_CHANGED" -> tr("reason.slow_falling_changed");
            case "JUMP_CHANGED" -> tr("reason.jump_changed");
            case "ACTIVE_EFFECT" -> tr("reason.active_effect", FlightEffects.blockers(player));
            case "DEPLOY_REJECTED" -> tr("reason.deploy_rejected");
            case "USE_REJECTED" -> tr("reason.use_rejected");
            case "POSITION_DRIFT" -> tr("reason.position");
            case "VELOCITY_DRIFT" -> tr("reason.velocity");
            case "TICK_GAP" -> tr("reason.tick_gap");
            case "MODE_DRIFT", "STATE_CHANGED" -> tr("reason.drift");
            case "HORIZONTAL_COLLISION", "VERTICAL_COLLISION" -> tr("reason.collision");
            case "DAMAGE" -> tr("reason.damage");
            case "CHUNK_CHANGED", "BLOCK_CHANGED" -> tr("reason.terrain_changed");
            case "PREVIEW_EXPIRED" -> tr("reason.preview_expired");
            case "ROTATION_CHANGED" -> tr("reason.rotation_changed");
            case "LOG_ERROR" -> tr("reason.log_error");
            case "TRACE_LIMIT", "TRACE_BACKLOG" -> tr("reason.trace_limit");
            case "EXCEPTION" -> tr("reason.exception");
            case "LOST_GROUND" -> tr("reason.lost_ground");
            case "MISSED_TARGET" -> tr("reason.missed_target");
            case "NO_CONTACT" -> tr("reason.no_contact");
            case "HARD_LANDING" -> tr("reason.hard_landing");
            case "SETTLE_TIMEOUT" -> tr("reason.settle_timeout");
            default -> tr("reason.stopped");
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
                    "WORLD_CHANGED",
                    "DISCONNECT",
                    "SHUTDOWN" ->
                    false;
            default -> true;
        };
    }

    private void restoreEquipment() {
        if (equipmentReleased) return;
        equipmentReleased = true;
        if (supply != null) log.event("restoreSlot", "restored", supply.restore(player.getInventory()));
        if (outfit != null) {
            log.event("restoreChest", "restored", outfit.restore(mc));
            outfit = null;
        }
    }

    void close(String reason) {
        stopPrediction();
        if (prediction != null) prediction.cancelAutomatic();
        if (pending != null) pending.cancel(true);
        if (log == null) return;
        if (!flying()) recordDeparture();
        if (flying() && valid()) {
            var f = current();
            int until = cruise == null ? 0 : cruise.ignitionHoldUntil() - f.tick() - 1;
            if (f.awaitingThrust()) until = 10 * (supply.lastLevel() + 1) + 11 + Plan.DELAY;
            GlideWatch.remember(player, player.tickCount + Math.max(until, f.boostLeft()));
        }
        boolean arrived = reason.equals("SUCCESS") || reason.equals("ARRIVED");
        // A ground refusal can follow an exchange if the world changed
        // during the countdown. Never remove wings during an airborne handover.
        if (valid() && player.onGround() && (arrived || reason.equals("DIVERTED")
                || outfit != null && (!flying() || current().mode() == Mode.GROUND)))
            restoreEquipment();
        if (reason.equals("DAMAGE") && valid()) {
            // Health and damage events can arrive separately. This is a hint,
            // never evidence that would justify ignoring a health decrease.
            var source = player.getLastDamageSource();
            log.event("damage", "tick", player.tickCount, "health", player.getHealth(),
                    "lastSource", source == null ? "unknown" : source.getMsgId());
        }
        if (valid()) log.event("final", "actual", Sample.capture(player));
        if (cruise != null) log.event("cruise", "work", totalWork, "targetKnown", seen);
        boolean emergency = emergency(reason);
        boolean pause = emergency && canPause(mc);
        // Only the verified settlement path in after() can authorize a remote exit.
        boolean logout = reason.equals("DIVERTED") && diverting() && stable >= 20
                && valid() && remote(mc) && Settings.INSTANCE.disconnectOnDiversion
                && player.onGround() && !player.isFallFlying() && velocity(player).horizontal() < .1;
        if (logout) log.event("disconnectOnDiversion", "stable", stable);
        // A busy container can retain the mouse. Do not discard its contents
        // or announce a pause that the open screen prevents.
        boolean blocked = emergency && (pause || !player.onGround()) && !closeForHandoff(mc);
        if (blocked) pause = false;
        // The integrated server pauses asynchronously. This records the request only.
        if (pause) mc.pauseGame(false);
        log.end(reason, phase(), task, pause);
        if (logout) {
            player.connection.getConnection().disconnect(Component.literal(tr("reason.diverted")));
            return;
        }
        String detail = "";
        if (evidence != null && evidence.cell() != null && evidence.attempts() <= 1) {
            var c = evidence.cell();
            detail = " [" + c.x() + ", " + c.y() + ", " + c.z() + "]";
        }
        if (!valid()) return;
        boolean cancelled = reason.equals("CANCELLED");
        // /et stop can run before vanilla dismisses the chat screen.
        if (flying() && cancelled && !closeForHandoff(mc)) {
            notifyPlayer(mc, "§c" + tr("chat.handover_blocked"));
            return;
        }
        String result = flying() && cancelled ? tr("chat.manual") : explain(reason);
        if (!log.detailed && (arrived || cancelled || reason.equals("ALREADY_HERE")
                || reason.equals("REPLACED"))) {
            if (!reason.equals("REPLACED")) notice(result);
            return;
        }
        String warning = "";
        if (blocked) warning = "§c" + tr("chat.handover_blocked") + "§r ";
        else if (reason.equals("DIVERTED")) {
            if (pause) warning = "§e" + tr("chat.paused") + "§r ";
        } else if (pause) warning = "§c" + tr("chat.handover") + "§r ";
        else if (flying() && !arrived && !cancelled) warning = "§c" + tr("chat.urgent") + "§r ";
        if (log.detailed && !cancelled && !arrived) result += detail + " (" + reason + ")";
        notifyPlayer(mc, warning + result, reason.equals("LOG_ERROR") ? null : log.directory);
        if (survey != null && survey.live && player.onGround() && !player.isFallFlying()
                && (reason.startsWith("PLAN_CORRIDOR_") || blockedPassage && reason.equals("DIVERTED") && stable >= 20)) {
            var hint = WallHint.find(position(player), survey.target.center(), survey::material);
            if (hint != null) {
                var a = hint.first();
                var b = hint.last();
                var bend = hint.bend();
                if (bend == null) notifyPlayer(mc, tr("chat.wall",
                        a.x(), a.y(), a.z(), b.x(), b.y(), b.z(), hint.blocks()));
                else notifyPlayer(mc, tr("chat.wall_bend", a.x(), a.y(), a.z(),
                        bend.x(), bend.z(), b.x(), b.z(), hint.blocks()));
            }
        }
    }
}
