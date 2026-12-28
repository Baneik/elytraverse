package elytraverse.fabric.mixin;

import static org.lwjgl.glfw.GLFW.*;

import com.mojang.blaze3d.platform.DisplayData;
import com.mojang.blaze3d.platform.Window;

import net.minecraft.client.Minecraft;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Keep the 26.2 window hidden from creation, including on subsequent world loads. */
@Mixin(Minecraft.class)
abstract class HiddenClientMixin {
    @Shadow
    public abstract Window getWindow();

    @ModifyArg(
            method = "<init>",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lcom/mojang/blaze3d/platform/Window;<init>(Lcom/mojang/blaze3d/platform/WindowEventHandler;Lcom/mojang/blaze3d/platform/DisplayData;Ljava/lang/String;ZLjava/lang/String;Lcom/mojang/blaze3d/platform/MonitorManager;Lcom/mojang/blaze3d/systems/GpuBackend;)V"),
            index = 1)
    private DisplayData elytraverse$windowed(DisplayData display) {
        return display.withFullscreen(false);
    }

    // Vanilla creates the window with GLFW_VISIBLE=false. Showing it even
    // briefly would let the operating system give it keyboard and mouse focus.
    @Redirect(
            method = "<init>",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwShowWindow(J)V"))
    private void elytraverse$keepHidden(long handle) {
        elytraverse$checkWindow(handle);
        System.out.println("Elytraverse test window hidden, unfocused, cursor free");
    }

    @Inject(method = "tick", at = @At("HEAD"))
    private void elytraverse$checkIsolation(CallbackInfo ci) {
        elytraverse$checkWindow(getWindow().handle());
    }

    private static void elytraverse$checkWindow(long handle) {
        if (glfwGetWindowAttrib(handle, GLFW_VISIBLE) != GLFW_FALSE
                || glfwGetWindowAttrib(handle, GLFW_FOCUSED) != GLFW_FALSE
                || glfwGetInputMode(handle, GLFW_CURSOR) != GLFW_CURSOR_NORMAL)
            throw new IllegalStateException("Test window acquired visibility, focus or cursor");
    }
}
