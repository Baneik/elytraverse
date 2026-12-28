package elytraverse.fabric.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import com.mojang.blaze3d.platform.Window;
import static org.lwjgl.sdl.SDLVideo.*;

@Mixin(Window.class)
abstract class HiddenClientMixin {
    @ModifyArg(method = "createWindow", index = 3, at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/api/device/GpuBackend;createWindow(Ljava/lang/String;IIJ)J"))
    private long elytraverse$hide(long flags) {
        return (flags | SDL_WINDOW_HIDDEN) & ~SDL_WINDOW_FULLSCREEN;
    }

    @Inject(method = {"selectCursor", "updateWindowMouseGrab", "updateFullscreenIfChanged"},
            at = @At("HEAD"), cancellable = true, require = 3)
    private void elytraverse$windowed(CallbackInfo ci) {
        ci.cancel();
    }
}
