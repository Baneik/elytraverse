package elytraverse.core;

public record Vec(double x, double y, double z) {
    public static final Vec ZERO = new Vec(0, 0, 0);

    public Vec {
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            throw new IllegalArgumentException("non-finite vector");
        }
    }

    public Vec add(Vec other) {
        return new Vec(x + other.x, y + other.y, z + other.z);
    }

    public Vec scale(double factor) {
        return new Vec(x * factor, y * factor, z * factor);
    }

    public Vec withY(double value) {
        return new Vec(x, value, z);
    }

    public double horizontal() {
        return Math.sqrt(x * x + z * z);
    }
}
