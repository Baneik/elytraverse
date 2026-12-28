package elytraverse.client;

import elytraverse.core.*;

/** Checks the actual next sample before allowing another automatic command. */
public final class FlightMonitor {
    private FlightMonitor() {}

    public interface Sample {
        int playerTick();
        boolean horizontalCollision();
        boolean verticalCollision();
        boolean grounded();
        boolean gliding();
        float health();
        Vec p();
        Vec v();
    }

    // Entity.move can register ground contact without applying a clipped
    // displacement whose squared length is at most 1e-7. Only the gap above
    // the verified support can be positive. Grounding is checked separately.
    public static boolean atLandingHeight(double feet, double support) {
        double gap = feet - support;
        return gap >= -1e-6 && gap * gap <= 1e-7;
    }

    public static String check(Sample before, Sample actual, Replay.Frame frame) {
        if (actual.playerTick() != before.playerTick() + 1) return "TICK_GAP";
        if (actual.horizontalCollision()) return "HORIZONTAL_COLLISION";
        if (actual.health() < before.health()) return "DAMAGE";
        if (frame.result() != Replay.Result.RUNNING && frame.result() != Replay.Result.SUCCESS)
            return "PREDICTION_" + frame.result();
        if (Guidance.dist(actual.p(), frame.position()) > Guidance.EPS) return "POSITION_DRIFT";
        if (frame.mode() != Scenario.Mode.LANDING) {
            if (actual.verticalCollision()) return "VERTICAL_COLLISION";
            if (actual.gliding() != (frame.mode() == Scenario.Mode.GLIDE) || actual.grounded())
                return "MODE_DRIFT";
            if (Guidance.dist(actual.v(), frame.velocity()) > Guidance.NOISE)
                return "VELOCITY_DRIFT";
        }
        return null;
    }
}
