package elytraverse.fabric.mixin;

import com.mojang.blaze3d.platform.InputConstants;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Synthetic input still reaches the game directly, without touching the desktop cursor. */
@Mixin(InputConstants.class)
abstract class TestInputMixin {
    @Inject(
            method = {
                "grabOrReleaseMouse",
                "updateRawMouseInput",
                "setupMouseCallbacks",
                "setupKeyboardCallbacks"
            },
            at = @At("HEAD"),
            cancellable = true,
            require = 4)
    private static void elytraverse$skipNativeInput(CallbackInfo ci) {
        ci.cancel();
    }
}
