package elytraverse.fabric.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;

import elytraverse.fabric.FlightKeys;

import net.minecraft.client.player.KeyboardInput;
import net.minecraft.world.entity.player.Input;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(KeyboardInput.class)
abstract class MovementMixin {
    // Mask the input before vanilla derives its movement vector. The bindings themselves
    // keep tracking presses and releases, including remapped keys held across touchdown.
    @ModifyExpressionValue(
            method = "tick",
            at = @At(value = "NEW", target = "net/minecraft/world/entity/player/Input"))
    private Input elytraverse$movement(Input input) {
        return FlightKeys.steering() ? Input.EMPTY : input;
    }
}
