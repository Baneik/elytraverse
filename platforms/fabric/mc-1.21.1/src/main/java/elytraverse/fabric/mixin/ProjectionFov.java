package elytraverse.fabric.mixin;

import net.minecraft.client.Camera;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(GameRenderer.class)
public interface ProjectionFov {
    @Invoker("getFov")
    double elytraverse$fov(Camera camera, float delta, boolean applyFov);
}
