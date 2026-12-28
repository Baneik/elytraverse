package elytraverse.fabric.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;

import elytraverse.fabric.FlightCamera;

import net.minecraft.client.Camera;
import net.minecraft.world.entity.Entity;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Camera.class)
abstract class CameraMixin {
    @Shadow private Entity entity;

    @ModifyExpressionValue(
            method = "alignWithEntity",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lnet/minecraft/world/entity/Entity;getViewXRot(F)F"))
    private float elytraverse$pitch(float value) {
        var camera = FlightCamera.forEntity(entity);
        return camera == null ? value : camera.pitch();
    }

    @ModifyExpressionValue(
            method = "alignWithEntity",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lnet/minecraft/world/entity/Entity;getViewYRot(F)F"))
    private float elytraverse$yaw(float value) {
        var camera = FlightCamera.forEntity(entity);
        return camera == null ? value : camera.yaw();
    }
}
