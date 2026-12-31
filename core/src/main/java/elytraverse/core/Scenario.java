package elytraverse.core;

import elytraverse.core.Physics.Look;
import elytraverse.core.Terrain.*;

import java.util.*;

/** Public, line-oriented input. Durations stay compressed even on long runs. */
public record Scenario(Box known, Start start, Gear gear, Target target, Limits limits, int glideTicks,
                       List<Control> controls, Map<Integer, List<Edit>> edits,
                       Set<Integer> confirmations, Map<Integer, Integer> burns, Set<Integer> cancellations,
                       Push push, Map<Integer, Integer> slowFallingUpdates) {
    public Scenario(Box known, Start start, Gear gear, Target target, Limits limits, int glideTicks,
                    List<Control> controls, Map<Integer, List<Edit>> edits,
                    Set<Integer> confirmations, Map<Integer, Integer> burns, Set<Integer> cancellations, Push push) {
        this(known, start, gear, target, limits, glideTicks, controls, edits, confirmations, burns, cancellations,
                push, Map.of());
    }

    public Scenario(Box known, Start start, Gear gear, Target target, Limits limits, int glideTicks,
                    List<Control> controls, Map<Integer, List<Edit>> edits,
                    Set<Integer> confirmations, Map<Integer, Integer> burns, Set<Integer> cancellations) {
        this(known, start, gear, target, limits, glideTicks, controls, edits, confirmations, burns, cancellations, null);
    }

    // One measured post-move sample. Never available in a planning task.
    public record Push(int tick, Vec position, Vec velocity) {}
    public enum Mode { GROUND, AIR, GLIDE, LANDING }
    public enum Action { JUMP, DEPLOY, IGNITE }
    public record Start(Mode mode, Vec position, Vec velocity, Look look, float jumpPower, int slowFallingTicks) {
        public Start(Mode mode, Vec position, Vec velocity, Look look) {
            this(mode, position, velocity, look, Physics.DEFAULT_JUMP_POWER);
        }

        public Start(Mode mode, Vec position, Vec velocity, Look look, float jumpPower) {
            this(mode, position, velocity, look, jumpPower, 0);
        }

        public Start {
            require(slowFallingTicks >= 0, "invalid slow falling duration");
            require(jumpPower >= Physics.MIN_SPEED && jumpPower <= 128, "jump power out of range");
            require(mode == Mode.GROUND || jumpPower == Physics.DEFAULT_JUMP_POWER, "jump power requires GROUND");
        }
    }
    public record Gear(int durability, int rockets, int boostTicks) {}
    public record Target(String surface, Vec center, double radius, double tolerance, int drop) {
        public Target(String surface, Vec center, double radius, double tolerance) {
            this(surface, center, radius, tolerance, 0);
        }

        public Target {
            if (drop < 0 || drop > 1) throw new IllegalArgumentException("invalid surface search depth");
        }

        public double distance(Vec p) {
            return Math.hypot(p.x() - center.x(), p.z() - center.z());
        }

        public boolean outside(Vec p) {
            return distance(p) > radius;
        }
    }
    public record Limits(int ticks, int rockets, double horizontal, double descent) {}
    public record Control(int ticks, Look look, Set<Action> actions) {}
    public record Edit(Box box, Block block) {}

    public Scenario withTarget(Target resolved) {
        return new Scenario(known, start, gear, resolved, limits, glideTicks, controls, edits,
                confirmations, burns, cancellations, push, slowFallingUpdates);
    }

    public static Scenario parse(String text) {
        return parse(text, false);
    }

    public static Scenario parseTask(String text) {
        return parse(text, true);
    }

    void requireStaticTask() {
        require(push == null && slowFallingUpdates.isEmpty() && controls.isEmpty()
                && confirmations.isEmpty() && burns.isEmpty() && cancellations.isEmpty()
                && edits.keySet().stream().allMatch(t -> t == 0), "expected a static task without actions or events");
    }

    private static Scenario parse(String text, boolean task) {
        Box known = null;
        Start start = null;
        Gear gear = null;
        Target target = null;
        Limits limits = null;
        Integer glideTicks = null;
        int slowFalling = 0;
        var slowUpdates = new HashMap<Integer, Integer>();
        var controls = new ArrayList<Control>();
        var edits = new HashMap<Integer, List<Edit>>();
        var confirmations = new HashSet<Integer>();
        var burns = new HashMap<Integer, Integer>();
        var cancellations = new HashSet<Integer>();
        Push push = null;
        boolean header = false;
        int lineNumber = 0;
        double cells = 0;
        for (String raw : text.split("\\R")) {
            lineNumber++;
            String line = raw.split("#", 2)[0].strip();
            if (line.isEmpty()) continue;
            String[] f = line.split("\\s+");
            try {
                if (!header) {
                    require(f.length == 2 && f[0].equals("flight") && f[1].equals("1"), "expected flight 1");
                    header = true;
                    continue;
                }
                switch (f[0]) {
                    case "known" -> {
                        require(known == null && f.length == 7, "expected one known box");
                        known = box(f, 1);
                    }
                    case "start" -> {
                        require(start == null && (f.length == 10 || f.length == 11),
                                "expected one start mode x y z vx vy vz yaw pitch [jumpPower]");
                        Mode mode = Mode.valueOf(f[1]);
                        Vec v = vector(f, 5);
                        require(mode != Mode.LANDING, "cannot start during landing");
                        require(mode != Mode.GROUND || v.y() == 0, "expected zero ground vertical speed");
                        require(v.horizontal() <= 128 && Math.abs(v.y()) <= 128, "initial speed out of range");
                        require(f.length == 10 || mode == Mode.GROUND, "jump power requires GROUND");
                        start = new Start(mode, vector(f, 2), v, look(f, 8),
                                f.length == 10 ? Physics.DEFAULT_JUMP_POWER : Float.parseFloat(f[10]));
                    }
                    case "slow_falling" -> {
                        require(f.length == 2 && slowFalling == 0, "expected one slow_falling ticks");
                        slowFalling = positive(f[1]);
                    }
                    case "slow_update" -> require(f.length == 3
                            && slowUpdates.put(positive(f[1]), count(f[2])) == null,
                            "expected unique slow_update tick remaining");
                    case "gear" -> {
                        require(gear == null && f.length == 4, "expected one gear durability rockets boostTicks");
                        gear = new Gear(count(f[1]), count(f[2]), count(f[3]));
                    }
                    case "target" -> {
                        require(target == null && (f.length == 7 || f.length == 8),
                                "expected one target surface x y z radius tolerance [drop]");
                        target = new Target(f[1], vector(f, 2), limit(f[5]), limit(f[6]),
                                f.length == 7 ? 0 : count(f[7]));
                    }
                    case "limits" -> {
                        require(limits == null && f.length == 5, "expected one limits ticks rockets horizontal descent");
                        limits = new Limits(positive(f[1]), count(f[2]), limit(f[3]), limit(f[4]));
                    }
                    case "transition" -> {
                        require(glideTicks == null && f.length == 2, "expected one transition glideTicks");
                        glideTicks = count(f[1]);
                    }
                    case "fill" -> {
                        require(known != null && (f.length == 6 || f.length == 9), "expected fill tick block and one or two cells after known");
                        int tick = count(f[1]);
                        String[] spec = f[2].split(":", 2);
                        require(spec.length == 1 || !spec[1].isEmpty(), "empty surface name");
                        Block block = Block.parse(spec[0], spec.length == 1 ? "" : spec[1]);
                        Box box = box(f, 3);
                        require(known.contains(box.min()) && known.contains(box.max()), "fill outside known box");
                        cells += box.volume();
                        require(cells <= 1_000_000, "fixture exceeds one million edited cells");
                        edits.computeIfAbsent(tick, k -> new ArrayList<>()).add(new Edit(box, block));
                    }
                    case "control" -> {
                        require(f.length >= 4, "expected control ticks yaw pitch [actions]");
                        var actions = EnumSet.noneOf(Action.class);
                        for (int i = 4; i < f.length; i++) {
                            require(actions.add(Action.valueOf(f[i])), "duplicate action");
                        }
                        controls.add(new Control(positive(f[1]), look(f, 2), Collections.unmodifiableSet(actions)));
                    }
                    case "confirm" -> require(f.length == 2 && confirmations.add(positive(f[1])), "expected unique confirm tick");
                    case "boost" -> require(f.length == 3 && burns.put(positive(f[1]), positive(f[2])) == null,
                            "expected unique boost tick duration");
                    case "cancel" -> require(f.length == 2 && cancellations.add(positive(f[1])), "expected unique cancel tick");
                    case "push" -> {
                        require(f.length == 8 && push == null, "expected one push tick x y z vx vy vz");
                        push = new Push(positive(f[1]), vector(f, 2), vector(f, 5));
                    }
                    default -> throw new IllegalArgumentException("unknown directive " + f[0]);
                }
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("line " + lineNumber + " " + e.getMessage(), e);
            }
        }
        require(known != null && start != null && gear != null && target != null && limits != null,
                "missing known, start, gear, target or limits");
        if (slowFalling > 0)
            start = new Start(start.mode, start.position, start.velocity, start.look, start.jumpPower, slowFalling);
        if (!task) require(!controls.isEmpty(), "missing control");
        if (!slowUpdates.isEmpty()) {
            long end = Math.min(limits.ticks, controls.stream().mapToLong(Control::ticks).sum());
            require(Collections.max(slowUpdates.keySet()) <= end, "slow update outside recorded flight");
        }
        if (push != null)
            require(push.tick <= limits.ticks && push.tick <= controls.stream().mapToLong(Control::ticks).sum(),
                    "push outside recorded flight");
        require(gear.boostTicks == 0 || start.mode == Mode.GLIDE, "initial thrust requires GLIDE");
        edits.replaceAll((tick, changes) -> List.copyOf(changes));
        Scenario input = new Scenario(known, start, gear, target, limits, glideTicks == null ? 2 : glideTicks, List.copyOf(controls),
                Map.copyOf(edits), Set.copyOf(confirmations), Map.copyOf(burns), Set.copyOf(cancellations), push, Map.copyOf(slowUpdates));
        if (task) input.requireStaticTask();
        return input;
    }

    private static Box box(String[] f, int i) {
        var min = cell(f, i);
        return new Box(min, f.length == i + 3 ? min : cell(f, i + 3));
    }

    private static Cell cell(String[] f, int i) {
        return new Cell(Integer.parseInt(f[i]), Integer.parseInt(f[i + 1]), Integer.parseInt(f[i + 2]));
    }

    private static Vec vector(String[] f, int i) {
        return new Vec(Double.parseDouble(f[i]), Double.parseDouble(f[i + 1]), Double.parseDouble(f[i + 2]));
    }

    private static Look look(String[] f, int i) {
        return new Look(Double.parseDouble(f[i]), Double.parseDouble(f[i + 1]));
    }

    private static double limit(String value) {
        double n = Double.parseDouble(value);
        require(Double.isFinite(n) && n >= 0, "expected a finite nonnegative limit");
        return n;
    }

    private static int count(String value) {
        int n = Integer.parseInt(value);
        require(n >= 0, "expected a nonnegative count");
        return n;
    }

    private static int positive(String value) {
        int n = Integer.parseInt(value);
        require(n > 0, "expected a positive tick or duration");
        return n;
    }

    private static void require(boolean valid, String reason) {
        if (!valid) throw new IllegalArgumentException(reason);
    }
}
