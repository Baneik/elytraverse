package elytraverse.fabric.mixin;

import com.mojang.blaze3d.platform.Window;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import static org.lwjgl.glfw.GLFW.*;

@Mixin(Window.class)
abstract class HiddenClientMixin {
    @Unique private long elytraverse$handle;

    @Inject(method = "updateDisplay", at = @At("HEAD"))
    private void elytraverse$check(CallbackInfo ci) {
        if (glfwGetWindowAttrib(elytraverse$handle, GLFW_VISIBLE) != GLFW_FALSE
                || glfwGetWindowAttrib(elytraverse$handle, GLFW_FOCUSED) != GLFW_FALSE
                || glfwGetInputMode(elytraverse$handle, GLFW_CURSOR) != GLFW_CURSOR_NORMAL)
            throw new IllegalStateException("Unsafe test window or cursor state");
    }

    // These clients show a GLFW window implicitly at creation. Set the hints
    // after vanilla resets them and reject full-screen before touching GLFW.
    @Redirect(method = "<init>", at = @At(value = "INVOKE", remap = false,
            target = "Lorg/lwjgl/glfw/GLFW;glfwCreateWindow(IILjava/lang/CharSequence;JJ)J"))
    private long elytraverse$create(int width, int height, CharSequence title, long monitor, long share) {
        if (monitor != 0) throw new IllegalStateException("Test requested full-screen");
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_FOCUSED, GLFW_FALSE);
        glfwWindowHint(GLFW_FOCUS_ON_SHOW, GLFW_FALSE);
        long handle = glfwCreateWindow(width, height, title, 0, share);
        if (handle == 0 || glfwGetWindowAttrib(handle, GLFW_VISIBLE) != GLFW_FALSE
                || glfwGetWindowAttrib(handle, GLFW_FOCUSED) != GLFW_FALSE)
            throw new IllegalStateException("Could not create hidden test window");
        elytraverse$handle = handle;
        return handle;
    }
}
