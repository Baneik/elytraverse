package elytraverse.fabric.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import net.minecraft.client.Minecraft;
import static org.lwjgl.sdl.SDLVideo.*;
import static org.lwjgl.sdl.SDLMouse.*;

@Mixin(Minecraft.class)
abstract class WindowGuardMixin {
    @Inject(method = "tick", at = @At("HEAD"))
    private void elytraverse$checkIsolation(CallbackInfo ci) {
        long handle = ((Minecraft) (Object) this).getWindow().handle();
        long flags = SDL_GetWindowFlags(handle);
        if ((flags & SDL_WINDOW_HIDDEN) == 0 || SDL_GetWindowRelativeMouseMode(handle)
                || (flags & (SDL_WINDOW_INPUT_FOCUS | SDL_WINDOW_MOUSE_FOCUS | SDL_WINDOW_MOUSE_GRABBED)) != 0)
            throw new IllegalStateException("Unsafe test window or cursor state");
    }
}
