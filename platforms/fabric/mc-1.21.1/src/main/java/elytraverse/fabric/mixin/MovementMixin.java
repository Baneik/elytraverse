package elytraverse.fabric.mixin;

import elytraverse.fabric.FlightKeys;
import net.minecraft.client.player.Input;
import net.minecraft.client.player.KeyboardInput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(KeyboardInput.class)
abstract class MovementMixin {
    @Inject(method = "tick", at = @At("RETURN"))
    private void elytraverse$movement(CallbackInfo ci) {
        if (!FlightKeys.steering()) return;
        Input input = (Input) (Object) this;
        input.leftImpulse = input.forwardImpulse = 0;
        input.up = input.down = input.left = input.right = input.jumping = input.shiftKeyDown = false;
    }
}
