package elytraverse.fabric.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import com.mojang.blaze3d.platform.InputConstants;

@Mixin(InputConstants.class)
abstract class TestInputMixin {
    @Inject(method = {"grabMouse", "releaseMouse"},
            at = @At("HEAD"), cancellable = true, require = 2)
    private static void elytraverse$skip(CallbackInfo ci) {
        ci.cancel();
    }
}
