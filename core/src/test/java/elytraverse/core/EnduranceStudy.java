package elytraverse.core;

import static elytraverse.core.Scenario.*;
import static elytraverse.core.Scenario.Action.*;
import static java.lang.Math.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Supplier;

/** Offline experiment on a static route. Never dispatches live controls. */
public final class EnduranceStudy {
    static final double FLOOR = 336;
    private static final int WINDOW = 96, HORIZON = 18;
    private final Scenario task;
    private final Replay world;
    private final Terrain view;
    private final int limit;
    private final double floor;
    private final List<Control> path = new ArrayList<>();
    private final Set<Integer> confirms = new HashSet<>();
    private final Map<Integer, Integer> burns = new HashMap<>();
    private Replay.Frame frame;
    private int work;
    private double low = Double.POSITIVE_INFINITY, high = Double.NEGATIVE_INFINITY;

    record Flight(Plan plan, int entry, int exit, int cycles, double low, double high, int work) {}

    record Timing(int burn, int delay) {
        Timing {
            if (burn < 20 || burn > 51 || delay < 1 || delay > 2)
                throw new IllegalArgumentException("expected 20..51 thrust ticks and a delay of 1 or 2");
        }
    }

    static Supplier<Timing> varied(int level, long seed) {
        if (level < 1 || level > 3) throw new IllegalArgumentException("expected level 1..3");
        var random = new SplittableRandom(seed);
        return () -> new Timing(10 * (level + 1) + random.nextInt(12), random.nextInt(1, 3));
    }

    EnduranceStudy(Scenario task) {
        this(task, FLOOR);
    }

    EnduranceStudy(Scenario task, double floor) {
        task.requireStaticTask();
        if (!Double.isFinite(floor)) throw new IllegalArgumentException("expected a finite floor");
        if (floor < task.known().min().y()
                || floor + Terrain.GLIDING > task.known().max().y() + 1.0)
            throw new IllegalStateException("UNKNOWN cruise floor outside the declared volume");
        this.floor = floor;
        if (task.start().mode() != Mode.GROUND || task.gear().durability() < 32)
            throw new IllegalArgumentException("expected ground start and at least 32 durability");
        this.task = task;
        limit = (int) min(task.limits().ticks(), min(8000, (task.gear().durability() - 3L) * 20));
        var reference = new Replay(task);
        frame = reference.initial();
        if (frame.result() != Replay.Result.RUNNING) throw new IllegalStateException(frame.result().name());

        // Only the actual motion advances the window, never a forecast or search branch.
        var terrain = reference.snapshot();
        view = new Terrain(task.known(), c -> {
            var p = frame.position();
            if (abs(c.x() - floor(p.x())) > WINDOW || abs(c.z() - floor(p.z())) > WINDOW)
                return Terrain.Block.UNKNOWN;
            return terrain.at(c.x(), c.y(), c.z());
        });
        world = new Replay(task, view);
        frame = world.initial();
    }

    private Physics.Look aim(double pitch) {
        var delta = task.target().center().add(frame.position().scale(-1));
        return GlidePath.look(GlidePath.bearing(delta), pitch);
    }

    private void tick(Control cmd) {
        int t = frame.tick() + 1;
        var result = world.step(cmd.look(), cmd.actions(), confirms.contains(t), burns.getOrDefault(t, 0));
        frame = world.frame(result);
        work++;
        if (result != Replay.Result.RUNNING && result != Replay.Result.SUCCESS)
            throw new IllegalStateException(result + " at tick " + t);
        if (t >= limit && result != Replay.Result.SUCCESS)
            throw new IllegalStateException("TIME_LIMIT at tick " + t);

        if (cmd.actions().isEmpty() && !path.isEmpty() && path.getLast().look().equals(cmd.look())) {
            var prev = path.removeLast();
            cmd = new Control(prev.ticks() + 1, cmd.look(), prev.actions());
        }
        path.add(cmd);
    }

