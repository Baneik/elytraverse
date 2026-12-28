package elytraverse.fabric.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import com.mojang.blaze3d.platform.Window;

@Mixin(Window.class)
abstract class ShowMixin {
    @Inject(method = {"show"},
            at = @At("HEAD"), cancellable = true, require = 1)
    private void elytraverse$skip(CallbackInfo ci) {
        ci.cancel();
    }
}
