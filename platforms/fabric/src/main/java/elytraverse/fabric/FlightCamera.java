package elytraverse.fabric;

import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;

/** Keep the player's view independent of control angles until landing or takeover. */
public final class FlightCamera {
    private float yaw, pitch;
    private boolean autoThirdPerson, switched;

    FlightCamera(Entity player) {
        yaw = player.getYRot();
        pitch = player.getXRot();
    }

    public static FlightCamera forEntity(Entity entity) {
        var s = Elytraverse.active;
        if (s == null || entity != s.player || s.mc.getCameraEntity() != entity) return null;
        return s.camera;
    }

    public float yaw() {
        return yaw;
    }

    public float pitch() {
        return pitch;
    }

    public void turn(double dx, double dy) {
        if (dx == 0 && dy == 0) return;
        // MouseHandler already accounts for sensitivity and inversion.
        yaw = Mth.wrapDegrees(yaw + (float) dx * .15f);
        pitch = Math.clamp(pitch + (float) dy * .15f, -90f, 90f);
    }

    void gliding(Minecraft mc) {
        // Only switch once per enable, so F5 remains usable mid-flight.
        if (autoThirdPerson == Settings.INSTANCE.autoThirdPerson) return;
        autoThirdPerson = Settings.INSTANCE.autoThirdPerson;
        if (!autoThirdPerson) restorePerspective(mc);
        else if (mc.options.getCameraType().isFirstPerson() && mc.getCameraEntity() == mc.player) {
            switched = true;
            mc.options.setCameraType(CameraType.THIRD_PERSON_BACK);
            mc.gameRenderer.checkEntityPostEffect(null);
        }
    }

    private void restorePerspective(Minecraft mc) {
        if (!switched) return;
        switched = false;
        mc.options.setCameraType(CameraType.FIRST_PERSON);
        mc.gameRenderer.checkEntityPostEffect(mc.getCameraEntity());
    }

    void release(Session session, boolean align) {
        var mc = session.mc;
        var player = session.player;
        restorePerspective(mc);
        // Do not overwrite an external rotation change or apply an old view in a new world.
        if (!align || !session.valid() || mc.getCameraEntity() != player) return;
        player.setYRot(yaw);
        player.setXRot(pitch);
        player.yRotO = player.yBobO = player.yBob = yaw;
        player.xRotO = player.xBobO = player.xBob = pitch;
    }
}