    // Draw timing only after committing to an ignition. The controller only sees
    // the motion that has actually occurred, not the simulator's burn counter.
    private boolean launchTick(Control cmd, Supplier<Timing> timing) {
        if (cmd.actions().contains(IGNITE)) {
            var event = timing.get();
            confirms.add(frame.tick() + 1 + Plan.ACK);
            burns.put(frame.tick() + 1 + event.delay, event.burn);
        }
        var before = frame.velocity();
        tick(cmd);
        if (frame.mode() != Mode.GLIDE) throw new IllegalStateException("lost glide during climb");
        var off = Physics.glide(before, cmd.look(), false).velocity();
        var on = Physics.glide(before, cmd.look(), true).velocity();
        work += 2;
        return Guidance.dist(frame.velocity(), on) < Guidance.dist(frame.velocity(), off);
    }

    // At burnout spend the remaining climb before requesting another rocket.
    private void launch(Supplier<Timing> timing) {
        tick(new Control(1, aim(-50), Set.of(JUMP)));
        int pitch = -50, waitUntil = 0;
        boolean thrust = false;
        while (true) {
            boolean deploy = frame.mode() == Mode.AIR;
            boolean powered = thrust || frame.tick() < waitUntil;
            boolean ignite = !powered && (deploy || frame.velocity().y() < .2);
            if (ignite) {
                // Leave room for a short initial cycle. Its true low point is checked below.
                if (!deploy && frame.position().y() >= floor + 84) return;
                if (Cruise.mayLeaveOwner(frame.velocity().scale(Plan.DELAY)))
                    throw new IllegalStateException("unsafe ignition at tick " + frame.tick());
                waitUntil = frame.tick() + 1 + Plan.DELAY;
            }
            int target = ignite || powered ? -50 : -20;
            pitch += clamp(target - pitch, -Endurance.SLEW, Endurance.SLEW);
            Set<Action> actions = deploy ? Set.of(DEPLOY, IGNITE) : ignite ? Set.of(IGNITE) : Set.of();
            thrust = launchTick(new Control(1, aim(pitch), actions), timing);
        }
    }

    private void coast(Endurance.Profile arc) {
        var steps = Plan.expand(arc.controls());
        work += arc.ticks();
        for (int i = 0; i < steps.size(); i++) {
            var preview = world.fork();
            for (int j = i; j < min(steps.size(), i + HORIZON); j++) {
                var result = preview.step(steps.get(j).look(), Set.of());
                work++;
                if (result != Replay.Result.RUNNING)
                    throw new IllegalStateException("cruise prefix " + result + " at tick " + frame.tick());
            }
            tick(steps.get(i));
            double y = frame.position().y();
            if (frame.mode() != Mode.GLIDE || frame.thrust() || y < floor)
                throw new IllegalStateException("lost cruise conditions at tick " + frame.tick());
            low = min(low, y);
            high = max(high, y);
        }
        if (!frame.velocity().equals(arc.end())) throw new AssertionError("cycle velocity");
    }

    private void approach() {
        var l = task.limits();
        var glide = new Scenario(
                task.known(), new Start(Mode.GLIDE, frame.position(), frame.velocity(), frame.look()),
                new Gear(task.gear().durability(), 0, 0), task.target(),
                new Limits(limit - frame.tick(), 0, l.horizontal(), l.descent()),
                task.glideTicks(), List.of(), Map.of(), Set.of(), Map.of(), Set.of());
        var pilot = new Cruise(glide, view, "");
        while (frame.result() == Replay.Result.RUNNING) {
            var decision = pilot.decide(false);
            if (decision.command() == null)
                throw new IllegalStateException("approach " + decision.status() + " at tick " + frame.tick());
            work += decision.work();
            tick(decision.command());
            var expected = pilot.observe(frame.velocity());
            if (!expected.position().equals(frame.position()) || !expected.velocity().equals(frame.velocity()))
                throw new AssertionError("approach prediction");
        }
    }

