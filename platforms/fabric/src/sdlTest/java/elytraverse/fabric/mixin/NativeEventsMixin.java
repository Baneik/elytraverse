package elytraverse.fabric.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import com.mojang.blaze3d.platform.SDLEventHandler;

@Mixin(SDLEventHandler.class)
abstract class NativeEventsMixin {
    @Inject(method = {"handleKeyEvent", "handleTextInputEvent", "handleTextEditingEvent",
            "handleMouseMotionEvent", "handleMouseButtonEvent", "handleMouseWheelEvent"},
            at = @At("HEAD"), cancellable = true, require = 6)
    private void elytraverse$skip(CallbackInfo ci) {
        ci.cancel();
    }
}
