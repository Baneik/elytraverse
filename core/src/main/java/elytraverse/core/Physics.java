package elytraverse.core;

/** Free movement in blocks per tick. Terrain clips the displacement before the next tick. */
public final class Physics {
    private Physics() {}

    public static final float DEFAULT_JUMP_POWER = 0.42f;
    static final double MIN_SPEED = 0.003, GLIDE_DRAG = 0.99f, STEERING = 0.1;

    enum Model { STANDARD, ROUNDED, AXIS }
    static final Model MODEL = model();

    // Plain javac studies without resources use the original model.
    private static Model model() {
        try (var in = Physics.class.getResourceAsStream("physics.txt")) {
            return in == null ? Model.STANDARD
                    : Model.valueOf(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.US_ASCII).trim());
        } catch (java.io.IOException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    // A tiny nonzero horizontal sight at vertical pitch still gives a unit heading.
    private static final float[] SINE = new float[65536];
    private static final double INDEX = SINE.length / (2 * Math.PI);
    static final double ANGLE_STEP = 1 / INDEX;
    private static final float RADIANS = (float) (Math.PI / 180);

    static {
        for (int i = 0; i < SINE.length; i++) {
            SINE[i] = (float) StrictMath.sin(i * 2 * Math.PI / SINE.length);
        }
    }

    private static float sin(float angle) {
        if (MODEL == Model.AXIS) return SINE[(int) (angle * (float) INDEX) & 0xffff];
        if (MODEL == Model.ROUNDED) {
            float value = SINE[(int) (long) (Math.abs(angle) * INDEX + 0.5) & 0xffff];
            return angle < 0 ? -value : value;
        }
        return SINE[(int) (long) (angle * INDEX) & 0xffff];
    }

    private static float cos(float angle) {
        if (MODEL == Model.AXIS) return SINE[(int) (angle * (float) INDEX + 16384f) & 0xffff];
        double index = MODEL == Model.ROUNDED ? Math.abs(angle) * INDEX + 16384 + 0.5 : angle * INDEX + 16384;
        return SINE[(int) (long) index & 0xffff];
    }

    public record Look(double yaw, double pitch) {
        public Look {
            if (!Float.isFinite((float) yaw) || !Double.isFinite(pitch) || Math.abs(pitch) > 90) {
                throw new IllegalArgumentException("expected finite yaw and pitch in [-90,90]");
            }
        }
    }

    public record Step(Vec move, Vec velocity) {}

    static Vec trim(Vec v) {
        double y = Math.abs(v.y()) < MIN_SPEED ? 0 : v.y();
        if (MODEL == Model.AXIS)
            return new Vec(Math.abs(v.x()) < MIN_SPEED ? 0 : v.x(), y, Math.abs(v.z()) < MIN_SPEED ? 0 : v.z());
        return v.x() * v.x() + v.z() * v.z() < MIN_SPEED * MIN_SPEED ? new Vec(0, y, 0) : v.withY(y);
    }

    public static Step travel(Vec velocity, boolean grounded, boolean jump) {
        return travel(velocity, grounded, jump, DEFAULT_JUMP_POWER);
    }

    static Step travel(Vec velocity, boolean grounded, boolean jump, float jumpPower) {
        return travel(velocity, grounded, jump, jumpPower, false);
    }

    private static double gravity(double vertical, boolean slowFalling) {
        return slowFalling && vertical <= 0 ? .01 : .08;
    }

    static Step travel(Vec velocity, boolean grounded, boolean jump, float jumpPower, boolean slowFalling) {
        Vec v = trim(velocity);
        Vec move = jump ? v.withY(jumpPower) : grounded ? v.withY(0) : v;
        double drag = grounded ? 0.91f * 0.6f : 0.91f;
        double vertical = grounded && !jump ? 0 : (move.y() - gravity(move.y(), slowFalling)) * 0.98f;
        return new Step(move, new Vec(move.x() * drag, vertical, move.z() * drag));
    }

    // These coefficients depend only on the commanded look, never on momentum or thrust.
    record Attitude(Vec sight, Vec heading, double lift) {}

    static Attitude prepare(Look look) {
        float yaw = -(float) look.yaw() * RADIANS;
        float pitch = (float) look.pitch() * RADIANS;
        float flat = cos(pitch);
        Vec sight = new Vec(sin(yaw) * flat, -sin(pitch), cos(yaw) * flat);
        double length = sight.horizontal();
        Vec heading = length == 0 ? null : sight.withY(0).scale(1 / length);
        // Lift uses the continuous cosine even though steering uses the sight vector.
        double level = StrictMath.cos(pitch);
        return new Attitude(sight, heading, level * level);
    }

    public static Step glide(Vec velocity, Look look, boolean thrust) {
        return glide(velocity, look, thrust, false);
    }

    public static Step glide(Vec velocity, Look look, boolean thrust, boolean slowFalling) {
        return glide(velocity, prepare(look), thrust, slowFalling);
    }

    static Step glide(Vec velocity, Attitude attitude, boolean thrust) {
        return glide(velocity, attitude, thrust, false);
    }

    static Step glide(Vec velocity, Attitude attitude, boolean thrust, boolean slowFalling) {
        Vec v = trim(velocity);
        double fall = v.y() - gravity(v.y(), slowFalling) * (1 - 0.75 * attitude.lift);
        Vec horizontal = v.withY(0);
        if (attitude.heading != null) {
            double speed = v.horizontal();
            double dive = Math.max(-fall, 0) * 0.1 * attitude.lift;
            double climb = Math.max(attitude.sight.y(), 0) * 0.04 * speed;
            fall += dive + 3.2 * climb;
            horizontal = horizontal.add(attitude.heading.scale(dive - climb));
            horizontal = horizontal.scale(1 - STEERING).add(attitude.heading.scale(STEERING * speed));
        }
        Vec move = horizontal.scale(GLIDE_DRAG).withY(fall * 0.98f);
        if (!thrust) return new Step(move, move);

        return new Step(move, impulse(move, attitude));
    }

    // The attached rocket changes momentum after this tick's displacement.
    static Vec impulse(Vec move, Attitude attitude) {
        return move.scale(0.5).add(attitude.sight.scale(0.85));
    }

    /** Flat ordinary ground. Tick 0 is the first contact, before any pose delay. */
    public static Step slide(Vec velocity, Look look, int ticksAfterTouch, int glideTicks) {
        return slide(velocity, look, ticksAfterTouch, glideTicks, false);
    }

    static Step slide(Vec velocity, Look look, int ticksAfterTouch, int glideTicks, boolean slowFalling) {
        int upright = ticksAfterTouch - glideTicks;
        if (upright <= 0) {
            return glide(velocity, look, false, slowFalling);
        }
        // The first upright movement clears the client ground flag for one tick.
        return travel(velocity.withY(0), upright != 2, false);
    }
}