    Flight solve(Supplier<Timing> timing) {
        launch(timing);
        int entry = frame.tick(), cycles = 0;
        low = high = frame.position().y();
        // Hand over inside a conservative fraction of the level-glide range.
        // This trigger is a heuristic. Only the full approach replay can establish arrival.
        while (task.target().distance(frame.position()) > 4.5 * (frame.position().y() - task.target().center().y())) {
            var arc = Endurance.next(frame.velocity(), frame.position().y(), aim(-20).yaw(),
                    floor, task.known().max().y() + 1.0);
            if (arc == null) throw new IllegalStateException("altitude envelope at tick " + frame.tick());
            coast(arc);
            cycles++;
        }
        if (cycles == 0) throw new IllegalStateException("route too short for a cycle");
        int exit = frame.tick();
        approach();

        var flight = new Scenario(task.known(), task.start(), task.gear(), task.target(),
                task.limits(), task.glideTicks(), List.copyOf(path), task.edits(),
                Set.copyOf(confirms), Map.copyOf(burns), Set.of());
        var trace = new ArrayList<Replay.Frame>();
        var end = Replay.run(flight, trace::add);
        if (end.result() != Replay.Result.SUCCESS || !end.equals(frame)) throw new AssertionError("verification");
        return new Flight(new Plan(flight, List.copyOf(trace)), entry, exit, cycles, low, high, work + end.tick());
    }

    private static final String USAGE =
            "usage: EnduranceStudy FILE.task [--floor Y] [burnTicks [delay] | --varied level seed]";

    public static void main(String... args) {
        try {
            var options = new ArrayList<>(List.of(args));
            if (options.isEmpty()) throw new IllegalArgumentException(USAGE);
            var input = Path.of(options.removeFirst());
            double floor = FLOOR;
            int index = options.indexOf("--floor");
            if (index >= 0) {
                options.remove(index);
                if (index == options.size()) throw new IllegalArgumentException(USAGE);
                floor = Double.parseDouble(options.remove(index));
            }
            Supplier<Timing> timing;
            if (options.size() == 3 && options.getFirst().equals("--varied")) {
                timing = varied(Integer.parseInt(options.get(1)), Long.parseLong(options.get(2)));
            } else {
                if (options.size() > 2) throw new IllegalArgumentException(USAGE);
                int burn = options.isEmpty() ? 40 : Integer.parseInt(options.getFirst());
                int delay = options.size() > 1 ? Integer.parseInt(options.get(1)) : 2;
                var fixed = new Timing(burn, delay);
                timing = () -> fixed;
            }
            String text = Files.readString(input);
            var task = Scenario.parseTask(text);
            var r = new EnduranceStudy(task, floor).solve(timing);
            var trace = r.plan.trace();
            var end = trace.getLast();
            double distance = trace.get(r.exit).position().add(trace.get(r.entry).position().scale(-1)).horizontal();
            var handoff = trace.get(r.exit).position();
            System.err.printf(Locale.ROOT,
                    "%s ticks=%d rockets=%d entry=%d exit=%d cycles=%d coast=%.3f low=%.3f high=%.3f "
                            + "exitY=%.3f remaining=%.3f work=%d floor=%.3f%n",
                    end.result(), end.tick(), end.requested(), r.entry, r.exit, r.cycles, distance, r.low, r.high,
                    handoff.y(), task.target().distance(handoff), r.work, floor);
            System.out.print(text.stripTrailing() + "\n" + r.plan.script());
        } catch (IOException | IllegalArgumentException e) {
            System.err.println("INVALID_INPUT " + e.getMessage());
            System.exit(2);
        } catch (IllegalStateException e) {
            System.err.println("NO_PLAN " + e.getMessage());
            System.exit(1);
        }
    }
}
